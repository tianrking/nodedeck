package eu.w0x7ce.nodedeck.foxglove

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class ServedFileInfo(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val downloadPath: String,
)

/**
 * Zero-dependency lightweight HTTP/1.1 server for browsing and downloading recorded `.mcap`
 * and `.json` files over the local network.
 *
 * Routes:
 * - `GET /` — Dark HTML file browser with sizes, timestamps, direct downloads, and copyable `curl` commands.
 * - `GET /api/files` — JSON array of [ServedFileInfo].
 * - `GET /files/<filename>` — Streams file bytes with path-traversal protection (`canonicalFile`).
 */
class LanFileHttpServer(
    private val rootDir: File,
    private val configuredPort: Int = DEFAULT_PORT,
    private val bindAddress: InetAddress? = null,
) {
    private val json = Json {
        encodeDefaults = true
        prettyPrint = false
    }

    private val lock = Any()
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null
    @Volatile
    private var workerPool: ExecutorService? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    @Volatile private var latestRawJpeg: ByteArray? = null
    @Volatile private var latestRawSeq: Long = 0L
    @Volatile private var latestAnnotatedJpeg: ByteArray? = null
    @Volatile private var latestAnnotatedSeq: Long = 0L

    fun updateRawJpegFrame(jpeg: ByteArray) {
        latestRawJpeg = jpeg
        latestRawSeq++
    }

    fun updateAnnotatedJpegFrame(jpeg: ByteArray) {
        latestAnnotatedJpeg = jpeg
        latestAnnotatedSeq++
    }

    val port: Int
        get() = serverSocket?.localPort ?: configuredPort

    fun httpUrl(ip: String): String = "http://$ip:$port"

    /**
     * Binds the server socket synchronously and starts accepting HTTP/1.1 connections.
     * Returns the bound local port (especially useful when [configuredPort] is `0`).
     */
    fun start(): Int {
        synchronized(lock) {
            serverSocket?.let { return it.localPort }

            if (!rootDir.exists()) {
                rootDir.mkdirs()
            }

            val socket = if (bindAddress != null) {
                ServerSocket(configuredPort, 50, bindAddress)
            } else {
                ServerSocket(configuredPort, 50)
            }
            socket.reuseAddress = true

            val workerId = AtomicInteger(0)
            val pool = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "nodedeck-http-worker-${workerId.incrementAndGet()}").apply {
                    isDaemon = true
                }
            }

            serverSocket = socket
            workerPool = pool
            _isRunning.value = true

            val thread = Thread({ acceptLoop(socket, pool) }, "nodedeck-http-accept").apply {
                isDaemon = true
                start()
            }
            acceptThread = thread
            return socket.localPort
        }
    }

    fun stop() {
        val socketToClose: ServerSocket?
        val poolToShutdown: ExecutorService?
        synchronized(lock) {
            _isRunning.value = false
            socketToClose = serverSocket
            poolToShutdown = workerPool
            serverSocket = null
            workerPool = null
            acceptThread = null
        }

        runCatching { socketToClose?.close() }
        poolToShutdown?.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket, pool: ExecutorService) {
        while (_isRunning.value && !socket.isClosed) {
            try {
                val client = socket.accept()
                pool.execute { handleClient(client) }
            } catch (_: SocketException) {
                break
            } catch (_: Throwable) {
                if (!_isRunning.value || socket.isClosed) break
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            runCatching {
                client.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(client.getInputStream())
                val output = BufferedOutputStream(client.getOutputStream())

                val requestLine = readLineCrLf(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    writeTextResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", "Malformed request line")
                    return
                }

                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1]

                // Drain headers and capture Host
                var hostHeader: String? = null
                while (true) {
                    val line = readLineCrLf(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val headerName = line.substring(0, colon).trim()
                        if (headerName.equals("Host", ignoreCase = true)) {
                            hostHeader = line.substring(colon + 1).trim()
                        }
                    }
                }

                if (method != "GET" && method != "HEAD") {
                    writeTextResponse(
                        output,
                        405,
                        "Method Not Allowed",
                        "text/plain; charset=utf-8",
                        "Only GET and HEAD are supported",
                        headOnly = false,
                    )
                    return
                }

                val headOnly = method == "HEAD"
                val path = rawTarget.substringBefore('?')

                when {
                    path == "/" || path == "/index.html" -> {
                        val baseUrl = buildBaseUrl(hostHeader)
                        val html = renderIndexHtml(listServedFiles(), baseUrl)
                        writeTextResponse(output, 200, "OK", "text/html; charset=utf-8", html, headOnly)
                    }

                    path == "/api/files" -> {
                        val body = json.encodeToString(listServedFiles())
                        writeTextResponse(output, 200, "OK", "application/json; charset=utf-8", body, headOnly)
                    }

                    path.startsWith("/files/") -> {
                        serveFile(path.removePrefix("/files/"), output, headOnly)
                    }

                    path == "/stream/raw.mjpg" -> {
                        serveMjpegStream(output, annotated = false)
                    }

                    path == "/stream/annotated.mjpg" -> {
                        serveMjpegStream(output, annotated = true)
                    }

                    else -> {
                        writeTextResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "Not Found", headOnly)
                    }
                }
            }
        }
    }

    private fun serveMjpegStream(output: OutputStream, annotated: Boolean) {
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: multipart/x-mixed-replace; boundary=nodedeck\r\n" +
            "Cache-Control: no-store, no-cache\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
        var lastSeq = -1L
        while (_isRunning.value) {
            val seq = if (annotated) latestAnnotatedSeq else latestRawSeq
            val frame = if (annotated) latestAnnotatedJpeg else latestRawJpeg
            if (frame != null && seq != lastSeq) {
                lastSeq = seq
                val partHeader = "--nodedeck\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n"
                runCatching {
                    output.write(partHeader.toByteArray(StandardCharsets.US_ASCII))
                    output.write(frame)
                    output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                    output.flush()
                }.onFailure { return }
            } else {
                try {
                    Thread.sleep(35L)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun serveFile(rawSegment: String, output: OutputStream, headOnly: Boolean) {
        if (rawSegment.isEmpty() || rawSegment.contains('\u0000')) {
            writeTextResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", "Forbidden", headOnly)
            return
        }

        // Preserve literal '+' in URL paths while decoding percent-escapes
        val decodedName = runCatching {
            URLDecoder.decode(rawSegment.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrNull()

        if (decodedName.isNullOrBlank() ||
            decodedName.contains('\u0000') ||
            decodedName.contains('/') ||
            decodedName.contains('\\') ||
            decodedName == "." ||
            decodedName == ".."
        ) {
            writeTextResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", "Path traversal blocked", headOnly)
            return
        }

        val canonicalRoot = rootDir.canonicalFile
        val canonicalTarget = File(canonicalRoot, decodedName).canonicalFile

        if (!canonicalTarget.toPath().startsWith(canonicalRoot.toPath()) || canonicalTarget == canonicalRoot) {
            writeTextResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", "Path traversal blocked", headOnly)
            return
        }

        if (!canonicalTarget.exists() || !canonicalTarget.isFile) {
            writeTextResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "File not found", headOnly)
            return
        }

        val safeDispositionName = canonicalTarget.name.replace("\"", "_")
        val length = canonicalTarget.length()
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: ").append(length).append("\r\n")
            append("Content-Disposition: attachment; filename=\"").append(safeDispositionName).append("\"\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))

        if (!headOnly) {
            FileInputStream(canonicalTarget).use { fis ->
                val buf = ByteArray(STREAM_BUFFER_SIZE)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                }
            }
        }
        output.flush()
    }

    internal fun listServedFiles(): List<ServedFileInfo> {
        val dir = rootDir
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && isSupportedExtension(it.name) }
            ?.sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
            ?.map { file ->
                ServedFileInfo(
                    name = file.name,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified(),
                    downloadPath = "/files/${urlEncodePathSegment(file.name)}",
                )
            }
            ?.toList()
            ?: emptyList()
    }

    private fun isSupportedExtension(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower.endsWith(".mcap") ||
            lower.endsWith(".json") ||
            lower.endsWith(".zip") ||
            lower.endsWith(".mp4") ||
            lower.endsWith(".parquet")
    }

    private fun buildBaseUrl(hostHeader: String?): String {
        val sanitized = hostHeader
            ?.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains(' ') }
            ?: "localhost:$port"
        return "http://$sanitized"
    }

    private fun renderIndexHtml(files: List<ServedFileInfo>, baseUrl: String): String {
        val totalBytes = files.sumOf { it.sizeBytes }
        val rows = if (files.isEmpty()) {
            """<tr><td colspan="4" class="empty">Live streams: <a class="file-link" href="/stream/raw.mjpg">/stream/raw.mjpg</a> · <a class="file-link" href="/stream/annotated.mjpg">/stream/annotated.mjpg</a><br/>No .mcap, .zip, .mp4, .parquet, or .json recordings found yet.</td></tr>"""
        } else {
            files.joinToString("\n") { file ->
                val escapedName = escapeHtml(file.name)
                val fullUrl = "$baseUrl${file.downloadPath}"
                val curlCmd = """curl -fLO "$fullUrl""""
                val escapedCurl = escapeHtml(curlCmd)
                val escapedAttrCurl = escapeHtml(curlCmd)
                val formattedTime = ISO_FORMATTER.format(Instant.ofEpochMilli(file.lastModifiedMs))
                val lowerName = file.name.lowercase(Locale.US)
                val badge = when {
                    lowerName.endsWith(".mcap") -> "MCAP"
                    lowerName.endsWith(".zip") -> "LEROBOT"
                    lowerName.endsWith(".mp4") -> "MP4"
                    lowerName.endsWith(".parquet") -> "PARQUET"
                    else -> "JSON"
                }
                """
                <tr>
                  <td>
                    <span class="badge badge-${badge.lowercase(Locale.US)}">$badge</span>
                    <a class="file-link" href="${escapeHtml(file.downloadPath)}" download="$escapedName">$escapedName</a>
                  </td>
                  <td class="mono">${escapeHtml(formatBytes(file.sizeBytes))}</td>
                  <td class="mono muted">$formattedTime</td>
                  <td class="actions">
                    <a class="btn btn-primary" href="${escapeHtml(file.downloadPath)}" download="$escapedName">Download</a>
                    <code class="curl-box">$escapedCurl</code>
                    <button class="btn btn-copy" type="button" data-cmd="$escapedAttrCurl" onclick="copyCmd(this)">Copy curl</button>
                  </td>
                </tr>
                """.trimIndent()
            }
        }

        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>NodeDeck Recordings</title>
              <style>
                :root {
                  --bg: #0d1117;
                  --panel: #161b22;
                  --border: #30363d;
                  --text: #e6edf3;
                  --muted: #8b949e;
                  --accent: #58a6ff;
                  --green: #3fb950;
                  --amber: #d29922;
                }
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  padding: 28px;
                  background: var(--bg);
                  color: var(--text);
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                }
                .wrap { max-width: 1120px; margin: 0 auto; }
                header {
                  display: flex;
                  flex-wrap: wrap;
                  justify-content: space-between;
                  align-items: baseline;
                  gap: 12px;
                  margin-bottom: 20px;
                }
                h1 { margin: 0; font-size: 22px; letter-spacing: 0.2px; }
                .meta { color: var(--muted); font-size: 13px; }
                .card {
                  background: var(--panel);
                  border: 1px solid var(--border);
                  border-radius: 10px;
                  overflow-x: auto;
                }
                table { width: 100%; border-collapse: collapse; font-size: 14px; }
                th, td {
                  padding: 12px 14px;
                  border-bottom: 1px solid var(--border);
                  text-align: left;
                  vertical-align: middle;
                }
                th { color: var(--muted); font-weight: 600; font-size: 12px; text-transform: uppercase; }
                tr:last-child td { border-bottom: none; }
                .mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 12.5px; }
                .muted { color: var(--muted); }
                .empty { text-align: center; color: var(--muted); padding: 36px; }
                .file-link { color: var(--text); text-decoration: none; font-weight: 500; }
                .file-link:hover { color: var(--accent); text-decoration: underline; }
                .badge {
                  display: inline-block;
                  padding: 2px 6px;
                  margin-right: 8px;
                  border-radius: 4px;
                  font-size: 11px;
                  font-weight: 700;
                }
                .badge-mcap { background: rgba(63, 185, 80, 0.16); color: var(--green); }
                .badge-json { background: rgba(210, 153, 34, 0.16); color: var(--amber); }
                .actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
                .curl-box {
                  background: #0b0f14;
                  border: 1px solid var(--border);
                  border-radius: 6px;
                  padding: 5px 8px;
                  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  font-size: 12px;
                  color: #c9d1d9;
                  max-width: 360px;
                  overflow-x: auto;
                  white-space: nowrap;
                }
                .btn {
                  display: inline-block;
                  padding: 6px 10px;
                  border-radius: 6px;
                  font-size: 12px;
                  font-weight: 600;
                  text-decoration: none;
                  cursor: pointer;
                  border: 1px solid var(--border);
                  background: #21262d;
                  color: var(--text);
                }
                .btn-primary { background: #1f6feb; border-color: #388bfd; color: #fff; }
                .btn:hover { filter: brightness(1.12); }
              </style>
            </head>
            <body>
              <div class="wrap">
                <header>
                  <div>
                    <h1>NodeDeck LAN Recordings</h1>
                    <div class="meta">${files.size} file(s) &middot; ${escapeHtml(formatBytes(totalBytes))} total &middot; JSON API at <a class="file-link" href="/api/files">/api/files</a></div>
                  </div>
                </header>
                <div class="card">
                  <table>
                    <thead>
                      <tr>
                        <th>File</th>
                        <th>Size</th>
                        <th>Modified (UTC)</th>
                        <th>Download / CLI</th>
                      </tr>
                    </thead>
                    <tbody>
                      $rows
                    </tbody>
                  </table>
                </div>
              </div>
              <script>
                function copyCmd(btn) {
                  var cmd = btn.getAttribute('data-cmd');
                  if (navigator.clipboard && navigator.clipboard.writeText) {
                    navigator.clipboard.writeText(cmd).then(function() {
                      btn.textContent = 'Copied';
                      setTimeout(function() { btn.textContent = 'Copy curl'; }, 1400);
                    });
                  } else {
                    var ta = document.createElement('textarea');
                    ta.value = cmd;
                    document.body.appendChild(ta);
                    ta.select();
                    document.execCommand('copy');
                    document.body.removeChild(ta);
                    btn.textContent = 'Copied';
                    setTimeout(function() { btn.textContent = 'Copy curl'; }, 1400);
                  }
                }
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun writeTextResponse(
        output: OutputStream,
        statusCode: Int,
        reason: String,
        contentType: String,
        body: String,
        headOnly: Boolean = false,
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (!headOnly) {
            output.write(bytes)
        }
        output.flush()
    }

    private fun readLineCrLf(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var seenAny = false
        while (sb.length < MAX_HEADER_LINE_LENGTH) {
            val b = input.read()
            if (b == -1) {
                return if (seenAny) sb.toString() else null
            }
            seenAny = true
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                    sb.setLength(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun urlEncodePathSegment(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun escapeHtml(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    companion object {
        const val DEFAULT_PORT = 8766
        private const val SOCKET_TIMEOUT_MS = 10_000
        private const val MAX_HEADER_LINE_LENGTH = 8192
        private const val STREAM_BUFFER_SIZE = 65_536
        private val ISO_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)
    }
}

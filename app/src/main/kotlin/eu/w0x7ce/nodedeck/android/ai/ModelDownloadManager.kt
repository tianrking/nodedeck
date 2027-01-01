package eu.w0x7ce.nodedeck.android.ai

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class ModelKind(val label: String, val extension: String) {
    ONNX_YOLO("ONNX YOLO", ".onnx"),
    MEDIAPIPE_POSE("MediaPipe Pose", ".task"),
    MEDIAPIPE_HAND("MediaPipe Hand", ".task"),
}

data class ModelCatalogItem(
    val id: String,
    val name: String,
    val description: String,
    val kind: ModelKind,
    val fileName: String,
    val url: String,
    val approxSizeMb: String,
)

data class ModelDownloadItemState(
    val itemId: String,
    val downloaded: Boolean = false,
    val fileSizeBytes: Long = 0L,
    val downloading: Boolean = false,
    val progress: Float = 0f, // 0f..1f
    val error: String? = null,
)

/**
 * On-demand in-app model downloader (no large weights bundled inside the APK!).
 * Supports curated official MediaPipe models + custom direct `.onnx` / `.task` URLs
 * with atomic `.part` file replacement, live progress tracking, cancel, and delete.
 */
class ModelDownloadManager(
    context: Context,
    val modelsDir: File = File(context.applicationContext.filesDir, "models").apply { if (!exists()) mkdirs() },
) {
    companion object {
        val BUILT_IN_CATALOG: List<ModelCatalogItem> = listOf(
            ModelCatalogItem(
                id = "mp_pose_lite",
                name = "MediaPipe Pose Lite",
                description = "Google 官方轻量人体 17/33 点骨骼模型（适合跟随/动作模仿）",
                kind = ModelKind.MEDIAPIPE_POSE,
                fileName = "pose_landmarker_lite.task",
                url = "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/latest/pose_landmarker_lite.task",
                approxSizeMb = "~5.8 MB",
            ),
            ModelCatalogItem(
                id = "mp_hand",
                name = "MediaPipe Hand Landmarker",
                description = "Google 官方 21 点手部骨骼与手势控制（张掌急停/食指前进/比耶跟随）",
                kind = ModelKind.MEDIAPIPE_HAND,
                fileName = "hand_landmarker.task",
                url = "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task",
                approxSizeMb = "~7.8 MB",
            ),
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val activeJobs = HashMap<String, Job>()

    private val _states = MutableStateFlow<Map<String, ModelDownloadItemState>>(emptyMap())
    val states: StateFlow<Map<String, ModelDownloadItemState>> = _states.asStateFlow()

    private val _customStatus = MutableStateFlow("")
    val customStatus: StateFlow<String> = _customStatus.asStateFlow()

    private val _customProgress = MutableStateFlow(0f)
    val customProgress: StateFlow<Float> = _customProgress.asStateFlow()

    init {
        refreshCatalogState()
    }

    fun refreshCatalogState() {
        val map = LinkedHashMap<String, ModelDownloadItemState>()
        for (item in BUILT_IN_CATALOG) {
            val file = File(modelsDir, item.fileName)
            val prev = _states.value[item.id]
            map[item.id] = ModelDownloadItemState(
                itemId = item.id,
                downloaded = file.exists() && file.length() > 1024L,
                fileSizeBytes = if (file.exists()) file.length() else 0L,
                downloading = prev?.downloading ?: false,
                progress = if (file.exists() && file.length() > 1024L) 1f else (prev?.progress ?: 0f),
                error = prev?.error,
            )
        }
        _states.value = map
    }

    fun fileFor(item: ModelCatalogItem): File = File(modelsDir, item.fileName)

    fun downloadCatalogItem(item: ModelCatalogItem, onComplete: (File, ModelKind) -> Unit) {
        activeJobs[item.id]?.cancel()
        updateItemState(item.id) {
            it.copy(downloading = true, progress = 0f, error = null)
        }
        val job = scope.launch {
            val target = fileFor(item)
            val tmp = File(modelsDir, "${item.fileName}.part")
            try {
                downloadToFile(item.url, tmp) { pct ->
                    updateItemState(item.id) { it.copy(progress = pct, downloading = true) }
                }
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "Failed to finalize ${item.fileName}" }
                updateItemState(item.id) {
                    it.copy(
                        downloaded = true,
                        fileSizeBytes = target.length(),
                        downloading = false,
                        progress = 1f,
                        error = null,
                    )
                }
                onComplete(target, item.kind)
            } catch (ce: CancellationException) {
                tmp.delete()
                updateItemState(item.id) { it.copy(downloading = false, error = "已取消") }
            } catch (t: Throwable) {
                tmp.delete()
                updateItemState(item.id) { it.copy(downloading = false, error = t.message?.take(60) ?: "下载失败") }
            } finally {
                activeJobs.remove(item.id)
            }
        }
        activeJobs[item.id] = job
    }

    fun downloadCustomUrl(
        url: String,
        kind: ModelKind,
        onComplete: (File, ModelKind) -> Unit,
    ) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            _customStatus.value = "请输入有效的 http(s):// 直链地址"
            return
        }
        val rawName = cleanUrl.substringBefore('?').substringAfterLast('/').ifBlank { "custom${kind.extension}" }
        val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val fileName = if (safeName.endsWith(kind.extension, ignoreCase = true)) safeName else "$safeName${kind.extension}"
        val target = File(modelsDir, fileName)
        val tmp = File(modelsDir, "$fileName.part")

        activeJobs["__custom__"]?.cancel()
        _customStatus.value = "正在连接下载 $fileName ..."
        _customProgress.value = 0f

        val job = scope.launch {
            try {
                downloadToFile(cleanUrl, tmp) { pct ->
                    _customProgress.value = pct
                    _customStatus.value = "下载中 $fileName (${(pct * 100).toInt()}%)"
                }
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "保存文件失败" }
                _customProgress.value = 1f
                _customStatus.value = "下载完成并已加载: $fileName (${target.length() / 1024} KB)"
                onComplete(target, kind)
            } catch (ce: CancellationException) {
                tmp.delete()
                _customStatus.value = "下载已取消"
            } catch (t: Throwable) {
                tmp.delete()
                _customStatus.value = "下载失败: ${t.message?.take(60)}"
            } finally {
                activeJobs.remove("__custom__")
            }
        }
        activeJobs["__custom__"] = job
    }

    fun cancelDownload(itemId: String) {
        activeJobs[itemId]?.cancel()
    }

    fun deleteCatalogItem(item: ModelCatalogItem) {
        activeJobs[item.id]?.cancel()
        val f = fileFor(item)
        if (f.exists()) f.delete()
        refreshCatalogState()
    }

    private fun downloadToFile(url: String, dest: File, onProgress: (Float) -> Unit) {
        dest.parentFile?.mkdirs()
        val req = Request.Builder().url(url).get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}")
            }
            val body = resp.body ?: error("Empty response body")
            val total = body.contentLength()
            body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(16 * 1024)
                    var readTotal = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        if (total > 0L && now - lastReport >= 100L) {
                            lastReport = now
                            onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    output.flush()
                }
            }
            if (dest.length() < 1024L) {
                error("Downloaded file too small (${dest.length()} B)")
            }
        }
    }

    private fun updateItemState(id: String, transform: (ModelDownloadItemState) -> ModelDownloadItemState) {
        _states.update { cur ->
            val prev = cur[id] ?: ModelDownloadItemState(itemId = id)
            cur + (id to transform(prev))
        }
    }
}

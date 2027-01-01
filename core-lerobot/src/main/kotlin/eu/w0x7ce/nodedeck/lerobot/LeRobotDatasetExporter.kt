package eu.w0x7ce.nodedeck.lerobot

import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable
data class LeRobotFrameRow(
    val timestampSec: Double,
    val frameIndex: Long,
    val episodeIndex: Long = 0L,
    val taskIndex: Long = 0L,
    val observationState: List<Double> = emptyList(),
    val action: List<Double> = emptyList(),
    val imuAccel: Vec3 = Vec3(),
    val imuGyro: Vec3 = Vec3(),
    val posePos: Vec3 = Vec3(),
    val poseQuat: Quaternion = Quaternion.IDENTITY,
)

data class ExportedLeRobotBundle(
    val datasetDir: File,
    val parquetFile: File,
    val videoFile: File?,
    val infoFile: File,
    val zipFile: File,
    val frameCount: Int,
)

@Serializable
private data class LeRobotInfoJson(
    val codebase_version: String = "v2.1",
    val robot_type: String = "nodedeck_mobile",
    val fps: Int,
    val total_episodes: Int = 1,
    val total_frames: Int,
    val total_tasks: Int = 1,
    val camera_role: String,
    val peer_clock_offset_ns: Long = 0L,
    val data_path: String = "data/chunk-000/episode_000000.parquet",
    val video_path: String? = null,
    val features: Map<String, String>,
)

@Serializable
private data class LeRobotEpisodeJsonLine(
    val episode_index: Long,
    val tasks: List<String>,
    val length: Int,
)

@Serializable
private data class LeRobotTaskJsonLine(
    val task_index: Long,
    val task: String,
)

/**
 * Exports recorded multi-modal NodeDeck episodes into Hugging Face **LeRobot v2.1** layout:
 * ```
 * lerobot_<episodeId>/
 *   data/chunk-000/episode_000000.parquet
 *   videos/chunk-000/observation.images.<cameraRole>/episode_000000.mp4
 *   meta/info.json
 *   meta/episodes.jsonl
 *   meta/tasks.jsonl
 * ```
 * Plus a ready-to-download `.zip` archive in `exportRoot` served automatically by `LanFileHttpServer` (`:8766`).
 */
object LeRobotDatasetExporter {
    private val json = Json { prettyPrint = true; encodeDefaults = true }
    private val compactJson = Json { encodeDefaults = true }

    fun exportEpisode(
        exportRoot: File,
        episodeId: String,
        taskDescription: String,
        rows: List<LeRobotFrameRow>,
        cameraRole: CameraSyncRole = CameraSyncRole.CAM_MAIN,
        fps: Int = 30,
        robotType: String = "nodedeck_mobile",
        videoMp4Source: File? = null,
        peerClockOffsetNs: Long = 0L,
    ): ExportedLeRobotBundle {
        val safeId = episodeId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val datasetDir = File(exportRoot, "lerobot_$safeId")
        if (datasetDir.exists()) datasetDir.deleteRecursively()

        val dataDir = File(datasetDir, "data/chunk-000").apply { mkdirs() }
        val metaDir = File(datasetDir, "meta").apply { mkdirs() }
        val parquetFile = File(dataDir, "episode_000000.parquet")

        val columns = listOf(
            ParquetColumn.LongCol("frame_index", rows.map { it.frameIndex }),
            ParquetColumn.LongCol("episode_index", rows.map { it.episodeIndex }),
            ParquetColumn.LongCol("task_index", rows.map { it.taskIndex }),
            ParquetColumn.DoubleCol("timestamp", rows.map { it.timestampSec }),
            ParquetColumn.DoubleCol("imu_ax", rows.map { it.imuAccel.x }),
            ParquetColumn.DoubleCol("imu_ay", rows.map { it.imuAccel.y }),
            ParquetColumn.DoubleCol("imu_az", rows.map { it.imuAccel.z }),
            ParquetColumn.DoubleCol("imu_gx", rows.map { it.imuGyro.x }),
            ParquetColumn.DoubleCol("imu_gy", rows.map { it.imuGyro.y }),
            ParquetColumn.DoubleCol("imu_gz", rows.map { it.imuGyro.z }),
            ParquetColumn.DoubleCol("pose_x", rows.map { it.posePos.x }),
            ParquetColumn.DoubleCol("pose_y", rows.map { it.posePos.y }),
            ParquetColumn.DoubleCol("pose_z", rows.map { it.posePos.z }),
            ParquetColumn.DoubleCol("pose_qx", rows.map { it.poseQuat.x }),
            ParquetColumn.DoubleCol("pose_qy", rows.map { it.poseQuat.y }),
            ParquetColumn.DoubleCol("pose_qz", rows.map { it.poseQuat.z }),
            ParquetColumn.DoubleCol("pose_qw", rows.map { it.poseQuat.w }),
            ParquetColumn.StringCol("observation_state_json", rows.map { compactJson.encodeToString(it.observationState) }),
            ParquetColumn.StringCol("action_json", rows.map { compactJson.encodeToString(it.action) }),
        )

        ParquetWriter.write(
            outputFile = parquetFile,
            columns = columns,
            keyValueMetadata = mapOf(
                "nodedeck.episode_id" to safeId,
                "nodedeck.camera_role" to cameraRole.key,
                "nodedeck.peer_clock_offset_ns" to peerClockOffsetNs.toString(),
                "lerobot.codebase_version" to "v2.1",
            ),
        )

        var copiedVideo: File? = null
        var videoRelPath: String? = null
        if (videoMp4Source != null && videoMp4Source.exists() && videoMp4Source.length() > 0L) {
            videoRelPath = "videos/chunk-000/observation.images.${cameraRole.key}/episode_000000.mp4"
            val dest = File(datasetDir, videoRelPath)
            dest.parentFile?.mkdirs()
            videoMp4Source.copyTo(dest, overwrite = true)
            copiedVideo = dest
        }

        val infoObj = LeRobotInfoJson(
            robot_type = robotType,
            fps = fps,
            total_frames = rows.size,
            camera_role = cameraRole.key,
            peer_clock_offset_ns = peerClockOffsetNs,
            video_path = videoRelPath,
            features = mapOf(
                "timestamp" to "float64",
                "imu_accel" to "float64[3]",
                "imu_gyro" to "float64[3]",
                "pose_position" to "float64[3]",
                "pose_orientation" to "float64[4]",
                "observation.state" to "json_float64[]",
                "action" to "json_float64[]",
                "observation.images.${cameraRole.key}" to if (copiedVideo != null) "video/mp4" else "none",
            ),
        )
        val infoFile = File(metaDir, "info.json")
        infoFile.writeText(json.encodeToString(infoObj))

        val episodesFile = File(metaDir, "episodes.jsonl")
        episodesFile.writeText(
            compactJson.encodeToString(
                LeRobotEpisodeJsonLine(
                    episode_index = 0L,
                    tasks = listOf(taskDescription),
                    length = rows.size,
                ),
            ) + "\n",
        )

        val tasksFile = File(metaDir, "tasks.jsonl")
        tasksFile.writeText(
            compactJson.encodeToString(
                LeRobotTaskJsonLine(
                    task_index = 0L,
                    task = taskDescription,
                ),
            ) + "\n",
        )

        val zipFile = File(exportRoot, "lerobot_$safeId.zip")
        zipDirectory(datasetDir, zipFile)

        return ExportedLeRobotBundle(
            datasetDir = datasetDir,
            parquetFile = parquetFile,
            videoFile = copiedVideo,
            infoFile = infoFile,
            zipFile = zipFile,
            frameCount = rows.size,
        )
    }

    private fun zipDirectory(srcDir: File, zipFile: File) {
        if (zipFile.exists()) zipFile.delete()
        val basePath = srcDir.canonicalFile.toPath()
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            srcDir.walkTopDown()
                .filter { it.isFile }
                .forEach { file ->
                    val rel = basePath.relativize(file.canonicalFile.toPath()).toString().replace('\\', '/')
                    zos.putNextEntry(ZipEntry(rel))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
        }
    }
}

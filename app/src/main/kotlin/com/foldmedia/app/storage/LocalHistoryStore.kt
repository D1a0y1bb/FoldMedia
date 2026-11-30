package com.foldmedia.app.storage

import android.content.Context
import com.foldmedia.app.model.DownloadStatus
import com.foldmedia.app.model.DownloadTask
import com.foldmedia.app.model.ExtractedPost
import com.foldmedia.app.model.LivePhotoSaveMode
import com.foldmedia.app.model.MediaItem
import com.foldmedia.app.model.MediaKind
import com.foldmedia.app.model.PlatformType
import com.foldmedia.app.model.QualityOption
import com.foldmedia.app.model.SubtitleBandPreset
import com.foldmedia.app.model.VideoSubtitleRemoveMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

data class PersistedHistoryState(
    val historyPosts: List<ExtractedPost> = emptyList(),
    val tasks: List<DownloadTask> = emptyList()
)

/**
 * Disk-backed persistence store for recent extraction history and download tasks.
 */
class LocalHistoryStore(private val storageFile: File) {

    constructor(context: Context) : this(File(context.filesDir, HISTORY_FILE_NAME))

    fun load(): PersistedHistoryState {
        if (!storageFile.exists()) return PersistedHistoryState()
        return runCatching {
            val raw = storageFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) PersistedHistoryState() else deserialize(raw)
        }.getOrDefault(PersistedHistoryState())
    }

    fun save(historyPosts: List<ExtractedPost>, tasks: List<DownloadTask>) {
        runCatching {
            storageFile.parentFile?.mkdirs()
            val encoded = serialize(
                PersistedHistoryState(
                    historyPosts = historyPosts.take(MAX_HISTORY_POSTS),
                    tasks = tasks.take(MAX_TASKS)
                )
            )
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(storageFile)) {
                storageFile.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun clearHistory(remainingTasks: List<DownloadTask>) {
        save(historyPosts = emptyList(), tasks = remainingTasks)
    }

    @Serializable
    private data class SnapshotDto(
        val version: Int = 1,
        val historyPosts: List<ExtractedPostDto> = emptyList(),
        val tasks: List<DownloadTaskDto> = emptyList()
    )

    @Serializable
    private data class QualityOptionDto(
        val id: String,
        val label: String,
        val formatSelector: String,
        val isAudioOnly: Boolean = false,
        val resolution: String? = null
    )

    @Serializable
    private data class MediaItemDto(
        val id: String,
        val index: Int,
        val kind: String,
        val title: String,
        val imageUrl: String? = null,
        val videoUrl: String? = null,
        val width: Int = 0,
        val height: Int = 0,
        val durationMs: Long = 0L,
        val isSelected: Boolean = true,
        val qualityOptions: List<QualityOptionDto> = emptyList(),
        val selectedQualityId: String? = null,
        val backupVideoUrls: List<String> = emptyList(),
        val backupImageUrls: List<String> = emptyList(),
        val requiresYtDlpDownload: Boolean = false
    )

    @Serializable
    private data class ExtractedPostDto(
        val id: String,
        val platform: String,
        val originalInput: String,
        val resolvedUrl: String,
        val title: String,
        val caption: String,
        val authorName: String,
        val authorHandle: String = "",
        val items: List<MediaItemDto> = emptyList(),
        val engineUsed: String,
        val extractedAtMillis: Long = 0L
    )

    @Serializable
    private data class DownloadTaskDto(
        val id: String,
        val postTitle: String,
        val platform: String,
        val item: MediaItemDto,
        val livePhotoSaveMode: String,
        val videoSubtitleRemoveMode: String = VideoSubtitleRemoveMode.OFF.name,
        val subtitleBandPreset: String = SubtitleBandPreset.STANDARD.name,
        val sourceUrl: String = "",
        val status: String,
        val progress: Float = 0f,
        val statusMessage: String = "",
        val savedDisplayPaths: List<String> = emptyList(),
        val savedUris: List<String> = emptyList(),
        val errorMessage: String? = null,
        val createdAtMillis: Long = 0L
    )

    companion object {
        const val HISTORY_FILE_NAME = "foldmedia_history_v1.json"
        const val MAX_HISTORY_POSTS = 20
        const val MAX_TASKS = 40

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
        }

        internal fun serialize(state: PersistedHistoryState): String {
            val dto = SnapshotDto(
                version = 1,
                historyPosts = state.historyPosts.take(MAX_HISTORY_POSTS).map { it.toDto() },
                tasks = state.tasks.take(MAX_TASKS).map { it.toDto() }
            )
            return json.encodeToString(dto)
        }

        internal fun deserialize(raw: String): PersistedHistoryState {
            val dto = json.decodeFromString<SnapshotDto>(raw)
            return PersistedHistoryState(
                historyPosts = dto.historyPosts.take(MAX_HISTORY_POSTS).map { it.toModel() },
                tasks = dto.tasks.take(MAX_TASKS).map { normalizeTaskAfterRestart(it.toModel()) }
            )
        }

        private fun normalizeTaskAfterRestart(task: DownloadTask): DownloadTask {
            val isInFlight = task.status == DownloadStatus.QUEUED ||
                task.status == DownloadStatus.DOWNLOADING ||
                task.status == DownloadStatus.MERGING_LIVE_PHOTO ||
                task.status == DownloadStatus.SAVING_TO_GALLERY
            if (!isInFlight) return task
            return task.copy(
                status = DownloadStatus.FAILED,
                statusMessage = "应用重启中断，可点击重试",
                errorMessage = "下载在完成前中断，请点击重试"
            )
        }

        private fun QualityOption.toDto() = QualityOptionDto(
            id = id,
            label = label,
            formatSelector = formatSelector,
            isAudioOnly = isAudioOnly,
            resolution = resolution
        )

        private fun QualityOptionDto.toModel() = QualityOption(
            id = id,
            label = label,
            formatSelector = formatSelector,
            isAudioOnly = isAudioOnly,
            resolution = resolution
        )

        private fun MediaItem.toDto() = MediaItemDto(
            id = id,
            index = index,
            kind = kind.name,
            title = title,
            imageUrl = imageUrl,
            videoUrl = videoUrl,
            width = width,
            height = height,
            durationMs = durationMs,
            isSelected = isSelected,
            qualityOptions = qualityOptions.map { it.toDto() },
            selectedQualityId = selectedQualityId,
            backupVideoUrls = backupVideoUrls,
            backupImageUrls = backupImageUrls,
            requiresYtDlpDownload = requiresYtDlpDownload
        )

        private fun MediaItemDto.toModel() = MediaItem(
            id = id,
            index = index,
            kind = enumOrDefault(kind, MediaKind.IMAGE),
            title = title,
            imageUrl = imageUrl,
            videoUrl = videoUrl,
            width = width,
            height = height,
            durationMs = durationMs,
            isSelected = isSelected,
            qualityOptions = qualityOptions.map { it.toModel() },
            selectedQualityId = selectedQualityId,
            backupVideoUrls = backupVideoUrls,
            backupImageUrls = backupImageUrls,
            requiresYtDlpDownload = requiresYtDlpDownload
        )

        private fun ExtractedPost.toDto() = ExtractedPostDto(
            id = id,
            platform = platform.name,
            originalInput = originalInput,
            resolvedUrl = resolvedUrl,
            title = title,
            caption = caption,
            authorName = authorName,
            authorHandle = authorHandle,
            items = items.map { it.toDto() },
            engineUsed = engineUsed,
            extractedAtMillis = extractedAtMillis
        )

        private fun ExtractedPostDto.toModel() = ExtractedPost(
            id = id,
            platform = enumOrDefault(platform, PlatformType.UNKNOWN),
            originalInput = originalInput,
            resolvedUrl = resolvedUrl,
            title = title,
            caption = caption,
            authorName = authorName,
            authorHandle = authorHandle,
            items = items.map { it.toModel() },
            engineUsed = engineUsed,
            extractedAtMillis = extractedAtMillis
        )

        private fun DownloadTask.toDto() = DownloadTaskDto(
            id = id,
            postTitle = postTitle,
            platform = platform.name,
            item = item.toDto(),
            livePhotoSaveMode = livePhotoSaveMode.name,
            videoSubtitleRemoveMode = videoSubtitleRemoveMode.name,
            subtitleBandPreset = subtitleBandPreset.name,
            sourceUrl = sourceUrl,
            status = status.name,
            progress = progress,
            statusMessage = statusMessage,
            savedDisplayPaths = savedDisplayPaths,
            savedUris = savedUris,
            errorMessage = errorMessage,
            createdAtMillis = createdAtMillis
        )

        private fun DownloadTaskDto.toModel() = DownloadTask(
            id = id,
            postTitle = postTitle,
            platform = enumOrDefault(platform, PlatformType.UNKNOWN),
            item = item.toModel(),
            livePhotoSaveMode = enumOrDefault(livePhotoSaveMode, LivePhotoSaveMode.XIAOMI_MOTION_PHOTO),
            videoSubtitleRemoveMode = enumOrDefault(videoSubtitleRemoveMode, VideoSubtitleRemoveMode.OFF),
            subtitleBandPreset = enumOrDefault(subtitleBandPreset, SubtitleBandPreset.STANDARD),
            sourceUrl = sourceUrl,
            status = enumOrDefault(status, DownloadStatus.FAILED),
            progress = progress,
            statusMessage = statusMessage,
            savedDisplayPaths = savedDisplayPaths,
            savedUris = savedUris,
            errorMessage = errorMessage,
            createdAtMillis = createdAtMillis
        )

        private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T): T {
            return runCatching { enumValueOf<T>(name) }.getOrDefault(default)
        }
    }
}

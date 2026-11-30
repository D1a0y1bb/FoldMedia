package com.foldmedia.app.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.foldmedia.app.BuildConfig
import com.foldmedia.app.FoldMediaApp
import com.foldmedia.app.engine.YtDlpEngine
import com.foldmedia.app.media.DownloadManagerCoordinator
import com.foldmedia.app.model.AppTab
import com.foldmedia.app.model.DownloadStatus
import com.foldmedia.app.model.DownloadTask
import com.foldmedia.app.model.ExtractedPost
import com.foldmedia.app.model.LivePhotoSaveMode
import com.foldmedia.app.model.MediaItem
import com.foldmedia.app.model.MediaKind
import com.foldmedia.app.model.PlatformType
import com.foldmedia.app.model.SubtitleBandPreset
import com.foldmedia.app.model.VideoSubtitleRemoveMode
import com.foldmedia.app.parser.LinkSanitizer
import com.foldmedia.app.storage.LocalHistoryStore
import com.foldmedia.app.ui.fold.FoldPreviewOverride
import com.foldmedia.app.update.AppReleaseInfo
import com.foldmedia.app.update.InstallLaunchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val currentTab: AppTab = AppTab.EXTRACT,
    val urlInput: String = "",
    val detectedPlatform: PlatformType = PlatformType.UNKNOWN,
    val isExtracting: Boolean = false,
    val extractStageText: String = "本地引擎解析中...",
    val extractError: String? = null,
    val currentPost: ExtractedPost? = null,
    val historyPosts: List<ExtractedPost> = emptyList(),
    val tasks: List<DownloadTask> = emptyList(),
    val livePhotoSaveMode: LivePhotoSaveMode = LivePhotoSaveMode.XIAOMI_MOTION_PHOTO,
    val videoSubtitleRemoveMode: VideoSubtitleRemoveMode = VideoSubtitleRemoveMode.OFF,
    val subtitleBandPreset: SubtitleBandPreset = SubtitleBandPreset.STANDARD,
    val convertHeicToJpeg: Boolean = false,
    val foldPreviewOverride: FoldPreviewOverride = FoldPreviewOverride.AUTO,
    val previewItem: MediaItem? = null,
    val showPreviewDialog: Boolean = false,
    val activeLoginPlatform: PlatformType? = null,
    val isUpdatingEngine: Boolean = false,
    val engineUpdateMessage: String? = null,
    val cookieStatusMap: Map<PlatformType, Boolean> = emptyMap(),
    val clipboardBannerUrl: String? = null,
    val statusNotice: String? = null,
    val availableUpdate: AppReleaseInfo? = null,
    val showUpdateDialog: Boolean = false,
    val isCheckingAppUpdate: Boolean = false,
    val appUpdateMessage: String? = null,
    val isDownloadingUpdate: Boolean = false,
    val updateDownloadProgress: Float = 0f,
    val updateDownloadStatus: String = "",
    val downloadedUpdateApkPath: String? = null
) {
    val activeTaskCount: Int
        get() = tasks.count {
            it.status == DownloadStatus.QUEUED ||
                it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.MERGING_LIVE_PHOTO ||
                it.status == DownloadStatus.SAVING_TO_GALLERY
        }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as FoldMediaApp
    private val repository = app.extractorRepository
    private val cookieVault = app.cookieVault
    private val historyStore = app.historyStore
    private val ytDlpEngine = app.ytDlpEngine
    private val appUpdateManager = app.appUpdateManager
    private val coordinator = DownloadManagerCoordinator(
        appContext = app,
        httpClient = app.okHttpClient,
        cookieVault = cookieVault,
        extractorRepository = repository,
        ytDlpEngine = ytDlpEngine,
        mediaSaver = app.mediaSaver
    )

    private val prefs = app.getSharedPreferences("foldmedia_prefs", Context.MODE_PRIVATE)
    private val _uiState = MutableStateFlow(
        MainUiState(
            livePhotoSaveMode = runCatching {
                prefs.getString("live_photo_save_mode", LivePhotoSaveMode.XIAOMI_MOTION_PHOTO.name)
                    ?.let(LivePhotoSaveMode::valueOf)
            }.getOrNull() ?: LivePhotoSaveMode.XIAOMI_MOTION_PHOTO,
            videoSubtitleRemoveMode = runCatching {
                prefs.getString("subtitle_remove_mode", VideoSubtitleRemoveMode.OFF.name)
                    ?.let(VideoSubtitleRemoveMode::valueOf)
            }.getOrNull() ?: VideoSubtitleRemoveMode.OFF,
            subtitleBandPreset = runCatching {
                prefs.getString("subtitle_band_preset", SubtitleBandPreset.STANDARD.name)
                    ?.let(SubtitleBandPreset::valueOf)
            }.getOrNull() ?: SubtitleBandPreset.STANDARD,
            convertHeicToJpeg = prefs.getBoolean("convert_heic_to_jpeg", false)
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()
    val ytDlpStatus: StateFlow<YtDlpEngine.EngineStatus> = ytDlpEngine.status
    private var extractJob: Job? = null

    init {
        refreshCookieStatuses()
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { historyStore.load() }
            if (saved.historyPosts.isNotEmpty() || saved.tasks.isNotEmpty()) {
                _uiState.update { state ->
                    val mergedHistory = if (state.historyPosts.isEmpty()) saved.historyPosts else state.historyPosts
                    val mergedTasks = if (state.tasks.isEmpty()) saved.tasks else state.tasks
                    val restoredCurrent = state.currentPost ?: mergedHistory.firstOrNull()
                    state.copy(
                        historyPosts = mergedHistory,
                        tasks = mergedTasks,
                        currentPost = restoredCurrent,
                        detectedPlatform = restoredCurrent?.platform ?: state.detectedPlatform,
                        previewItem = state.previewItem ?: restoredCurrent?.items?.firstOrNull()
                    )
                }
            }
            delay(1200L)
            checkForAppUpdate(manual = false)
        }
    }

    private fun persistHistorySnapshot() {
        val snapshot = _uiState.value
        val posts = snapshot.historyPosts
        val tasks = snapshot.tasks
        viewModelScope.launch(Dispatchers.IO) {
            historyStore.save(posts, tasks)
        }
    }

    override fun onCleared() {
        val snapshot = _uiState.value
        historyStore.save(snapshot.historyPosts, snapshot.tasks)
        super.onCleared()
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(currentTab = tab) }
    }

    fun updateUrlInput(value: String) {
        val cleanUrl = LinkSanitizer.extractCleanUrl(value)
        val platform = cleanUrl?.let(LinkSanitizer::detectPlatform) ?: PlatformType.UNKNOWN
        _uiState.update {
            it.copy(
                urlInput = value,
                detectedPlatform = platform,
                extractError = null
            )
        }
    }

    fun handleIncomingShareText(sharedText: String) {
        updateUrlInput(sharedText)
        _uiState.update { it.copy(currentTab = AppTab.EXTRACT, clipboardBannerUrl = null) }
        extractCurrentUrl()
    }

    fun onClipboardDetected(clipboardText: String) {
        val cleanUrl = LinkSanitizer.extractCleanUrl(clipboardText) ?: return
        val platform = LinkSanitizer.detectPlatform(cleanUrl)
        if (platform == PlatformType.UNKNOWN) return
        if (cleanUrl == _uiState.value.urlInput.trim() ||
            cleanUrl == _uiState.value.currentPost?.resolvedUrl
        ) {
            return
        }
        _uiState.update { it.copy(clipboardBannerUrl = clipboardText) }
    }

    fun applyClipboardAndExtract() {
        val text = _uiState.value.clipboardBannerUrl ?: return
        _uiState.update { it.copy(clipboardBannerUrl = null) }
        updateUrlInput(text)
        extractCurrentUrl()
    }

    fun dismissClipboardBanner() {
        _uiState.update { it.copy(clipboardBannerUrl = null) }
    }

    fun extractCurrentUrl() {
        val raw = _uiState.value.urlInput.trim()
        if (raw.isBlank()) {
            _uiState.update { it.copy(extractError = "请先粘贴抖音、小红书、B站、微博、微信公众号/贴图、X 或 YouTube 链接") }
            return
        }
        if (_uiState.value.isExtracting) return

        val extractedUrls = LinkSanitizer.extractAllCleanUrls(raw)
        extractJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExtracting = true,
                    extractStageText = "正在识别链接...",
                    extractError = null,
                    statusNotice = null
                )
            }
            if (extractedUrls.size <= 1) {
                val result = runCatching {
                    repository.extract(raw) { stage ->
                        _uiState.update { it.copy(extractStageText = stage) }
                    }
                }
                result.onSuccess { post ->
                    _uiState.update { state ->
                        val updatedHistory = (listOf(post) + state.historyPosts.filterNot { it.id == post.id && it.platform == post.platform })
                            .take(LocalHistoryStore.MAX_HISTORY_POSTS)
                        state.copy(
                            isExtracting = false,
                            extractStageText = "本地引擎解析中...",
                            currentPost = post,
                            historyPosts = updatedHistory,
                            detectedPlatform = post.platform,
                            previewItem = post.items.firstOrNull(),
                            extractError = null
                        )
                    }
                    persistHistorySnapshot()
                }.onFailure { err ->
                    if (err is CancellationException) {
                        _uiState.update {
                            it.copy(
                                isExtracting = false,
                                extractStageText = "本地引擎解析中..."
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isExtracting = false,
                                extractStageText = "本地引擎解析中...",
                                extractError = err.message ?: "解析失败，请检查网络或尝试登录对应平台"
                            )
                        }
                    }
                }
            } else {
                var successCount = 0
                var lastFailure: String? = null
                extractedUrls.forEachIndexed { idx, singleUrl ->
                    val badge = LinkSanitizer.detectPlatform(singleUrl).shortBadge
                    _uiState.update {
                        it.copy(extractStageText = "批量解析 (${idx + 1}/${extractedUrls.size}) · $badge...")
                    }
                    val res = runCatching {
                        repository.extract(singleUrl) { stage ->
                            _uiState.update {
                                it.copy(extractStageText = "批量 (${idx + 1}/${extractedUrls.size}) $stage")
                            }
                        }
                    }
                    res.onSuccess { post ->
                        successCount++
                        _uiState.update { state ->
                            val updatedHistory = (listOf(post) + state.historyPosts.filterNot { it.id == post.id && it.platform == post.platform })
                                .take(LocalHistoryStore.MAX_HISTORY_POSTS)
                            state.copy(
                                currentPost = post,
                                historyPosts = updatedHistory,
                                detectedPlatform = post.platform,
                                previewItem = post.items.firstOrNull()
                            )
                        }
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        lastFailure = err.message
                    }
                }
                _uiState.update {
                    it.copy(
                        isExtracting = false,
                        extractStageText = "本地引擎解析中...",
                        extractError = if (successCount == 0) (lastFailure ?: "批量解析全部失败") else null,
                        statusNotice = if (successCount > 0) {
                            "批量解析完成：成功 $successCount/${extractedUrls.size} 条，已在左侧历史记录归档"
                        } else null
                    )
                }
                persistHistorySnapshot()
            }
        }
    }

    fun cancelExtraction() {
        extractJob?.cancel()
        extractJob = null
        _uiState.update {
            it.copy(
                isExtracting = false,
                extractStageText = "本地引擎解析中...",
                statusNotice = "已取消当前解析"
            )
        }
    }

    fun clearHistory() {
        _uiState.update {
            it.copy(
                historyPosts = emptyList(),
                statusNotice = "已清空最近提取记录"
            )
        }
        persistHistorySnapshot()
    }

    fun selectHistoryPost(post: ExtractedPost) {
        _uiState.update {
            it.copy(
                currentPost = post,
                detectedPlatform = post.platform,
                previewItem = post.items.firstOrNull(),
                extractError = null
            )
        }
    }

    fun toggleItemSelection(itemId: String) {
        _uiState.update { state ->
            val post = state.currentPost ?: return@update state
            val updatedItems = post.items.map { item ->
                if (item.id == itemId) item.copy(isSelected = !item.isSelected) else item
            }
            val updatedPost = post.copy(items = updatedItems)
            state.copy(
                currentPost = updatedPost,
                historyPosts = state.historyPosts.map { if (it.id == updatedPost.id) updatedPost else it }
            )
        }
    }

    fun selectAllItems() = applySelectionFilter { true }

    fun clearItemSelection() = applySelectionFilter { false }

    fun selectOnlyLivePhotos() = applySelectionFilter { it.kind == MediaKind.LIVE_PHOTO }

    fun selectOnlyStaticImages() = applySelectionFilter { it.kind == MediaKind.IMAGE }

    private fun applySelectionFilter(predicate: (MediaItem) -> Boolean) {
        _uiState.update { state ->
            val post = state.currentPost ?: return@update state
            val updatedPost = post.copy(items = post.items.map { it.copy(isSelected = predicate(it)) })
            state.copy(
                currentPost = updatedPost,
                historyPosts = state.historyPosts.map { if (it.id == updatedPost.id) updatedPost else it }
            )
        }
    }

    fun selectQualityOption(itemId: String, qualityId: String) {
        _uiState.update { state ->
            val post = state.currentPost ?: return@update state
            val updatedPost = post.copy(
                items = post.items.map { item ->
                    if (item.id == itemId) item.copy(selectedQualityId = qualityId) else item
                }
            )
            state.copy(currentPost = updatedPost)
        }
    }

    fun setLivePhotoSaveMode(mode: LivePhotoSaveMode) {
        prefs.edit().putString("live_photo_save_mode", mode.name).apply()
        _uiState.update { it.copy(livePhotoSaveMode = mode) }
    }

    fun setVideoSubtitleRemoveMode(mode: VideoSubtitleRemoveMode) {
        prefs.edit().putString("subtitle_remove_mode", mode.name).apply()
        _uiState.update { it.copy(videoSubtitleRemoveMode = mode) }
    }

    fun setSubtitleBandPreset(preset: SubtitleBandPreset) {
        prefs.edit().putString("subtitle_band_preset", preset.name).apply()
        _uiState.update { it.copy(subtitleBandPreset = preset) }
    }

    fun setConvertHeicToJpeg(enabled: Boolean) {
        prefs.edit().putBoolean("convert_heic_to_jpeg", enabled).apply()
        _uiState.update { it.copy(convertHeicToJpeg = enabled) }
    }

    fun setFoldPreviewOverride(override: FoldPreviewOverride) {
        _uiState.update { it.copy(foldPreviewOverride = override) }
    }

    fun cycleFoldPreviewOverride() {
        val entries = FoldPreviewOverride.entries
        _uiState.update { state ->
            val next = entries[(entries.indexOf(state.foldPreviewOverride) + 1) % entries.size]
            state.copy(foldPreviewOverride = next)
        }
    }

    fun openPreview(item: MediaItem) {
        _uiState.update { it.copy(previewItem = item, showPreviewDialog = true) }
    }

    fun closePreview() {
        _uiState.update { it.copy(showPreviewDialog = false) }
    }

    fun downloadSelectedItems() {
        val state = _uiState.value
        val post = state.currentPost ?: return
        val selected = post.items.filter { it.isSelected }
        if (selected.isEmpty()) {
            _uiState.update { it.copy(statusNotice = "请至少勾选一项图片或视频") }
            return
        }

        coordinator.enqueueItems(
            scope = viewModelScope,
            post = post,
            items = selected,
            livePhotoMode = state.livePhotoSaveMode,
            subtitleRemoveMode = state.videoSubtitleRemoveMode,
            subtitleBandPreset = state.subtitleBandPreset,
            convertHeicToJpeg = state.convertHeicToJpeg,
            onTaskCreated = { newTask ->
                _uiState.update { s ->
                    s.copy(
                        tasks = (listOf(newTask) + s.tasks).take(LocalHistoryStore.MAX_TASKS),
                        statusNotice = "已加入 ${selected.size} 项下载任务（可在「任务」查看进度）"
                    )
                }
                persistHistorySnapshot()
            },
            onTaskUpdated = { taskId, transform ->
                var transitionedToTerminal = false
                _uiState.update { s ->
                    s.copy(
                        tasks = s.tasks.map { old ->
                            if (old.id != taskId) old
                            else {
                                val next = transform(old)
                                if (old.status != next.status && (
                                        next.status == DownloadStatus.COMPLETED ||
                                            next.status == DownloadStatus.FAILED ||
                                            next.status == DownloadStatus.CANCELLED
                                        )
                                ) {
                                    transitionedToTerminal = true
                                }
                                next
                            }
                        }
                    )
                }
                if (transitionedToTerminal) {
                    persistHistorySnapshot()
                }
            }
        )
    }

    fun cancelDownloadTask(taskId: String) {
        coordinator.cancelTask(taskId) { id, transform ->
            _uiState.update { s ->
                s.copy(tasks = s.tasks.map { if (it.id == id) transform(it) else it })
            }
        }
        persistHistorySnapshot()
    }

    fun retryDownloadTask(taskId: String) {
        val state = _uiState.value
        val target = state.tasks.firstOrNull { it.id == taskId } ?: return
        coordinator.retryTask(
            scope = viewModelScope,
            task = target,
            convertHeicToJpeg = state.convertHeicToJpeg,
            onTaskUpdated = { id, transform ->
                var transitionedToTerminal = false
                _uiState.update { s ->
                    s.copy(
                        tasks = s.tasks.map { old ->
                            if (old.id != id) old
                            else {
                                val next = transform(old)
                                if (old.status != next.status && (
                                        next.status == DownloadStatus.COMPLETED ||
                                            next.status == DownloadStatus.FAILED ||
                                            next.status == DownloadStatus.CANCELLED
                                        )
                                ) {
                                    transitionedToTerminal = true
                                }
                                next
                            }
                        }
                    )
                }
                if (transitionedToTerminal) {
                    persistHistorySnapshot()
                }
            }
        )
    }

    fun clearCompletedTasks() {
        _uiState.update { state ->
            state.copy(
                tasks = state.tasks.filterNot {
                    it.status == DownloadStatus.COMPLETED ||
                        it.status == DownloadStatus.FAILED ||
                        it.status == DownloadStatus.CANCELLED
                }
            )
        }
        persistHistorySnapshot()
    }

    fun openPlatformLogin(platform: PlatformType) {
        _uiState.update { it.copy(activeLoginPlatform = platform) }
    }

    fun closePlatformLogin() {
        refreshCookieStatuses()
        _uiState.update { it.copy(activeLoginPlatform = null) }
    }

    fun clearPlatformLogin(platform: PlatformType) {
        cookieVault.clearPlatformCookies(platform)
        refreshCookieStatuses()
        _uiState.update { it.copy(statusNotice = "已清除 ${platform.displayName} 本地登录凭证") }
    }

    fun saveManualCookie(platform: PlatformType, cookieText: String) {
        cookieVault.setManualCookie(platform, cookieText)
        refreshCookieStatuses()
        _uiState.update { it.copy(statusNotice = "已更新 ${platform.displayName} 手动 Cookie") }
    }

    fun refreshCookieStatuses() {
        val map = listOf(
            PlatformType.DOUYIN,
            PlatformType.XIAOHONGSHU,
            PlatformType.X_TWITTER,
            PlatformType.YOUTUBE,
            PlatformType.BILIBILI,
            PlatformType.WEIBO
        ).associateWith { cookieVault.hasCookie(it) }
        _uiState.update { it.copy(cookieStatusMap = map) }
    }

    fun updateYtDlpEngine(useNightly: Boolean = false) {
        if (_uiState.value.isUpdatingEngine) return
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingEngine = true, engineUpdateMessage = "正在更新 yt-dlp 本地内核...") }
            val result = ytDlpEngine.updateEngine(useNightly)
            _uiState.update {
                it.copy(
                    isUpdatingEngine = false,
                    engineUpdateMessage = result.getOrElse { err -> "更新失败: ${err.message}" }
                )
            }
        }
    }

    fun dismissNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun checkForAppUpdate(manual: Boolean) {
        if (_uiState.value.isCheckingAppUpdate || _uiState.value.isDownloadingUpdate) return
        viewModelScope.launch {
            if (manual) {
                _uiState.update {
                    it.copy(
                        isCheckingAppUpdate = true,
                        appUpdateMessage = "正在检查 GitHub 新版本..."
                    )
                }
            } else {
                _uiState.update { it.copy(isCheckingAppUpdate = true) }
            }
            val res = appUpdateManager.checkLatestRelease(BuildConfig.VERSION_NAME)
            res.onSuccess { release ->
                if (release == null) {
                    _uiState.update {
                        it.copy(
                            isCheckingAppUpdate = false,
                            availableUpdate = null,
                            appUpdateMessage = if (manual) "当前已是最新版本 (v${BuildConfig.VERSION_NAME})" else it.appUpdateMessage
                        )
                    }
                } else {
                    val ignoredTag = prefs.getString("ignored_update_tag", "").orEmpty()
                    val shouldPopDialog = manual || release.tagName != ignoredTag
                    _uiState.update {
                        it.copy(
                            isCheckingAppUpdate = false,
                            availableUpdate = release,
                            showUpdateDialog = shouldPopDialog,
                            appUpdateMessage = "发现新版本 ${release.tagName}"
                        )
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isCheckingAppUpdate = false,
                        appUpdateMessage = if (manual) "检查更新失败: ${err.message ?: "网络异常"}" else it.appUpdateMessage
                    )
                }
            }
        }
    }

    fun openAvailableUpdateDialog() {
        if (_uiState.value.availableUpdate != null) {
            _uiState.update { it.copy(showUpdateDialog = true) }
        }
    }

    fun dismissUpdateDialog(ignoreThisVersion: Boolean = false) {
        val tag = _uiState.value.availableUpdate?.tagName
        if (ignoreThisVersion && !tag.isNullOrBlank()) {
            prefs.edit().putString("ignored_update_tag", tag).apply()
        }
        _uiState.update { it.copy(showUpdateDialog = false) }
    }

    fun startUpdateDownloadAndInstall() {
        val release = _uiState.value.availableUpdate ?: return
        if (_uiState.value.isDownloadingUpdate) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingUpdate = true,
                    updateDownloadProgress = 0f,
                    updateDownloadStatus = "准备下载 ${release.tagName}...",
                    appUpdateMessage = null
                )
            }
            val result = appUpdateManager.downloadUpdateApk(release) { progress, msg ->
                _uiState.update {
                    it.copy(
                        updateDownloadProgress = progress,
                        updateDownloadStatus = msg
                    )
                }
            }
            result.onSuccess { apkFile ->
                _uiState.update {
                    it.copy(
                        isDownloadingUpdate = false,
                        updateDownloadProgress = 1f,
                        updateDownloadStatus = "下载完成，正在拉起系统安装器...",
                        downloadedUpdateApkPath = apkFile.absolutePath
                    )
                }
                installDownloadedUpdate()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isDownloadingUpdate = false,
                        updateDownloadStatus = "",
                        appUpdateMessage = "更新包下载失败: ${err.message ?: "请检查网络后重试"}"
                    )
                }
            }
        }
    }

    fun installDownloadedUpdate() {
        val path = _uiState.value.downloadedUpdateApkPath ?: return
        val result = appUpdateManager.launchApkInstaller(app, File(path))
        when (result) {
            InstallLaunchResult.LAUNCHED -> {
                _uiState.update { it.copy(showUpdateDialog = false, statusNotice = "已打开系统安装器，按提示确认升级") }
            }
            InstallLaunchResult.NEED_PERMISSION -> {
                _uiState.update {
                    it.copy(appUpdateMessage = "请在系统设置中允许「叠影提取」安装未知应用，授权后返回点击「立即安装」")
                }
            }
            InstallLaunchResult.FAILED -> {
                _uiState.update {
                    it.copy(appUpdateMessage = "拉起系统安装器失败，可点击「浏览器打开」前往 GitHub 下载页面安装")
                }
            }
        }
    }
}

package com.foldmedia.app.storage

import com.foldmedia.app.model.DownloadStatus
import com.foldmedia.app.model.DownloadTask
import com.foldmedia.app.model.ExtractedPost
import com.foldmedia.app.model.LivePhotoSaveMode
import com.foldmedia.app.model.MediaItem
import com.foldmedia.app.model.MediaKind
import com.foldmedia.app.model.PlatformType
import com.foldmedia.app.model.SubtitleBandPreset
import com.foldmedia.app.model.VideoSubtitleRemoveMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalHistoryStoreTest {

    @Test
    fun roundTripsHistoryAndNormalizesInterruptedTasksOnReload() {
        val tempFile = File.createTempFile("foldmedia_history_test", ".json")
        tempFile.deleteOnExit()
        val store = LocalHistoryStore(tempFile)

        val item = MediaItem(
            id = "m1",
            index = 0,
            kind = MediaKind.VIDEO,
            title = "测试视频",
            imageUrl = "https://example.com/cover.jpg",
            backupImageUrls = listOf("https://bak.example.com/cover.jpg"),
            videoUrl = "https://example.com/video.mp4"
        )
        val post = ExtractedPost(
            id = "p1",
            platform = PlatformType.BILIBILI,
            originalInput = "https://www.bilibili.com/video/BV1xx411c7mD",
            resolvedUrl = "https://www.bilibili.com/video/BV1xx411c7mD",
            title = "B站测试视频",
            caption = "简介",
            authorName = "UP主",
            items = listOf(item),
            engineUsed = "B站元数据 + yt-dlp"
        )
        val completedTask = DownloadTask(
            id = "t_done",
            postTitle = post.title,
            platform = PlatformType.BILIBILI,
            item = item,
            livePhotoSaveMode = LivePhotoSaveMode.XIAOMI_MOTION_PHOTO,
            videoSubtitleRemoveMode = VideoSubtitleRemoveMode.DELOGO_BOTTOM,
            subtitleBandPreset = SubtitleBandPreset.TALL,
            sourceUrl = post.resolvedUrl,
            status = DownloadStatus.COMPLETED,
            progress = 1f,
            statusMessage = "已保存",
            savedDisplayPaths = listOf("Movies/FoldMedia/test.mp4"),
            savedUris = listOf("content://media/external/video/media/42")
        )
        val interruptedTask = DownloadTask(
            id = "t_active",
            postTitle = post.title,
            platform = PlatformType.WEIBO,
            item = item.copy(id = "m2", kind = MediaKind.IMAGE),
            livePhotoSaveMode = LivePhotoSaveMode.BOTH,
            sourceUrl = "https://m.weibo.cn/detail/12345",
            status = DownloadStatus.DOWNLOADING,
            progress = 0.5f,
            statusMessage = "下载中 50%"
        )

        store.save(listOf(post), listOf(completedTask, interruptedTask))
        val reloaded = store.load()

        assertEquals(1, reloaded.historyPosts.size)
        assertEquals(PlatformType.BILIBILI, reloaded.historyPosts[0].platform)
        assertEquals(listOf("https://bak.example.com/cover.jpg"), reloaded.historyPosts[0].items[0].backupImageUrls)

        assertEquals(2, reloaded.tasks.size)
        assertEquals(DownloadStatus.COMPLETED, reloaded.tasks[0].status)
        assertEquals(SubtitleBandPreset.TALL, reloaded.tasks[0].subtitleBandPreset)
        assertEquals(listOf("content://media/external/video/media/42"), reloaded.tasks[0].savedUris)

        assertEquals(DownloadStatus.FAILED, reloaded.tasks[1].status)
        assertTrue(reloaded.tasks[1].errorMessage?.contains("中断") == true)

        store.clearHistory(reloaded.tasks)
        val afterClear = store.load()
        assertTrue(afterClear.historyPosts.isEmpty())
        assertEquals(2, afterClear.tasks.size)
    }
}

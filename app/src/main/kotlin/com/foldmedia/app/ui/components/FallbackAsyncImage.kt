package com.foldmedia.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.foldmedia.app.model.MediaItem
import top.yukonga.miuix.kmp.theme.MiuixTheme

fun buildMediaImageCandidates(item: MediaItem): List<String> {
    return (listOfNotNull(item.imageUrl) + item.backupImageUrls)
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
}

fun buildImageRequestHeaders(url: String): Map<String, String> {
    val lower = url.lowercase()
    return when {
        lower.contains("xhscdn") || lower.contains("xiaohongshu") -> mapOf(
            "Referer" to "https://www.xiaohongshu.com/"
        )
        lower.contains("douyin") || lower.contains("amemv") || lower.contains("byteimg") -> mapOf(
            "Referer" to "https://www.douyin.com/"
        )
        lower.contains("hdslb.com") || lower.contains("bilibili.com") -> mapOf(
            "Referer" to "https://www.bilibili.com/"
        )
        lower.contains("sinaimg.cn") || lower.contains("weibo.") -> mapOf(
            "Referer" to "https://m.weibo.cn/"
        )
        lower.contains("qpic.cn") || lower.contains("weixin.qq.com") -> mapOf(
            "Referer" to "https://mp.weixin.qq.com/"
        )
        lower.contains("twimg.com") -> mapOf(
            "Referer" to "https://x.com/"
        )
        else -> emptyMap()
    }
}

/**
 * Multi-candidate Coil 3 image view that automatically steps through backup URLs if the primary CDN fails.
 */
@Composable
fun FallbackAsyncImage(
    urls: List<String>,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop
) {
    val candidates = remember(urls) {
        urls.map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }
    if (candidates.isEmpty()) {
        Box(modifier = modifier.background(MiuixTheme.colorScheme.secondaryContainer))
        return
    }

    var activeIndex by remember(candidates) { mutableIntStateOf(0) }
    val safeIndex = activeIndex.coerceIn(0, candidates.lastIndex)
    val currentUrl = candidates[safeIndex]
    val context = LocalContext.current

    val request = remember(currentUrl) {
        val headerMap = buildImageRequestHeaders(currentUrl)
        val headers = NetworkHeaders.Builder().apply {
            headerMap.forEach { (k, v) -> set(k, v) }
        }.build()
        ImageRequest.Builder(context)
            .data(currentUrl)
            .crossfade(true)
            .httpHeaders(headers)
            .build()
    }

    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = contentScale,
        onError = {
            if (safeIndex + 1 < candidates.size) {
                activeIndex = safeIndex + 1
            }
        },
        modifier = modifier
    )
}

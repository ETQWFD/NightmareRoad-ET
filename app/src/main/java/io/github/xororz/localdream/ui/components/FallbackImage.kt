package io.github.xororz.localdream.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.mutableStateOf
import android.graphics.Bitmap
import androidx.compose.ui.platform.LocalContext

/**
 * Image with a mirror fallback chain.
 *
 * GitHub-hosted media is read through jsDelivr first (reachable from mainland
 * China) and raw.githubusercontent as the canonical fallback. When the first
 * URL 404s (jsDelivr lags a few minutes behind a fresh upload) we advance to the
 * next candidate instead of showing a black tile, which is what made the
 * gallery look broken.
 */
@Composable
fun FallbackImage(
    urls: List<String>,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    zoomable: Boolean = false,
    /** 解码目标尺寸（px）。网格 480、预览 2048，避免小图按 1080 解码浪费内存。 */
    decodeSize: Int = 1080,
    /** 缩略图用 RGB_565，内存/解码时间再降一半，肉眼基本无差。 */
    rgb565: Boolean = false,
) {
    var attempt by remember(urls) { mutableIntStateOf(0) }
    var imgReady by remember(urls.firstOrNull(), attempt) { mutableStateOf(false) }
    var failed by remember(urls) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(urls) {
        attempt = 0
        imgReady = false
        failed = false
    }
    var scale by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    var offset by remember { androidx.compose.runtime.mutableStateOf(Offset.Zero) }
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        val ctx = LocalContext.current
        // et.269: race the first six mirrors in parallel instead of trying
        // them one after another. Each tile gets a 16 KB 256px thumbnail
        // first, so six parallel probes cost less than one old 768px image.
        val batch = remember(urls, attempt) {
            urls.drop(attempt * MAX_RACE_PER_ATTEMPT).take(MAX_RACE_PER_ATTEMPT)
        }
        val req = remember(batch, decodeSize, rgb565) {
            ImageRequest.Builder(ctx)
                .data(MirrorRequest(batch))
                .size(Size(decodeSize, decodeSize))
                .bitmapConfig(if (rgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888)
                .diskCachePolicy(CachePolicy.ENABLED)
                .networkCachePolicy(CachePolicy.ENABLED)
                .crossfade(true)
                .build()
        }
        val imgAlpha by animateFloatAsState(
            targetValue = if (imgReady) 1f else 0f,
            animationSpec = tween(200),
            label = "fallbackImageAlpha",
        )
        AsyncImage(
            model = req,
            contentDescription = contentDescription,
            contentScale = contentScale,
            filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
            onSuccess = { imgReady = true },
            modifier = Modifier.fillMaxSize().alpha(imgAlpha).then(
                if (!zoomable) Modifier else Modifier
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            offset = if (scale <= 1f) Offset.Zero else offset + pan
                        }
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    )
            ),
            onError = {
                if (!failed && (attempt + 1) * MAX_RACE_PER_ATTEMPT < urls.size) {
                    attempt++
                    imgReady = false
                } else {
                    failed = true
                }
            },
        )
    }
}

private const val MAX_RACE_PER_ATTEMPT = 6

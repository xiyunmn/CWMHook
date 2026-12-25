package com.xiyunmn.cwmhook.feature.bookdetail

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.bookdetail.BookCoverHost
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.InfiniteProgressIndicator
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

@Composable
internal fun BookCoverPage(activity: Activity, source: BookCoverHost.Original, close: () -> Unit) {
    val app = activity.applicationContext
    val title = stringResource(R.string.book_cover_title)
    var attempt by remember { mutableIntStateOf(0) }
    var image by remember { mutableStateOf<OriginalCover?>(null) }
    var failed by remember { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attempt) {
        if (!ModuleLifetime.beginTask()) return@LaunchedEffect
        try {
            failed = false
            image = runInterruptible(Dispatchers.IO) { OriginalCover.load(app, source) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        } finally {
            ModuleLifetime.finishTask()
        }
    }

    fun save() {
        val current = image ?: return
        if (saving) return
        if (Build.VERSION.SDK_INT < 29 &&
            activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(activity, "请允许刺猬猫访问存储空间后重试", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            if (saving || !ModuleLifetime.beginTask()) return@launch
            saving = true
            try {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { current.save(app, source.bookId) }.isSuccess
                }
                Toast.makeText(app, if (saved) "已保存到相册" else "保存失败，请重试", Toast.LENGTH_SHORT).show()
            } finally {
                saving = false
                ModuleLifetime.finishTask()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val current = image
        when {
            current != null -> ZoomCover(current.preview, title) { chrome = !chrome }
            failed -> TextButton(
                stringResource(R.string.book_cover_retry), onClick = { attempt++ },
                colors = ButtonDefaults.textButtonColors(color = Color.White.copy(alpha = .16f), textColor = Color.White),
            )
            else -> InfiniteProgressIndicator(size = 30.dp)
        }
        AnimatedVisibility(
            visible = chrome,
            modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp, vertical = 10.dp),
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(160)),
        ) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .72f), CircleShape),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = close, modifier = Modifier.size(48.dp), material = false) {
                    ModuleIcon(Lucide.drawable.lucide_ic_arrow_left, Modifier.size(22.dp),
                        description = stringResource(R.string.module_back), tint = Color.White)
                }
                Text(title, style = COUITheme.textStyles.bodyM, color = Color.White,
                    fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 1)
                IconButton(onClick = ::save, enabled = current != null && !saving,
                    modifier = Modifier.size(48.dp), material = false) {
                    if (saving) InfiniteProgressIndicator(size = 20.dp)
                    else ModuleIcon(Lucide.drawable.lucide_ic_download, Modifier.size(21.dp),
                        description = stringResource(R.string.book_cover_save),
                        tint = if (current == null) Color.White.copy(alpha = .4f) else Color.White)
                }
            }
        }
    }
}

@Composable
private fun ZoomCover(preview: Drawable, title: String, tap: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        if (width <= 0f || height <= 0f) return@BoxWithConstraints
        key(preview, width, height) {
            val imageWidth = preview.intrinsicWidth
            val imageHeight = preview.intrinsicHeight
            val fit = minOf(width / imageWidth, height / imageHeight)
            val center = Offset(width / 2, height / 2)
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            var animation by remember { mutableStateOf<Job?>(null) }
            val scope = rememberCoroutineScope()

            fun transform(point: Offset, pan: Offset, zoom: Float) {
                val next = zoom.coerceIn(1f, 6f)
                val maxX = ((imageWidth * fit * next - width) / 2).coerceAtLeast(0f)
                val maxY = ((imageHeight * fit * next - height) / 2).coerceAtLeast(0f)
                val pivot = point - center
                val moved = pivot + (offset - pivot) * (next / scale) + pan
                offset = Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
                scale = next
            }

            AndroidView(
                factory = { context ->
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = title
                        setImageDrawable(preview)
                    }
                },
                onRelease = { it.setImageDrawable(null) },
                modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tap() },
                        onDoubleTap = { point ->
                            animation?.cancel()
                            animation = scope.launch {
                                val target = if (scale > 1.15f) 1f else 2.5f
                                animate(scale, target, animationSpec = tween(190)) { value, _ ->
                                    transform(point, Offset.Zero, value)
                                }
                            }
                        },
                    )
                }.pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        animation?.cancel()
                        transform(centroid, pan, scale * zoom)
                    }
                }.graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
            if (preview is AnimatedImageDrawable) {
                LifecycleResumeEffect(preview) {
                    preview.start()
                    onPauseOrDispose { preview.stop() }
                }
            }
        }
    }
}

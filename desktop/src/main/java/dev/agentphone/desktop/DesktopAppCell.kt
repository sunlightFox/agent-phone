package dev.agentphone.desktop

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.agentphone.contracts.DesktopEntry
import dev.agentphone.contracts.IconSource
import dev.agentphone.contracts.LaunchOrigin
import dev.agentphone.contracts.LaunchRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun DesktopAppCell(
    entry: DesktopEntry,
    iconSize: Dp,
    labelStyle: TextStyle,
    onLaunch: (LaunchRequest) -> Unit,
    modifier: Modifier = Modifier,
) {
    val launch by rememberUpdatedState(onLaunch)
    val request = LaunchRequest(entry.appId, LaunchOrigin.MANUAL_DESKTOP)
    Column(
        modifier = modifier
            .wrapContentSize()
            .pointerInput(entry.appId) {
                detectTapGestures(onLongPress = {}, onTap = { launch(request) })
            }
            .clearAndSetSemantics {
                contentDescription = entry.displayName
                role = Role.Button
                onClick {
                    launch(request)
                    true
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        key(entry.iconSource) {
            DesktopIcon(entry.iconSource, iconSize, Modifier.weight(1f, fill = false).size(iconSize))
        }
        Spacer(Modifier.height(iconLabelGap))
        Text(
            text = entry.displayName,
            style = labelStyle,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(horizontal = 2.dp),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal enum class PackageIconChoice { HOST, APK_ARCHIVE, PLACEHOLDER }

internal fun choosePackageIconSource(hostIconFound: Boolean, archiveFound: Boolean): PackageIconChoice =
    when {
        hostIconFound -> PackageIconChoice.HOST
        archiveFound -> PackageIconChoice.APK_ARCHIVE
        else -> PackageIconChoice.PLACEHOLDER
    }

internal enum class BuiltInIconKind { DSH, UNKNOWN }
internal fun builtInIconKind(name: String) =
    if (name == "dsh") BuiltInIconKind.DSH else BuiltInIconKind.UNKNOWN

@Composable
private fun DesktopIcon(source: IconSource, iconSize: Dp, modifier: Modifier) {
    val image = when (source) {
        is IconSource.PackageIcon -> packageIcon(source, iconSize)
        is IconSource.ApkIcon -> packageIcon(IconSource.PackageIcon(source.packageName, source.apkPath), iconSize)
        is IconSource.BuiltIn, IconSource.Placeholder -> null
    }
    when {
        image != null -> Image(image, contentDescription = null, modifier = modifier)
        source is IconSource.BuiltIn && builtInIconKind(source.name) == BuiltInIconKind.DSH -> DshIcon(modifier)
        else -> PlaceholderIcon(modifier)
    }
}

@Composable
private fun DshIcon(modifier: Modifier) {
    Canvas(modifier) {
        val side = size.minDimension
        val radius = side * 0.23f
        drawRoundRect(Color(0xFF123B70), size = Size(side, side),
            cornerRadius = CornerRadius(radius, radius))
        // A white whale-like mark and two waves stay clear on light and dark wallpapers.
        val body = Path().apply {
            moveTo(side * .23f, side * .55f)
            cubicTo(side * .31f, side * .35f, side * .58f, side * .32f, side * .72f, side * .49f)
            cubicTo(side * .68f, side * .66f, side * .49f, side * .73f, side * .33f, side * .65f)
            cubicTo(side * .28f, side * .63f, side * .25f, side * .59f, side * .23f, side * .55f)
            close()
        }
        drawPath(body, Color.White)
        val tail = Path().apply {
            moveTo(side * .69f, side * .48f)
            lineTo(side * .84f, side * .39f)
            lineTo(side * .80f, side * .55f)
            lineTo(side * .84f, side * .66f)
            lineTo(side * .68f, side * .60f)
            close()
        }
        drawPath(tail, Color.White)
        drawCircle(Color(0xFF123B70), radius = side * .018f,
            center = Offset(side * .37f, side * .51f))
        drawLine(Color.White, Offset(side * .20f, side * .76f), Offset(side * .48f, side * .76f),
            strokeWidth = side * .035f, cap = StrokeCap.Round)
        drawLine(Color.White.copy(alpha = .82f), Offset(side * .55f, side * .76f),
            Offset(side * .80f, side * .76f), strokeWidth = side * .035f, cap = StrokeCap.Round)
    }
}

@Composable
private fun PlaceholderIcon(modifier: Modifier) {
    val color = MaterialTheme.colorScheme.outline
    Canvas(modifier) {
        val radius = size.minDimension * 0.22f
        drawRoundRect(color, cornerRadius = CornerRadius(radius, radius))
    }
}

private data class IconCacheKey(
    val packageName: String,
    val apkPath: String,
    val modified: Long,
    val length: Long,
    val pixels: Int,
)
private val archiveIcons = object : LruCache<IconCacheKey, ImageBitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: IconCacheKey, value: ImageBitmap) = value.width * value.height * 4
}

@Suppress("DEPRECATION") // The int flags overload also supports API 28.
private fun loadArchiveIcon(pm: PackageManager, source: IconSource.PackageIcon, pixels: Int): ImageBitmap? {
    val path = source.apkPath ?: return null
    val apk = File(path)
    if (!apk.isFile || !apk.canRead()) return null
    val key = IconCacheKey(source.packageName, path, apk.lastModified(), apk.length(), pixels)
    archiveIcons.get(key)?.let { return it }
    val archive = pm.getPackageArchiveInfo(key.apkPath, 0) ?: return null
    if (archive.packageName != key.packageName) return null
    val app = archive.applicationInfo ?: return null
    app.sourceDir = key.apkPath
    app.publicSourceDir = key.apkPath
    return app.loadIcon(pm).render(key.pixels).also { archiveIcons.put(key, it) }
}

private fun Drawable.render(pixels: Int): ImageBitmap {
    val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
    setBounds(0, 0, pixels, pixels)
    draw(BitmapCanvas(bitmap))
    return bitmap.asImageBitmap()
}

private fun loadPackageIcon(pm: PackageManager, source: IconSource.PackageIcon, pixels: Int): ImageBitmap? {
    val host = try {
        pm.getApplicationIcon(source.packageName).render(pixels)
    } catch (_: Exception) {
        null
    }
    val archive = if (host == null) {
        try {
            loadArchiveIcon(pm, source, pixels)
        } catch (_: Exception) {
            null
        }
    } else null
    return when (choosePackageIconSource(host != null, archive != null)) {
        PackageIconChoice.HOST -> host
        PackageIconChoice.APK_ARCHIVE -> archive
        PackageIconChoice.PLACEHOLDER -> null
    }
}

@Composable
private fun packageIcon(source: IconSource.PackageIcon, iconSize: Dp): ImageBitmap? {
    val context = LocalContext.current
    val pixels = with(LocalDensity.current) { iconSize.roundToPx().coerceAtLeast(1) }
    val image by produceState<ImageBitmap?>(null, context, source, pixels) {
        value = withContext(Dispatchers.IO) {
            loadPackageIcon(context.packageManager, source, pixels)
        }
    }
    return image
}

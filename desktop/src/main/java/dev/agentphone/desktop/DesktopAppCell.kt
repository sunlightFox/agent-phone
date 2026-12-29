package dev.agentphone.desktop

import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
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
import androidx.compose.ui.graphics.ImageBitmap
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
                // 消耗长按，避免松手时误启动。横向拖动由分页器接管。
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

@Composable
private fun DesktopIcon(source: IconSource, iconSize: Dp, modifier: Modifier) {
    val image = when (source) {
        is IconSource.PackageIcon -> packageIcon(source.packageName, iconSize)
        is IconSource.BuiltIn, IconSource.Placeholder -> null
    }
    if (image != null) {
        Image(bitmap = image, contentDescription = null, modifier = modifier)
    } else {
        val color = MaterialTheme.colorScheme.outline
        Canvas(modifier) {
            val radius = size.minDimension * 0.22f
            drawRoundRect(color, cornerRadius = CornerRadius(radius, radius))
        }
    }
}

@Composable
private fun packageIcon(packageName: String, iconSize: Dp): ImageBitmap? {
    val context = LocalContext.current
    val pixels = with(LocalDensity.current) { iconSize.roundToPx().coerceAtLeast(1) }
    val image by produceState<ImageBitmap?>(null, context, packageName, pixels) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, pixels, pixels)
                drawable.draw(BitmapCanvas(bitmap))
                bitmap.asImageBitmap()
            }.getOrNull()
        }
    }
    return image
}

package dev.agentphone.desktop

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

@Composable
fun ErrorDetailsDialog(name: String, code: String, message: String, onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val title = "$name · [$code]"
    AlertDialog(
        onDismissRequest = onClose,
        title = { SelectionContainer { Text(title) } },
        text = {
            SelectionContainer(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(message)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
        dismissButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString("$title\n$message")) }) { Text("复制错误") }
        },
    )
}

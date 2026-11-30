package iecxiv.yewdroid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ACCENT = Color(0xFF98C379)
private val MUTED = Color(0xFF7F848E)

@Composable
private fun queueModeName(mode: QueueMode): String = stringResource(
    when (mode) {
        QueueMode.NONE -> R.string.feat_queue_none
        QueueMode.PAGE -> R.string.feat_queue_page
        QueueMode.RELATED -> R.string.feat_queue_related
    }
)

/** The queue-mode picker of the client, with the "save as playlist" button when there are results to save. */
@Composable
internal fun QueueModeRow(mode: QueueMode, showSave: Boolean, onPick: (QueueMode) -> Unit, onSave: () -> Unit) {
    val small = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED)
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(R.string.feat_queue_label), style = small)
        Box(Modifier.weight(1f)) {
            Text(
                queueModeName(mode) + " \u25BE",
                style = small.copy(color = ACCENT),
                modifier = Modifier.clickable { menu = true }.padding(horizontal = 8.dp, vertical = 8.dp)
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                QueueMode.values().forEach { value ->
                    DropdownMenuItem(
                        text = { Text(queueModeName(value)) },
                        onClick = {
                            menu = false
                            onPick(value)
                        }
                    )
                }
            }
        }
        if (showSave) {
            TextButton(
                onClick = onSave,
                colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)
            ) { Text(stringResource(R.string.client_save_playlist), fontSize = 12.sp) }
        }
    }
}

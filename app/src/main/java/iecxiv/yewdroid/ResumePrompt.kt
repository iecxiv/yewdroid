package iecxiv.yewdroid

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)

/** True once the app looked, in this run, for something to continue. */
private object ResumeGate {
    var checked = false
}

private fun clock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** When the app opens with nothing playing and a queue was kept from last time, offers to continue it. */
@Composable
fun ResumePrompt() {
    val ctx = LocalContext.current
    val playing by TerminalHub.playing.collectAsState()
    var saved by remember { mutableStateOf<ResumeState?>(null) }
    LaunchedEffect(Unit) {
        if (!ResumeGate.checked) {
            ResumeGate.checked = true
            if (!UiPrefs.resumeEnabled(ctx)) {
                // The user turned it off in Settings: nothing is offered and what was kept is dropped.
                TerminalHub.clearResume(ctx)
            } else if (!TerminalHub.playing.value) {
                saved = TerminalHub.loadResume(ctx)
            }
        }
    }
    val pending = saved
    if (pending == null || playing) return
    val track = pending.items[pending.index]
    AlertDialog(
        onDismissRequest = { saved = null },
        containerColor = Color(0xFF1B1B1B),
        title = {
            Text(
                stringResource(R.string.resume_title),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 16.sp, color = FG)
            )
        },
        text = {
            Text(
                stringResource(R.string.resume_text, track.title, clock(pending.positionMs)),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = FG)
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    saved = null
                    NativePlayback.resume(pending.items, pending.index, pending.positionMs)
                },
                colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)
            ) { Text(stringResource(R.string.resume_continue)) }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    saved = null
                    TerminalHub.clearResume(ctx)
                },
                colors = ButtonDefaults.textButtonColors(contentColor = Color.Gray)
            ) { Text(stringResource(R.string.resume_no)) }
        }
    )
}

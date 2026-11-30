package iecxiv.yewdroid

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)
private val MUTED = Color(0xFF7F848E)
private val DIALOG = Color(0xFF1B1B1B)
private val ERROR = Color(0xFFE06C75)

/** Keep existing naming rules for compatibility with saved playlists and the future console. */
internal fun playlistName(raw: String): String? {
    val name = raw.trim().replace(' ', '-')
    if (name.isEmpty()) return null
    if (!(name[0].isLetter() || name[0] == '_')) return null
    return if (name.all { it.isLetterOrDigit() || it == '-' || it == '_' }) name else null
}

@Composable
private fun DarkDialog(title: String, onDismiss: () -> Unit, confirm: @Composable () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, containerColor = DIALOG, titleContentColor = ACCENT,
        textContentColor = FG, title = { Text(title, fontFamily = FontFamily.Monospace, fontSize = 16.sp) },
        text = content, confirmButton = confirm, dismissButton = {
            TextButton(onClick = onDismiss, colors = ButtonDefaults.textButtonColors(contentColor = MUTED)) {
                Text(stringResource(R.string.dialog_cancel))
            }
        })
}

@Composable
internal fun NameDialog(title: String, confirmLabel: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit, initial: String = "") {
    var text by remember { mutableStateOf(initial) }
    val valid = playlistName(text)
    val invalid = text.isNotBlank() && valid == null
    DarkDialog(title, onDismiss, confirm = {
        TextButton(onClick = { valid?.let(onConfirm) }, enabled = valid != null,
            colors = ButtonDefaults.textButtonColors(contentColor = ACCENT, disabledContentColor = MUTED)) { Text(confirmLabel) }
    }) {
        Column {
            BasicTextField(value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().border(1.dp, if (invalid) ERROR else ACCENT, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                singleLine = true, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Color.White),
                cursorBrush = SolidColor(ACCENT), keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { valid?.let(onConfirm) }),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth()) {
                        if (text.isEmpty()) Text(stringResource(R.string.playlist_name_hint),
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MUTED))
                        inner()
                    }
                })
            if (invalid) Text(stringResource(R.string.playlist_name_invalid),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = ERROR),
                modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
internal fun ConfirmDialog(title: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    DarkDialog(title, onDismiss, confirm = {
        TextButton(onClick = onConfirm, colors = ButtonDefaults.textButtonColors(contentColor = ERROR)) { Text(confirmLabel) }
    }, content = {})
}

package iecxiv.yewdroid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val SubFg = Color(0xFFDCDFE4)
private val SubMuted = Color(0xFF7F848E)
private val SubError = Color(0xFFE06C75)

/** The followed channels: tap one to open it, or cancel the subscription. */
@Composable
internal fun SubscriptionsScreen(onOpen: (Subscription) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by SubscriptionStore.items.collectAsState()
    val error by SubscriptionStore.error.collectAsState()
    Column(modifier) {
        error?.let {
            Text(it, color = SubError, modifier = Modifier.padding(8.dp))
            TextButton(onClick = { scope.launch { SubscriptionStore.load(ctx.applicationContext) } }) { Text("Reintentar") }
        }
        val current = list
        if (current == null) {
            Text("\u2026", color = SubMuted, modifier = Modifier.padding(12.dp))
        } else if (current.isEmpty()) {
            Text(stringResource(R.string.ns_subs_empty), color = SubMuted, modifier = Modifier.padding(12.dp))
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(current, key = { it.key }) { sub ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(sub) }.padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(sub.name, color = SubFg, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { scope.launch { SubscriptionStore.remove(sub.key) } }) {
                            Text(stringResource(R.string.ns_unsubscribe))
                        }
                    }
                }
            }
        }
    }
}

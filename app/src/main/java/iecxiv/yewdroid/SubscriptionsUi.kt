package iecxiv.yewdroid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val SubFg = Color(0xFFDCDFE4)
private val SubMuted = Color(0xFF7F848E)
private val SubError = Color(0xFFE06C75)
private val SubAccent = Color(0xFF98C379)

/** The followed channels (tap one to open it, or cancel the subscription) and the feed of their newest videos. */
@Composable
internal fun SubscriptionsScreen(onOpen: (Subscription) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by SubscriptionStore.items.collectAsState()
    val error by SubscriptionStore.error.collectAsState()
    var showFeed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showFeed, list) {
        val current = list
        if (showFeed && current != null) SubscriptionFeed.ensureFresh(current)
    }
    Column(modifier) {
        error?.let {
            Text(it, color = SubError, modifier = Modifier.padding(8.dp))
            TextButton(onClick = { scope.launch { SubscriptionStore.load(ctx.applicationContext) } }) { Text("Reintentar") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            TextButton(onClick = { showFeed = false }) {
                Text(stringResource(R.string.feed_channels), color = if (showFeed) SubMuted else SubAccent)
            }
            TextButton(onClick = { showFeed = true }) {
                Text(stringResource(R.string.feed_new), color = if (showFeed) SubAccent else SubMuted)
            }
        }
        val current = list
        if (current == null) {
            Text("\u2026", color = SubMuted, modifier = Modifier.padding(12.dp))
        } else if (showFeed) {
            FeedList(current, Modifier.weight(1f).fillMaxWidth())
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

/** The newest videos of [subs], newest first; a tap plays that video with the rest of the list as the queue. */
@Composable
private fun FeedList(subs: List<Subscription>, modifier: Modifier) {
    val feed by SubscriptionFeed.items.collectAsState()
    val loading by SubscriptionFeed.loading.collectAsState()
    val done by SubscriptionFeed.done.collectAsState()
    val failed by SubscriptionFeed.failed.collectAsState()
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val status = when {
                loading -> stringResource(R.string.feed_loading, done, subs.size)
                failed > 0 -> stringResource(R.string.feed_failed, failed)
                else -> ""
            }
            Text(status, color = SubMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { SubscriptionFeed.refresh(subs) }, enabled = !loading) {
                Text(stringResource(R.string.feed_refresh), color = if (loading) SubMuted else SubAccent)
            }
        }
        if (feed.isEmpty() && !loading) {
            Text(stringResource(R.string.feed_empty), color = SubMuted, modifier = Modifier.padding(12.dp))
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(feed, key = { it.id }) { video ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { NativePlayback.play(feed, video, NativeMode.REST) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Thumbnail(video.id, Modifier.width(96.dp).height(54.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(video.title, color = SubFg, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                            val detail = listOf(video.author, video.date).filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
                            if (detail.isNotEmpty()) {
                                Text(detail, color = SubMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

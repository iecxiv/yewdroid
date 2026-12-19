package iecxiv.yewdroid

import android.content.res.Configuration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch

private val BG = Color(0xFF0C0C0C)
private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)
private val MUTED = Color(0xFF7F848E)
private val WARN = Color(0xFFE5C07B)

private fun lengthLabel(seconds: Int): String {
    val hours = seconds / 3600
    val minutes = seconds % 3600 / 60
    val secs = seconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, secs) else "%d:%02d".format(minutes, secs)
}

/** The speed as shown on the button: 1.0x, 1.25x... */
private fun speedLabel(speed: Float): String = "%.2f".format(speed).trimEnd('0').let { if (it.endsWith(".")) it + "0" else it } + "x"

/**
 * Size of the artwork shown in the expanded player in portrait when there is no video. Like the video, it never
 * takes more than a third of the screen height, so the progress bar and the controls below stay on screen. In
 * landscape without video the artwork is laid out beside the controls instead (see PlayerScreen).
 */
@Composable
private fun artworkBoxModifier(): Modifier {
    val third = (LocalConfiguration.current.screenHeightDp / 3).dp
    return Modifier.heightIn(max = third).aspectRatio(16f / 9f)
}

/**
 * The thumbnail of the track with this id. Thumbnail keeps the image it had when its id changes, so the player
 * (which stays on screen while the track changes) starts it afresh for every track.
 */
@Composable
private fun TrackThumbnail(id: String, modifier: Modifier) {
    key(id) { Thumbnail(id, modifier) }
}

/** Title of the track and, under it, the channel, the no connection notice or the getting the video notice. */
@Composable
private fun TrackTitle(title: String, offline: Boolean, loadingPlay: Boolean, author: String, titleLines: Int) {
    Text(
        title, maxLines = titleLines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 16.sp, color = Color.White)
    )
    if (offline) {
        // No connection: the queue is kept and the same track is tried again by itself.
        Text(
            stringResource(R.string.player_offline),
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = WARN)
        )
    } else if (loadingPlay) {
        // The next track is being found: say so here too, since this panel covers the client's notice.
        Text(
            stringResource(R.string.client_loading_track),
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = ACCENT)
        )
    } else if (author.isNotEmpty()) {
        Text(
            author,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED)
        )
    }
}

/** Previous, back 10 s, play/pause, forward 10 s, next and stop. */
@Composable
private fun TransportControls(audioOn: Boolean) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = { TerminalHub.control("prev") }) {
            Icon(Icons.Filled.SkipPrevious, stringResource(R.string.player_previous), tint = FG)
        }
        IconButton(onClick = { TerminalHub.control("seekb") }) {
            Icon(Icons.Filled.Replay10, stringResource(R.string.player_back10), tint = FG)
        }
        IconButton(onClick = { TerminalHub.control("toggle") }, modifier = Modifier.size(56.dp)) {
            Icon(
                if (audioOn) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (audioOn) R.string.player_pause else R.string.player_play),
                tint = ACCENT,
                modifier = Modifier.size(40.dp)
            )
        }
        IconButton(onClick = { TerminalHub.control("seekf") }) {
            Icon(Icons.Filled.Forward10, stringResource(R.string.player_forward10), tint = FG)
        }
        IconButton(onClick = { TerminalHub.control("next") }) {
            Icon(Icons.Filled.SkipNext, stringResource(R.string.player_next), tint = FG)
        }
        IconButton(onClick = { TerminalHub.control("stop") }) {
            Icon(Icons.Filled.Stop, stringResource(R.string.player_stop), tint = FG)
        }
    }
}

/**
 * Compact player shown at the bottom of the native client while something plays. With a video track it shows
 * the video in miniature where the artwork would be.
 */
@Composable
fun MiniPlayer(onOpen: () -> Unit) {
    val title by TerminalHub.nowPlaying.collectAsState()
    val audioOn by TerminalHub.audioOn.collectAsState()
    val videoOn by TerminalHub.videoOn.collectAsState()
    val videoAspect by TerminalHub.videoAspect.collectAsState()
    val position by TerminalHub.positionMs.collectAsState()
    val duration by TerminalHub.durationMs.collectAsState()
    val queue by TerminalHub.queue.collectAsState()
    val loadingPlay by TerminalHub.loadingPlay.collectAsState()
    val offline by TerminalHub.offline.collectAsState()
    val current = queue.items.getOrNull(queue.index)
    val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Column(Modifier.fillMaxWidth().background(Color(0xFF151515)).clickable(onClick = onOpen)) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0xFF2A2A2A))) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(ACCENT))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (videoOn) {
                // The video in the mini player does not keep the screen on; the expanded player does.
                DisposableEffect(Unit) {
                    TerminalHub.setMiniVideo(true)
                    onDispose { TerminalHub.setMiniVideo(false) }
                }
                Box(
                    Modifier.width(64.dp).height(36.dp).background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    VideoSurface(Modifier.height(36.dp).aspectRatio(videoAspect.coerceIn(1f, 2.4f)))
                    // The video view does not pass taps on, so a transparent layer opens the player.
                    Box(Modifier.matchParentSize().clickable(onClick = onOpen))
                }
            } else {
                TrackThumbnail(current?.id.orEmpty(), Modifier.width(64.dp).height(36.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = FG)
                )
                if (offline) {
                    // No connection: the queue is kept and the track is tried again by itself.
                    Text(
                        stringResource(R.string.player_offline),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = WARN)
                    )
                } else if (loadingPlay) {
                    // The next track is being found: the line under the title says so.
                    Text(
                        stringResource(R.string.client_loading_track),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = ACCENT)
                    )
                } else {
                    val author = current?.author.orEmpty()
                    if (author.isNotEmpty()) {
                        Text(
                            author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MUTED)
                        )
                    }
                }
            }
            IconButton(onClick = { TerminalHub.control("toggle") }) {
                Icon(
                    if (audioOn) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (audioOn) R.string.player_pause else R.string.player_play),
                    tint = FG
                )
            }
            IconButton(onClick = { TerminalHub.control("next") }) {
                Icon(Icons.Filled.SkipNext, contentDescription = stringResource(R.string.player_next), tint = FG)
            }
        }
    }
}

/**
 * Full player: the video (or the artwork), progress, controls and the playback queue. It covers the client area,
 * so the video appears and goes away with this panel and the tabs below never move. The header stays in place
 * and only the queue scrolls. In landscape without video the artwork goes to the left of the title, the
 * progress bar and the controls, and is as tall as that block.
 *
 * Swiping the video down pulls the whole panel (header, video, controls and queue) down with the finger; letting
 * go far enough minimizes the player, like the button in the header does.
 */
@Composable
fun PlayerScreen(onClose: () -> Unit, onFullscreen: () -> Unit, modifier: Modifier = Modifier) {
    val title by TerminalHub.nowPlaying.collectAsState()
    val audioOn by TerminalHub.audioOn.collectAsState()
    val videoOn by TerminalHub.videoOn.collectAsState()
    val videoAspect by TerminalHub.videoAspect.collectAsState()
    val queue by TerminalHub.queue.collectAsState()
    val pendingIndex by TerminalHub.pendingIndex.collectAsState()
    val loadingPlay by TerminalHub.loadingPlay.collectAsState()
    val offline by TerminalHub.offline.collectAsState()
    val shuffle by TerminalHub.shuffle.collectAsState()
    val repeat by TerminalHub.repeat.collectAsState()
    val speed by TerminalHub.speed.collectAsState()
    val sleepAt by TerminalHub.sleepAt.collectAsState()
    val eqState by AudioEq.state.collectAsState()
    var sleepMenu by remember { mutableStateOf(false) }
    var eqOpen by remember { mutableStateOf(false) }
    // The queue row being dragged and how far (px) it was dragged from where its place is now.
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val current = queue.items.getOrNull(queue.index)
    val author = current?.author.orEmpty()
    // The entry marked in the queue: the one just chosen while its video loads, else the one playing.
    val marked = pendingIndex ?: queue.index
    val listState = rememberLazyListState()
    // Height (px) of the title, progress bar and controls block, which the artwork copies in landscape.
    var blockHeight by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    // How far (px) the whole panel has been pulled down by the swipe that minimizes the player.
    val swipe = remember { Animatable(0f) }
    val swipeScope = rememberCoroutineScope()
    // Height (px) of the whole panel and of the video area, used to place the swipe layer and to fly out.
    var panelHeight by remember { mutableStateOf(0) }
    var videoHeight by remember { mutableStateOf(0) }
    // Keeps the marked entry in view, so a change made with next or previous can be seen (not while dragging).
    LaunchedEffect(marked, queue.items.size) {
        if (dragIndex == null && marked in queue.items.indices) listState.animateScrollToItem(marked)
    }
    // The panel takes every tap: without a handler of its own, a tap on a part of it that does nothing would pass
    // through to the results list underneath and start whatever result is there. The panel is clipped so that,
    // while it is pulled down, it does not draw over the tabs below.
    Box(
        modifier.clipToBounds()
            .clickable(interactionSource = null, indication = null, onClick = {})
            .onSizeChanged { panelHeight = it.height }
    ) {
        // Everything that moves with the swipe. The layer that reads the finger is outside it (see below): if it
        // moved with the panel, the finger position it reads would shift and the drag would jitter.
        Column(Modifier.fillMaxSize().graphicsLayer { translationY = swipe.value }.background(BG)) {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.player_minimize), tint = FG)
            }
            if (videoOn) {
                Box(
                    Modifier.fillMaxWidth().background(Color.Black).onSizeChanged { videoHeight = it.height },
                    contentAlignment = Alignment.Center
                ) {
                    val ratio = videoAspect.coerceIn(1f, 2.4f)
                    // Never more than a third of the screen height (see videoBoxModifier).
                    VideoSurface(videoBoxModifier(landscape, ratio))
                }
            }
            if (landscape && !videoOn) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Box(
                        Modifier.height(with(density) { blockHeight.toDp() }).aspectRatio(16f / 9f)
                            .background(Color.Black)
                    ) {
                        TrackThumbnail(current?.id.orEmpty(), Modifier.fillMaxSize())
                    }
                    Column(
                        Modifier.weight(1f).padding(start = 12.dp).onSizeChanged { blockHeight = it.height }
                    ) {
                        TrackTitle(title, offline, loadingPlay, author, titleLines = 1)
                        SeekBar(Modifier.fillMaxWidth())
                        TransportControls(audioOn)
                    }
                }
            } else {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    if (!videoOn) {
                        // The artwork has the same height limit as the video (see artworkBoxModifier).
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TrackThumbnail(current?.id.orEmpty(), artworkBoxModifier())
                        }
                        Spacer(Modifier.height(12.dp))
                    } else {
                        Spacer(Modifier.height(8.dp))
                    }
                    TrackTitle(title, offline, loadingPlay, author, titleLines = 2)
                }
                SeekBar(Modifier.fillMaxWidth())
                TransportControls(audioOn)
            }
            // Queue title with the speed, equalizer, sleep timer, shuffle and repeat buttons.
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (queue.items.size > 1) stringResource(R.string.player_queue) else "",
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = ACCENT),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    speedLabel(speed),
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        color = if (speed == 1f) FG else ACCENT
                    ),
                    modifier = Modifier.clickable { TerminalHub.cycleSpeed() }.padding(horizontal = 10.dp, vertical = 12.dp)
                )
                IconButton(onClick = { eqOpen = true }) {
                    Icon(
                        Icons.Filled.Equalizer,
                        contentDescription = stringResource(R.string.player_equalizer),
                        tint = if (eqState?.enabled == true) ACCENT else FG
                    )
                }
                Box {
                    IconButton(onClick = { sleepMenu = true }) {
                        Icon(
                            Icons.Filled.Timer,
                            contentDescription = stringResource(R.string.player_sleep),
                            tint = if (sleepAt > 0L) ACCENT else FG
                        )
                    }
                    DropdownMenu(sleepMenu, { sleepMenu = false }) {
                        listOf(0, 15, 30, 45, 60).forEach { minutes ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (minutes == 0) stringResource(R.string.player_sleep_off)
                                        else stringResource(R.string.player_sleep_minutes, minutes)
                                    )
                                },
                                onClick = {
                                    sleepMenu = false
                                    TerminalHub.setSleepTimer(minutes)
                                }
                            )
                        }
                    }
                }
                IconButton(onClick = { TerminalHub.toggleShuffle() }) {
                    Icon(
                        Icons.Filled.Shuffle,
                        contentDescription = stringResource(R.string.player_shuffle),
                        tint = if (shuffle) ACCENT else FG
                    )
                }
                IconButton(onClick = { TerminalHub.cycleRepeat() }) {
                    Icon(
                        if (repeat == 2) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                        contentDescription = stringResource(
                            when (repeat) {
                                1 -> R.string.player_repeat_all
                                2 -> R.string.player_repeat_one
                                else -> R.string.player_repeat_off
                            }
                        ),
                        tint = if (repeat == 0) FG else ACCENT
                    )
                }
            }
            if (eqOpen) EqualizerDialog(onDismiss = { eqOpen = false })
            if (queue.items.size > 1) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
                    itemsIndexed(queue.items) { index, item ->
                        val markedNow = index == marked
                        val loadingNow = pendingIndex == index
                        var rowMenu by remember { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth()
                                .zIndex(if (dragIndex == index) 1f else 0f)
                                .graphicsLayer { translationY = if (dragIndex == index) dragOffset else 0f }
                                .background(if (markedNow) Color(0xFF1B241B) else Color.Transparent)
                                .clickable { TerminalHub.jumpTo(index) }
                                .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${index + 1}",
                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MUTED),
                                modifier = Modifier.width(32.dp)
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                                        color = if (markedNow) ACCENT else FG
                                    )
                                )
                                val detail = listOf(item.author, if (item.lengthSec > 0) lengthLabel(item.lengthSec) else "")
                                    .filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
                                if (detail.isNotEmpty()) {
                                    Text(
                                        detail,
                                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MUTED)
                                    )
                                }
                            }
                            // A track chosen but not started yet: its video is still being found.
                            if (loadingNow) {
                                Text(
                                    "\u2026",
                                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 16.sp, color = ACCENT),
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }
                            // The handle: dragging it moves the track. Each time the dragged row passes the middle of
                            // its neighbour the two swap places and the drag goes on from the new place.
                            Icon(
                                Icons.Filled.DragHandle,
                                contentDescription = stringResource(R.string.player_drag),
                                tint = MUTED,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp).size(24.dp)
                                    .pointerInput(Unit) {
                                        detectDragGestures(
                                            onDragStart = {
                                                dragIndex = index
                                                dragOffset = 0f
                                            },
                                            onDragEnd = {
                                                dragIndex = null
                                                dragOffset = 0f
                                            },
                                            onDragCancel = {
                                                dragIndex = null
                                                dragOffset = 0f
                                            },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                dragOffset += amount.y
                                                val from = dragIndex ?: return@detectDragGestures
                                                val visible = listState.layoutInfo.visibleItemsInfo
                                                val me = visible.firstOrNull { it.index == from } ?: return@detectDragGestures
                                                val center = me.offset + me.size / 2f + dragOffset
                                                val over = visible.firstOrNull {
                                                    it.index != from && center >= it.offset && center <= it.offset + it.size
                                                }
                                                if (over != null) {
                                                    NativePlayback.move(from, over.index)
                                                    dragOffset += (me.offset - over.offset).toFloat()
                                                    dragIndex = over.index
                                                }
                                            }
                                        )
                                    }
                            )
                            if (index != queue.index) {
                                Box {
                                    IconButton(onClick = { rowMenu = true }) {
                                        Icon(
                                            Icons.Filled.MoreVert,
                                            contentDescription = stringResource(R.string.client_more_options),
                                            tint = MUTED
                                        )
                                    }
                                    DropdownMenu(rowMenu, { rowMenu = false }) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.player_queue_next)) },
                                            onClick = {
                                                rowMenu = false
                                                NativePlayback.playNext(index)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.player_queue_remove)) },
                                            onClick = {
                                                rowMenu = false
                                                NativePlayback.removeAt(index)
                                            }
                                        )
                                    }
                                }
                            } else {
                                Spacer(Modifier.width(16.dp))
                            }
                        }
                    }
                }
            }
        }
        if (videoOn && videoHeight > 0) {
            // The video view does not pass touches on, so this layer, which does not move, sits where the video is
            // (right under the 48 dp header) and takes the swipe. The whole panel follows the finger; letting go
            // past 80 dp minimizes the player, like the button in the header does, and letting go before that
            // (for example after pulling back up) brings the panel back.
            Box(
                Modifier.offset(y = 48.dp).fillMaxWidth().height(with(density) { videoHeight.toDp() })
                    .pointerInput(onClose) {
                        val closeAt = 80.dp.toPx()
                        detectVerticalDragGestures(
                            onDragStart = { swipeScope.launch { swipe.snapTo(0f) } },
                            onDragEnd = {
                                swipeScope.launch {
                                    if (swipe.value > closeAt) {
                                        swipe.animateTo(panelHeight.toFloat().coerceAtLeast(closeAt * 2), tween(160))
                                        onClose()
                                        swipe.snapTo(0f)
                                    } else {
                                        swipe.animateTo(0f, tween(150))
                                    }
                                }
                            },
                            onDragCancel = { swipeScope.launch { swipe.animateTo(0f, tween(150)) } },
                            onVerticalDrag = { change, amount ->
                                change.consume()
                                swipeScope.launch { swipe.snapTo((swipe.value + amount).coerceAtLeast(0f)) }
                            }
                        )
                    }
            ) {
                // The fullscreen button stays here, on top of the swipe layer; it hides while the panel is pulled.
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .graphicsLayer { alpha = if (swipe.value > 0f) 0f else 1f }
                        .background(Color(0x66000000))
                ) {
                    IconButton(onClick = onFullscreen) {
                        Icon(
                            Icons.Filled.Fullscreen,
                            contentDescription = stringResource(R.string.player_fullscreen),
                            tint = FG
                        )
                    }
                }
            }
        }
    }
}

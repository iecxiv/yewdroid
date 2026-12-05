package iecxiv.yewdroid

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

private val BG = Color(0xFF0C0C0C)
private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)
private const val AUTO_HIDE_MS = 3000L

class MainActivity : ComponentActivity() {
    private var future: ListenableFuture<MediaController>? = null
    // The app language this instance was created with; when Settings changes it, the screen is recreated.
    private var language = AppLanguage.SYSTEM

    override fun attachBaseContext(newBase: Context) {
        language = AppLanguage.saved(newBase)
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        future = MediaController.Builder(this, token).buildAsync()
        setContent { MainScreen() }
    }

    override fun onResume() {
        super.onResume()
        setVolumeControlStream(AudioManager.STREAM_MUSIC)
        if (AppLanguage.saved(this) != language) recreate()
    }

    override fun onDestroy() {
        future?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}

/** The app's only screen: the native client, with the expanded player over it while something plays. */
@Composable
fun MainScreen() {
    val ctx = LocalContext.current
    val uiStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = FG)
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    fun askBatteryExemption() {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return
        val prefs = ctx.getSharedPreferences("yewdroid_prompts", Context.MODE_PRIVATE)
        if (pm.isIgnoringBatteryOptimizations(ctx.packageName) || prefs.getBoolean("battery_prompted", false)) return
        prefs.edit().putBoolean("battery_prompted", true).apply()
        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:" + ctx.packageName))
        try {
            batteryLauncher.launch(request)
        } catch (_: ActivityNotFoundException) {
            try {
                batteryLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: ActivityNotFoundException) {
            }
        }
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        askBatteryExemption()
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askBatteryExemption()
        }
    }
    val playing by TerminalHub.playing.collectAsState()
    val videoOn by TerminalHub.videoOn.collectAsState()
    val videoAspect by TerminalHub.videoAspect.collectAsState()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Fullscreen follows the rotation while the expanded player is open. [manualFull] is the fullscreen button
    // used in portrait (it forces landscape until the user exits); [dismissed] is the exit button used while the
    // phone is already held in landscape.
    var manualFull by rememberSaveable { mutableStateOf(false) }
    var dismissed by rememberSaveable { mutableStateOf(false) }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    val showVideo = playing && videoOn
    val isFull = showVideo && (manualFull || (landscape && !dismissed && playerOpen))
    FullscreenEffect(isFull, manualFull)
    LaunchedEffect(landscape) { if (!landscape) dismissed = false }
    LaunchedEffect(showVideo) {
        if (!showVideo) {
            manualFull = false
            dismissed = false
        }
    }
    // The video lives in the expanded player: it opens when a video starts and closes on stop, so the tabs
    // below never move.
    LaunchedEffect(showVideo) { if (showVideo) playerOpen = true }
    fun enterFullscreen() {
        if (landscape) dismissed = false else manualFull = true
    }
    fun exitFullscreen() {
        manualFull = false
        if (landscape) dismissed = true
    }
    BackHandler(enabled = isFull) { exitFullscreen() }
    LaunchedEffect(playing) { if (!playing) playerOpen = false }

    if (isFull) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            VideoSurface(Modifier.aspectRatio(videoAspect.coerceAtLeast(0.2f)))
            FullscreenControls({ exitFullscreen() }, Modifier.fillMaxSize())
        }
        return
    }
    BackHandler(enabled = playerOpen && playing) { playerOpen = false }
    UpdatePrompt()
    ResumePrompt()

    Column(Modifier.fillMaxSize().background(BG).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
	    val appIcon = remember(ctx) { ctx.packageManager.getApplicationIcon(ctx.packageName).toBitmap(96, 96).asImageBitmap() }
	    Image(appIcon, contentDescription = null, modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)))
	    Spacer(Modifier.width(8.dp))
            Text(
                "YewDroid", color = ACCENT, style = uiStyle,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            CtrlBtn(Icons.Filled.Settings, description = stringResource(R.string.settings_title)) {
                ctx.startActivity(Intent(ctx, SettingsActivity::class.java))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ClientScreen(Modifier.fillMaxSize())
            if (playing && playerOpen) {
                PlayerScreen(
                    onClose = { playerOpen = false },
                    onFullscreen = { enterFullscreen() },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (playing && !playerOpen) MiniPlayer(onOpen = { playerOpen = true })
    }
}

private fun Context.findActivity(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/**
 * Hides the system bars while the video is fullscreen. [forceLandscape] (the fullscreen button used in
 * portrait) also locks the screen to landscape until the user exits; a fullscreen entered by rotating
 * the phone leaves the orientation to the sensor so rotating back to portrait leaves it.
 */
@Composable
private fun FullscreenEffect(on: Boolean, forceLandscape: Boolean) {
    val ctx = LocalContext.current
    DisposableEffect(on, forceLandscape) {
        val activity = ctx.findActivity()
        if (activity != null && on) {
            if (forceLandscape) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (activity != null && on) {
                if (forceLandscape) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

private fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Progress slider with elapsed and total time; also used by the native player. */
@Composable
internal fun SeekBar(
    modifier: Modifier = Modifier,
    onInteract: () -> Unit = {},
    onDragChange: (Boolean) -> Unit = {}
) {
    val position by TerminalHub.positionMs.collectAsState()
    val duration by TerminalHub.durationMs.collectAsState()
    var dragging by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(Unit) {
        onDispose { onDragChange(false) }
    }
    val label = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.White)
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(position), style = label)
        Slider(
            value = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
            onValueChange = {
                if (dragging == null) onDragChange(true)
                dragging = it
                onInteract()
            },
            onValueChangeFinished = {
                dragging?.let { TerminalHub.seekTo((it * duration).toLong()) }
                dragging = null
                onDragChange(false)
                onInteract()
            },
            enabled = duration > 0,
            colors = SliderDefaults.colors(
                thumbColor = ACCENT,
                activeTrackColor = ACCENT,
                inactiveTrackColor = Color(0x55FFFFFF),
                disabledThumbColor = Color(0x55FFFFFF),
                disabledActiveTrackColor = Color(0x55FFFFFF),
                disabledInactiveTrackColor = Color(0x33FFFFFF)
            ),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
        )
        Text(formatTime(duration), style = label)
    }
}

@Composable
private fun FullscreenControls(onExit: () -> Unit, modifier: Modifier) {
    val audioOn by TerminalHub.audioOn.collectAsState()
    var visible by remember { mutableStateOf(true) }
    var tick by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(visible, tick, dragging) {
        if (visible && !dragging) {
            delay(AUTO_HIDE_MS)
            visible = false
        }
    }
    fun hit(action: () -> Unit) {
        tick++
        action()
    }
    Box(modifier.clickableNoRipple { visible = !visible }) {
        if (visible) {
            Column(
                Modifier.fillMaxSize().background(Color(0x88000000)),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    CtrlBtn(Icons.Filled.FullscreenExit) { hit(onExit) }
                }
                // The buttons sit right above the time bar, at the bottom of the screen.
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CtrlBtn(Icons.Filled.SkipPrevious) { hit { TerminalHub.control("prev") } }
                        CtrlBtn(Icons.Filled.Replay10) { hit { TerminalHub.control("seekb") } }
                        CtrlBtn(if (audioOn) Icons.Filled.Pause else Icons.Filled.PlayArrow) { hit { TerminalHub.control("toggle") } }
                        CtrlBtn(Icons.Filled.Forward10) { hit { TerminalHub.control("seekf") } }
                        CtrlBtn(Icons.Filled.SkipNext) { hit { TerminalHub.control("next") } }
                        CtrlBtn(Icons.Filled.Stop) { hit { TerminalHub.control("stop") } }
                    }
                    SeekBar(onInteract = { tick++ }, onDragChange = { dragging = it })
                }
            }
        }
    }
}

/** The video surface the player draws on; the host decides where it goes (expanded player, mini player or fullscreen). */
@Composable
internal fun VideoSurface(modifier: Modifier) {
    val context = LocalContext.current
    val view = remember { SurfaceView(context) }
    DisposableEffect(view) {
        TerminalHub.attachSurface(view)
        onDispose { TerminalHub.detachSurface(view) }
    }
    AndroidView(factory = { view }, modifier = modifier)
}

@Composable
private fun CtrlBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color = FG,
    description: String? = null,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = description, tint = tint)
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(interactionSource = null, indication = null, onClick = onClick))

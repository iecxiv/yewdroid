package iecxiv.yewdroid

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private val BG = Color(0xFF0C0C0C)
private val FG = Color(0xFFDCDFE4)
private val ACCENT = Color(0xFF98C379)
private val ERROR = Color(0xFFE06C75)

enum class UpdateStatus { IDLE, UP_TO_DATE, AVAILABLE, ERROR }

/** The newest GitHub release that has an APK: its tag, the APK's download URL, size, SHA-256 when GitHub gives it, and its notes. */
class UpdateRelease(val tag: String, val apkUrl: String, val sha256: String?, val size: Long, val notes: String)

/**
 * Looks for a newer release of the app in the GitHub repository, downloads its APK and hands it to the
 * system installer. Android always asks the user to confirm the install.
 */
object AppUpdater {
    private const val LATEST = "https://api.github.com/repos/iecxiv/yewdroid/releases/latest"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var status by mutableStateOf(UpdateStatus.IDLE)
        private set
    var release by mutableStateOf<UpdateRelease?>(null)
        private set
    var checking by mutableStateOf(false)
        private set

    /** Download progress in percent, or -1 when nothing is downloading. */
    var progress by mutableIntStateOf(-1)
        private set
    var downloaded by mutableStateOf<File?>(null)
        private set
    var permissionNeeded by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** True when an automatic check found a new version and the dialog should be shown. */
    var prompt by mutableStateOf(false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("yewdroid_update", Context.MODE_PRIVATE)

    fun autoEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("auto", true)

    fun setAuto(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("auto", on).apply()
    }

    /** Whether the APK may only be downloaded on an unmetered network such as Wi-Fi (on by default). */
    fun wifiOnly(ctx: Context): Boolean = prefs(ctx).getBoolean("wifi_only", true)

    fun setWifiOnly(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("wifi_only", on).apply()
    }

    private fun onMeteredNetwork(ctx: Context): Boolean = try {
        ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
    } catch (_: Exception) {
        false
    }

    fun installedVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun parts(version: String): List<Int> =
        version.trim().removePrefix("v").split('.', '-', '+').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }

    private fun isNewer(remote: String, local: String): Boolean {
        val a = parts(remote)
        val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun fetchLatest(): UpdateRelease {
        val connection = URL(LATEST).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "YewDroid")
            if (connection.responseCode != 200) throw IOException("GitHub HTTP ${connection.responseCode}")
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")
            val notes = json.optString("body").lineSequence()
                .filterNot { it.trimStart().startsWith("**Full Changelog**") }
                .joinToString("\n").trim().take(600)
            val assets = json.optJSONArray("assets")
            var chosen: JSONObject? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name")
                    if (name.endsWith(".apk") && (chosen == null || name.startsWith("yewdroid-app-"))) chosen = asset
                }
            }
            val apk = chosen ?: throw IOException("The latest release has no APK")
            val digest = apk.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }
            return UpdateRelease(tag, apk.getString("browser_download_url"), digest?.lowercase(), apk.optLong("size"), notes)
        } finally {
            connection.disconnect()
        }
    }

    /** Looks for a newer release. [manual] shows the result and errors in Settings; automatic checks stay quiet. */
    fun check(ctx: Context, manual: Boolean) {
        if (checking || progress >= 0) return
        val app = ctx.applicationContext
        checking = true
        if (manual) {
            error = null
            status = UpdateStatus.IDLE
        }
        scope.launch {
            try {
                val latest = withContext(Dispatchers.IO) { fetchLatest() }
                prefs(app).edit().putLong("last_check", System.currentTimeMillis()).apply()
                if (isNewer(latest.tag, installedVersion(app))) {
                    release = latest
                    status = UpdateStatus.AVAILABLE
                    if (!manual) prompt = true
                } else {
                    release = null
                    status = UpdateStatus.UP_TO_DATE
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (manual) {
                    error = failure.message ?: failure.javaClass.simpleName
                    status = UpdateStatus.ERROR
                }
            } finally {
                checking = false
            }
        }
    }

    /** The check done when the app opens: only if enabled and the last one was more than a day ago. */
    fun autoCheck(ctx: Context) {
        val app = ctx.applicationContext
        if (!autoEnabled(app)) return
        if (System.currentTimeMillis() - prefs(app).getLong("last_check", 0L) < DAY_MS) return
        check(app, false)
    }

    private fun download(ctx: Context, target: UpdateRelease): File {
        val dir = File(ctx.cacheDir, "updates")
        dir.deleteRecursively()
        dir.mkdirs()
        val file = File(dir, "yewdroid-app-${target.tag}.apk")
        val connection = URL(target.apkUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.setRequestProperty("User-Agent", "YewDroid")
            if (connection.responseCode != 200) throw IOException("Download HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: target.size
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        done += count
                        if (total > 0) progress = (done * 100 / total).toInt().coerceIn(0, 100)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (target.sha256 != null && actual != target.sha256) throw IOException("Checksum mismatch")
            return file
        } catch (failure: Exception) {
            file.delete()
            throw failure
        } finally {
            connection.disconnect()
        }
    }

    /** Downloads the APK of the available release and starts the installation. */
    fun downloadAndInstall(ctx: Context) {
        val target = release ?: return
        if (progress >= 0 || checking) return
        val app = ctx.applicationContext
        if (wifiOnly(app) && onMeteredNetwork(app)) {
            error = app.getString(R.string.update_wifi_only)
            status = UpdateStatus.ERROR
            return
        }
        error = null
        permissionNeeded = false
        downloaded = null
        progress = 0
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { download(app, target) }
                downloaded = file
                progress = -1
                install(app)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                downloaded = null
                error = failure.message ?: failure.javaClass.simpleName
                status = UpdateStatus.ERROR
            } finally {
                progress = -1
            }
        }
    }

    /**
     * Starts the system installer for the downloaded APK. Without the permission to install apps, opens its
     * Settings screen; the user comes back and taps Install again.
     */
    fun install(ctx: Context) {
        val file = downloaded?.takeIf { it.isFile }
        if (file == null) {
            downloaded = null
            return
        }
        val app = ctx.applicationContext
        try {
            if (!app.packageManager.canRequestPackageInstalls()) {
                permissionNeeded = true
                app.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
            permissionNeeded = false
            val uri = FileProvider.getUriForFile(app, app.packageName + ".updates", file)
            app.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (failure: Exception) {
            error = failure.message ?: failure.javaClass.simpleName
            status = UpdateStatus.ERROR
        }
    }
}

@Composable
private fun UpdateStatusText() {
    val release = AppUpdater.release
    val failure = AppUpdater.error
    val progress = AppUpdater.progress
    val text = when {
        progress >= 0 -> stringResource(R.string.update_downloading, progress)
        AppUpdater.checking -> stringResource(R.string.update_checking)
        failure != null -> stringResource(R.string.update_error, failure)
        AppUpdater.permissionNeeded -> stringResource(R.string.update_permission)
        AppUpdater.downloaded != null -> stringResource(R.string.update_ready)
        release != null && AppUpdater.status == UpdateStatus.AVAILABLE ->
            stringResource(R.string.update_available, release.tag, "%.1f".format(release.size / 1048576.0))
        AppUpdater.status == UpdateStatus.UP_TO_DATE -> stringResource(R.string.update_up_to_date)
        else -> null
    }
    if (text != null) {
        Text(
            text,
            style = TextStyle(
                fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                color = if (failure != null && progress < 0) ERROR else FG
            ),
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

/** The updates block of Settings: automatic check switch, manual check and the download/install actions. */
@Composable
internal fun UpdateSettings() {
    val ctx = LocalContext.current
    var auto by remember { mutableStateOf(AppUpdater.autoEnabled(ctx)) }
    val body = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 15.sp, color = FG)
    val note = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.Gray)
    val release = AppUpdater.release
    SettingsSection(stringResource(R.string.update_section)) {
        Text(stringResource(R.string.update_desc), style = note)
        Row(
            Modifier.fillMaxWidth()
                .clickable {
                    auto = !auto
                    AppUpdater.setAuto(ctx, auto)
                }
                .padding(top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.update_auto), style = body)
                Text(stringResource(R.string.update_auto_desc), style = note)
            }
            Switch(
                checked = auto,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = BG,
                    checkedTrackColor = ACCENT,
                    checkedBorderColor = ACCENT,
                    uncheckedThumbColor = FG,
                    uncheckedTrackColor = Color(0xFF2A2A2A),
                    uncheckedBorderColor = Color(0xFF555555)
                )
            )
        }
        val version = AppUpdater.installedVersion(ctx)
        if (version.isNotEmpty()) Text(stringResource(R.string.update_current, version), style = body)
        UpdateStatusText()
        Row {
            TextButton(
                onClick = { AppUpdater.check(ctx, true) },
                enabled = !AppUpdater.checking && AppUpdater.progress < 0,
                colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)
            ) { Text(stringResource(R.string.update_check_now)) }
            if (release != null && AppUpdater.status != UpdateStatus.UP_TO_DATE) {
                val ready = AppUpdater.downloaded != null
                TextButton(
                    onClick = { if (ready) AppUpdater.install(ctx) else AppUpdater.downloadAndInstall(ctx) },
                    enabled = AppUpdater.progress < 0,
                    colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)
                ) { Text(stringResource(if (ready) R.string.update_install else R.string.update_download)) }
            }
        }
    }
}

/** Checks for a new version when the app opens and, if there is one, offers to download and install it. */
@Composable
fun UpdatePrompt() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { AppUpdater.autoCheck(ctx) }
    val release = AppUpdater.release
    if (!AppUpdater.prompt || release == null) return
    val progress = AppUpdater.progress
    val downloading = progress >= 0
    val ready = AppUpdater.downloaded != null
    val failure = AppUpdater.error
    val body = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = FG)
    AlertDialog(
        onDismissRequest = { if (!downloading) AppUpdater.prompt = false },
        containerColor = Color(0xFF1B1B1B),
        title = {
            Text(
                stringResource(R.string.update_prompt_title, release.tag),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 16.sp, color = FG)
            )
        },
        text = {
            Column {
                Text(stringResource(R.string.update_prompt_text), style = body)
                if (release.notes.isNotBlank()) {
                    Text(
                        release.notes,
                        style = body.copy(fontSize = 12.sp, color = Color.Gray),
                        maxLines = 10,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                if (downloading) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { progress / 100f }, color = ACCENT, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.update_downloading, progress), style = body, modifier = Modifier.padding(top = 6.dp))
                } else if (failure != null) {
                    Text(stringResource(R.string.update_error, failure), style = body.copy(color = ERROR), modifier = Modifier.padding(top = 8.dp))
                } else if (AppUpdater.permissionNeeded) {
                    Text(stringResource(R.string.update_permission), style = body, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !downloading,
                onClick = { if (ready) AppUpdater.install(ctx) else AppUpdater.downloadAndInstall(ctx) },
                colors = ButtonDefaults.textButtonColors(contentColor = ACCENT)
            ) { Text(stringResource(if (ready) R.string.update_install else R.string.update_download)) }
        },
        dismissButton = {
            TextButton(
                enabled = !downloading,
                onClick = { AppUpdater.prompt = false },
                colors = ButtonDefaults.textButtonColors(contentColor = Color.Gray)
            ) { Text(stringResource(R.string.update_later)) }
        }
    )
}

package iecxiv.yewdroid

import android.content.Context
import android.media.audiofx.Equalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One band of the equalizer: its centre frequency in Hz and its level in millibels (100 = 1 dB). */
data class EqBand(val hz: Int, val level: Int)

/** What the equalizer dialog shows: the switch, the bands with their allowed range, and the device presets. */
data class EqState(val enabled: Boolean, val bands: List<EqBand>, val min: Int, val max: Int, val presets: List<String>)

/**
 * The equalizer of the player, kept on the audio session of the ExoPlayer. The switch and the levels are saved and
 * applied again every time the player is created. [state] is null when the device has no equalizer.
 */
object AudioEq {
    private val _state = MutableStateFlow<EqState?>(null)
    val state: StateFlow<EqState?> = _state
    private var eq: Equalizer? = null
    private var prefs: android.content.SharedPreferences? = null

    /** Hooks the equalizer to the audio session of the player and applies the saved switch and levels. */
    fun attach(ctx: Context, sessionId: Int) {
        release()
        if (sessionId <= 0) return
        val saved = ctx.applicationContext.getSharedPreferences("yewdroid_eq", Context.MODE_PRIVATE)
        prefs = saved
        try {
            val effect = Equalizer(0, sessionId)
            val range = effect.bandLevelRange
            val count = effect.numberOfBands.toInt()
            val levels = saved.getString("levels", null)?.split(',')?.mapNotNull { it.toIntOrNull() }
            if (levels != null && levels.size == count) {
                levels.forEachIndexed { band, level ->
                    effect.setBandLevel(band.toShort(), level.coerceIn(range[0].toInt(), range[1].toInt()).toShort())
                }
            }
            effect.setEnabled(saved.getBoolean("enabled", false))
            eq = effect
            publish()
        } catch (_: Exception) {
            eq = null
            _state.value = null
        }
    }

    fun release() {
        try {
            eq?.release()
        } catch (_: Exception) {
        }
        eq = null
        _state.value = null
    }

    private fun publish() {
        val effect = eq ?: return
        try {
            val range = effect.bandLevelRange
            val bands = (0 until effect.numberOfBands.toInt()).map { band ->
                EqBand(effect.getCenterFreq(band.toShort()) / 1000, effect.getBandLevel(band.toShort()).toInt())
            }
            val presets = (0 until effect.numberOfPresets.toInt()).map { effect.getPresetName(it.toShort()) }
            _state.value = EqState(effect.getEnabled(), bands, range[0].toInt(), range[1].toInt(), presets)
        } catch (_: Exception) {
            _state.value = null
        }
    }

    private fun saveLevels() {
        val current = _state.value ?: return
        prefs?.edit()?.putString("levels", current.bands.joinToString(",") { it.level.toString() })?.apply()
    }

    fun setEnabled(on: Boolean) {
        val effect = eq ?: return
        try {
            effect.setEnabled(on)
            prefs?.edit()?.putBoolean("enabled", on)?.apply()
        } catch (_: Exception) {
        }
        publish()
    }

    fun setBand(band: Int, level: Int) {
        val effect = eq ?: return
        try {
            effect.setBandLevel(band.toShort(), level.toShort())
        } catch (_: Exception) {
        }
        publish()
        saveLevels()
    }

    fun usePreset(preset: Int) {
        val effect = eq ?: return
        try {
            effect.usePreset(preset.toShort())
        } catch (_: Exception) {
        }
        publish()
        saveLevels()
    }
}

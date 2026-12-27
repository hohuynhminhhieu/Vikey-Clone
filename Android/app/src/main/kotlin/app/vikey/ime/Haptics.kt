package app.vikey.ime

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

/** One short, crisp tick per key with adjustable strength (10..100), or the system key click when haptics are off. */
class KeyHaptics(private val ctx: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31)
        (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private val supportsPrimitiveTick: Boolean = Build.VERSION.SDK_INT >= 30 &&
        (vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK) == true)
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    var strength: Int = Settings.DEFAULT_HAPTIC_STRENGTH
        set(v) {
            val clamped = v.coerceIn(10, 100)
            if (field != clamped || effect == null) {
                field = clamped
                effect = buildEffect(clamped)
            }
        }

    private var effect: VibrationEffect? = buildEffect(strength)

    private fun buildEffect(level: Int): VibrationEffect? {
        val v = vibrator ?: return null
        if (!v.hasVibrator()) return null
        if (Build.VERSION.SDK_INT >= 30 && supportsPrimitiveTick) {
            val scale = (level / 100f).coerceIn(0.1f, 1.0f)
            return VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, scale)
                .compose()
        }
        return if (v.hasAmplitudeControl()) {
            val durationMs = (6 + level * 0.18f).toLong().coerceAtLeast(5L)
            val amplitude = (25 + level * 2.3f).toInt().coerceIn(1, 255)
            VibrationEffect.createOneShot(durationMs, amplitude)
        } else {
            val durationMs = (5 + level * 0.30f).toLong().coerceAtLeast(5L)
            VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
        }
    }

    fun tick(view: View) {
        val v = vibrator
        val ef = effect
        if (v != null && v.hasVibrator() && ef != null) v.vibrate(ef)
        else view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
    }
    fun click() { audio?.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD) }
}

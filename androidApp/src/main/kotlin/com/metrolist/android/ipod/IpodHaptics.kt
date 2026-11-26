package com.metrolist.android.ipod

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Wheel feedback. On Pixels with composition support the LRA plays crisp primitives;
 * elsewhere the predefined tick/click effects are used.
 */
class IpodHaptics(
    context: Context,
) {
    enum class Level(
        val label: String,
        val scale: Float,
    ) {
        OFF("Off", 0f),
        LIGHT("Light", 0.35f),
        MEDIUM("Medium", 0.7f),
        STRONG("Strong", 1f),
    }

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    private val primitives: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            vibrator?.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_TICK,
                VibrationEffect.Composition.PRIMITIVE_CLICK,
            ) == true

    var level: Level = Level.MEDIUM

    /** One detent of the scroll wheel. */
    fun tick() = play(VibrationEffect.Composition.PRIMITIVE_TICK, predefinedTick())

    /** A button press. */
    fun press() = play(VibrationEffect.Composition.PRIMITIVE_CLICK, predefinedClick())

    private fun play(
        primitive: Int,
        fallback: VibrationEffect?,
    ) {
        val v = vibrator ?: return
        if (level == Level.OFF || !v.hasVibrator()) return
        if (primitives && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            v.vibrate(VibrationEffect.startComposition().addPrimitive(primitive, level.scale).compose())
        } else {
            fallback?.let(v::vibrate)
        }
    }

    private fun predefinedTick(): VibrationEffect? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(if (level == Level.STRONG) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK)
        } else {
            VibrationEffect.createOneShot(if (level == Level.STRONG) 12 else 6, (level.scale * 255).toInt().coerceIn(1, 255))
        }

    private fun predefinedClick(): VibrationEffect? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(if (level == Level.LIGHT) VibrationEffect.EFFECT_TICK else VibrationEffect.EFFECT_CLICK)
        } else {
            VibrationEffect.createOneShot(18, (level.scale * 255).toInt().coerceIn(1, 255))
        }
}

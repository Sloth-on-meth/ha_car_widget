package com.sloth.carwidget

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Chirps and buzzes. */
object Feedback {
    enum class Kind { TAP, LOCKED, UNLOCKED, FAILED }

    fun vibrate(context: Context, kind: Kind) {
        if (!Prefs(context).vibrate) return
        val vib = if (Build.VERSION.SDK_INT >= 31)
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
        val effect = when (kind) {
            Kind.TAP -> VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE)
            Kind.LOCKED -> VibrationEffect.createWaveform(longArrayOf(0, 60), -1)
            Kind.UNLOCKED -> VibrationEffect.createWaveform(longArrayOf(0, 40, 90, 40), -1)
            Kind.FAILED -> VibrationEffect.createWaveform(longArrayOf(0, 200, 120, 350), -1)
        }
        vib?.vibrate(effect)
    }

    /** Plays the sound and blocks until it is done (call off the main thread). */
    fun play(context: Context, kind: Kind) {
        vibrate(context, kind)
        if (!Prefs(context).sound) return
        val res = when (kind) {
            Kind.LOCKED -> R.raw.chirp_lock
            Kind.UNLOCKED -> R.raw.chirp_unlock
            Kind.FAILED -> R.raw.chirp_fail
            Kind.TAP -> return
        }
        // Notification volume: "sonification" is the System stream, which Samsung keeps
        // very low or muted, so the chirps were inaudible.
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val am = context.getSystemService(android.media.AudioManager::class.java)
        val focus = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .build()
        val mp = MediaPlayer.create(context, res, attrs, am.generateAudioSessionId()) ?: return
        try {
            am.requestAudioFocus(focus)
            mp.start()
            Thread.sleep(mp.duration.toLong() + 150)
        } finally {
            mp.release()
            am.abandonAudioFocusRequest(focus)
        }
    }
}

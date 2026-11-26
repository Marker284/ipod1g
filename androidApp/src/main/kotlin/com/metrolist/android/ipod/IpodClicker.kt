package com.metrolist.android.ipod

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.exp
import kotlin.math.sin

/**
 * The 1G iPod clicked through a tiny piezo speaker on every wheel step. A short synthesized tick reproduces that.
 */
class IpodClicker(
    context: Context,
) {
    private val pool =
        SoundPool
            .Builder()
            .setMaxStreams(4)
            .setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            ).build()
    private val soundId: Int

    init {
        val file = File(context.cacheDir, "ipod_click.wav")
        if (!file.exists()) writeClick(file)
        soundId = pool.load(file.path, 1)
    }

    fun click() {
        pool.play(soundId, 0.55f, 0.55f, 1, 0, 1f)
    }

    fun release() = pool.release()

    private fun writeClick(file: File) {
        val rate = 44_100
        val samples = rate * 6 / 1000
        val pcm = ShortArray(samples) { i ->
            val t = i.toDouble() / rate
            // A damped 3.2 kHz ring with a sharp attack sounds close to the piezo tick.
            val env = exp(-t * 1400.0)
            (sin(2 * Math.PI * 3200 * t) * env * 26000).toInt().toShort()
        }
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            val dataSize = samples * 2
            out.writeBytes("RIFF")
            out.writeIntLe(36 + dataSize)
            out.writeBytes("WAVEfmt ")
            out.writeIntLe(16)
            out.writeShortLe(1)
            out.writeShortLe(1)
            out.writeIntLe(rate)
            out.writeIntLe(rate * 2)
            out.writeShortLe(2)
            out.writeShortLe(16)
            out.writeBytes("data")
            out.writeIntLe(dataSize)
            pcm.forEach { out.writeShortLe(it.toInt()) }
        }
    }

    private fun RandomAccessFile.writeIntLe(v: Int) {
        write(v and 0xff)
        write(v shr 8 and 0xff)
        write(v shr 16 and 0xff)
        write(v shr 24 and 0xff)
    }

    private fun RandomAccessFile.writeShortLe(v: Int) {
        write(v and 0xff)
        write(v shr 8 and 0xff)
    }
}

package com.sinyalpusula.app.data

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * Sinyal gücünü sese çevirir: güçlendikçe bip hem incelir hem sıklaşır.
 * Telefona bakmadan yürüyerek iyi sinyali bulmak için. Medya sesinden çalar (sessiz modda da duyulur).
 */
class Beeper {

    private val rate = 22_050

    /** -125 dBm (çok zayıf) → 0, -70 dBm (çok güçlü) → 1. */
    private fun level(dbm: Int) = ((dbm + 125).coerceIn(0, 55)) / 55f

    /** İki bip arasındaki süre (ms): zayıfta 1,5 s, güçlüde 0,15 s. */
    fun intervalMs(dbm: Int): Long = (1500 - level(dbm) * 1350).toLong()

    /** Bip sesinin perdesi (Hz): zayıfta kalın, güçlüde ince. */
    fun frequency(dbm: Int): Float = 350f + level(dbm) * 1250f

    fun beep(dbm: Int) {
        val n = rate * 70 / 1000
        val f = frequency(dbm)
        val pcm = ShortArray(n) { i ->
            // Başta ve sonda yumuşak geçiş: çıt sesi olmasın
            val edge = minOf(i, n - i).coerceAtMost(220) / 220f
            (sin(2 * PI * f * i / rate) * 0.6 * edge * Short.MAX_VALUE).toInt().toShort()
        }
        runCatching {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(n * 2)
                .build()
            track.write(pcm, 0, n)
            track.setNotificationMarkerPosition(n - 1)
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack) { t.release() }
                override fun onPeriodicNotification(t: AudioTrack) {}
            })
            track.play()
        }
    }
}

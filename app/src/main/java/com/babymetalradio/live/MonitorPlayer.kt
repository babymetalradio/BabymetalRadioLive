package com.babymetalradio.live

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.max

/**
 * Monitoreo local: reproduce la mezcla que va al aire (mic + música +
 * jingles) por el altavoz o los audífonos del teléfono, para que el
 * locutor se escuche a sí mismo y oiga la música mientras transmite.
 *
 * Usa AudioTrack en modo streaming (44.1 kHz mono, STREAM_MUSIC) con
 * un buffer pequeño para que el retraso sea mínimo. Solo suena mientras
 * está en vivo; el servicio lo apaga al detener la transmisión.
 *
 * Un fallo aquí nunca tumba el stream: si AudioTrack no se puede crear
 * o escribir, se desactiva solo y la transmisión sigue normal.
 */
class MonitorPlayer {

    private var track: AudioTrack? = null

    /** ¿Falló AudioTrack? Si es así ya no se reintenta en esta sesión. */
    private var broken = false

    fun write(pcm: ShortArray, count: Int) {
        if (broken) return
        try {
            var t = track
            if (t == null) {
                t = create()
                if (t == null) {
                    broken = true
                    return
                }
                track = t
                t.play()
            }
            t.write(pcm, 0, count)
        } catch (_: Exception) {
            broken = true
            release()
        }
    }

    fun release() {
        try {
            track?.stop()
        } catch (_: Exception) {
        }
        try {
            track?.release()
        } catch (_: Exception) {
        }
        track = null
    }

    private fun create(): AudioTrack? {
        return try {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            // Dos bloques de audio de margen: poco retraso y sin cortes.
            val bufferSize = max(if (minBuf > 0) minBuf else 0, PCM_CHUNK_BYTES * 2)
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .takeIf { it.state == AudioTrack.STATE_INITIALIZED }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val PCM_CHUNK_BYTES = 4096 * 2
    }
}

package com.babymetalradio.live

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Decodifica un archivo de audio a PCM mono de 44.1 kHz, por bloques.
 *
 * Usa MediaExtractor + MediaCodec (sin dependencias nuevas). La salida
 * se remuestrea a 44.1 kHz con interpolación lineal y el estéreo se
 * pasa a mono promediando canales, para que el PCM encaje directo en
 * el stream que se codifica con LAME.
 *
 * read() devuelve el número de muestras escritas, 0 al terminar la
 * canción y -1 si no se pudo decodificar (el que llama debe saltar
 * la canción, nunca tumbar el stream).
 */
class AudioDecoder(context: Context, uri: Uri) {

    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var failed = false
    private var inputEos = false
    private var outputEos = false

    private var srcRate = 44100
    private var srcChannels = 1
    private var pcmFloat = false

    // Muestras mono ya decodificadas (a la frecuencia original).
    private var raw = ShortArray(65536)
    private var rawStart = 0
    private var rawEnd = 0
    // Posición fraccionaria de lectura dentro de raw[], relativa a rawStart.
    private var pos = 0.0

    init {
        try {
            val ext = MediaExtractor()
            ext.setDataSource(context, uri, null)
            var track = -1
            var mime: String? = null
            for (i in 0 until ext.trackCount) {
                val format = ext.getTrackFormat(i)
                val m = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) {
                    track = i
                    mime = m
                    srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    break
                }
            }
            if (track < 0 || mime == null) {
                failed = true
            } else {
                ext.selectTrack(track)
                val c = MediaCodec.createDecoderByType(mime)
                c.configure(ext.getTrackFormat(track), null, null, 0)
                c.start()
                extractor = ext
                codec = c
            }
        } catch (_: Exception) {
            failed = true
        }
    }

    /**
     * Llena [out] con hasta [count] muestras PCM mono a 44.1 kHz.
     * Devuelve las muestras escritas, 0 si se acabó el archivo y -1
     * si falló la decodificación.
     */
    fun read(out: ShortArray, count: Int): Int {
        if (failed) return -1
        var written = 0
        val step = srcRate / 44100.0
        while (written < count) {
            if (!ensureSample()) break
            val i = pos.toInt()
            val frac = (pos - i).toFloat()
            val s0 = raw[rawStart + i].toInt()
            val s1 = if (i + 1 < rawEnd - rawStart) raw[rawStart + i + 1].toInt() else s0
            val v = (s0 * (1f - frac) + s1 * frac).toInt().coerceIn(-32768, 32767)
            out[written++] = v.toShort()
            pos += step
            if (pos >= 1.0) {
                val adv = pos.toInt()
                rawStart += adv
                pos -= adv
            }
        }
        return written
    }

    fun close() {
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        try {
            extractor?.release()
        } catch (_: Exception) {
        }
        codec = null
        extractor = null
    }

    /**
     * Garantiza que haya al menos 2 muestras sin consumir (o 1 si ya
     * se llegó al final del archivo). Devuelve false si no queda nada.
     */
    private fun ensureSample(): Boolean {
        var guard = 0
        while (rawEnd - rawStart < 2) {
            if (outputEos) return rawEnd - rawStart >= 1
            if (guard++ > 200) return rawEnd - rawStart >= 1
            pumpOnce()
        }
        return true
    }

    /** Un paso del decodificador: mete entrada y saca salida si hay. */
    private fun pumpOnce(): Boolean {
        val c = codec ?: return false
        val ext = extractor ?: return false
        try {
            if (!inputEos) {
                val inIndex = c.dequeueInputBuffer(2000)
                if (inIndex >= 0) {
                    val inBuf = c.getInputBuffer(inIndex) ?: return false
                    val size = ext.readSampleData(inBuf, 0)
                    if (size < 0) {
                        c.queueInputBuffer(
                            inIndex, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        inputEos = true
                    } else {
                        c.queueInputBuffer(inIndex, 0, size, ext.sampleTime, 0)
                        ext.advance()
                    }
                }
            }
            val info = MediaCodec.BufferInfo()
            val outIndex = c.dequeueOutputBuffer(info, 2000)
            when {
                outIndex >= 0 -> {
                    if (info.size > 0) {
                        val outBuf = c.getOutputBuffer(outIndex)
                        if (outBuf != null) {
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            appendPcm(outBuf)
                        }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputEos = true
                    }
                    c.releaseOutputBuffer(outIndex, false)
                    return true
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    updateFormat(c.outputFormat)
                    return true
                }
                else -> return false
            }
        } catch (_: Exception) {
            failed = true
            return false
        }
    }

    private fun updateFormat(format: MediaFormat) {
        try {
            if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }
            if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
            if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                pcmFloat = format.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
                    AudioFormat.ENCODING_PCM_FLOAT
            }
        } catch (_: Exception) {
        }
    }

    /** Pasa el PCM decodificado a mono y lo guarda en el buffer interno. */
    private fun appendPcm(buf: ByteBuffer) {
        if (pcmFloat) {
            val fb = buf.asFloatBuffer()
            val frames = fb.remaining() / srcChannels
            if (frames <= 0) return
            ensureCapacity(frames)
            for (f in 0 until frames) {
                var sum = 0f
                for (ch in 0 until srcChannels) sum += fb.get()
                val v = (sum / srcChannels * 32767f).toInt().coerceIn(-32768, 32767)
                raw[rawEnd++] = v.toShort()
            }
        } else {
            val sb = buf.asShortBuffer()
            val frames = sb.remaining() / srcChannels
            if (frames <= 0) return
            ensureCapacity(frames)
            for (f in 0 until frames) {
                var sum = 0
                for (ch in 0 until srcChannels) sum += sb.get().toInt()
                raw[rawEnd++] = (sum / srcChannels).toShort()
            }
        }
    }

    private fun ensureCapacity(needed: Int) {
        if (rawEnd + needed <= raw.size) return
        if (rawStart > 0) {
            val remaining = rawEnd - rawStart
            raw.copyInto(raw, 0, rawStart, rawEnd)
            rawStart = 0
            rawEnd = remaining
        }
        if (rawEnd + needed > raw.size) {
            val grown = ShortArray(maxOf(raw.size * 2, rawEnd + needed))
            raw.copyInto(grown, 0, 0, rawEnd)
            raw = grown
        }
    }
}

/**
 * Decodifica un archivo completo a PCM mono de 44.1 kHz en memoria.
 * Devuelve null si no se pudo decodificar o si no salió audio. Se
 * trunca a [maxSeconds] para no comer memoria con archivos largos.
 */
fun decodeAudioToPcm(context: Context, uri: Uri, maxSeconds: Int = 60): ShortArray? {
    val decoder = AudioDecoder(context, uri)
    val chunks = mutableListOf<ShortArray>()
    var total = 0
    val maxSamples = 44100 * maxSeconds
    val buf = ShortArray(8192)
    try {
        while (total < maxSamples) {
            val n = decoder.read(buf, min(buf.size, maxSamples - total))
            if (n < 0) return null
            if (n == 0) break
            chunks.add(buf.copyOf(n))
            total += n
        }
    } catch (_: Exception) {
        return null
    } finally {
        decoder.close()
    }
    if (total == 0) return null
    val out = ShortArray(total)
    var off = 0
    for (c in chunks) {
        c.copyInto(out, off)
        off += c.size
    }
    return out
}

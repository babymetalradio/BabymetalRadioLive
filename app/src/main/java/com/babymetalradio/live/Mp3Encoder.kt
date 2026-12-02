package com.babymetalradio.live

/**
 * Codificador MP3 con LAME (vía JNI, ver app/src/main/cpp/native-lib.cpp).
 *
 * Android no trae codificador MP3 en MediaCodec, por eso se usa LAME
 * compilado con el NDK. Salida fija para Zeno: MP3, 128 kbps,
 * 44.1 kHz, estéreo.
 *
 * La entrada es PCM mono (el micrófono del teléfono es mono); el puente
 * JNI pasa el mismo buffer como canal izquierdo y derecho, así que el
 * MP3 sale estéreo con los dos canales iguales.
 */
class Mp3Encoder(
    sampleRate: Int = 44100,
    channels: Int = 2,
    bitrateKbps: Int = 128
) {
    private var handle: Long = 0

    init {
        handle = nativeInit(sampleRate, channels, bitrateKbps)
        require(handle != 0L) { "No se pudo inicializar el codificador MP3 (LAME)" }
    }

    /**
     * Codifica [numSamples] muestras PCM mono. Devuelve los bytes MP3
     * generados, o null si LAME no produjo salida en este bloque.
     */
    fun encode(pcm: ShortArray, numSamples: Int): ByteArray? =
        nativeEncode(handle, pcm, numSamples)

    /** Saca los últimos bytes MP3 que le queden al codificador. */
    fun flush(): ByteArray? = nativeFlush(handle)

    fun close() {
        if (handle != 0L) {
            nativeClose(handle)
            handle = 0
        }
    }

    private external fun nativeInit(sampleRate: Int, channels: Int, bitrateKbps: Int): Long
    private external fun nativeEncode(handle: Long, pcm: ShortArray, numSamples: Int): ByteArray?
    private external fun nativeFlush(handle: Long): ByteArray?
    private external fun nativeClose(handle: Long)

    companion object {
        init {
            System.loadLibrary("radio-live")
        }
    }
}

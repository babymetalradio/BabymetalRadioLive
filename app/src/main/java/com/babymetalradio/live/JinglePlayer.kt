package com.babymetalradio.live

import android.content.Context
import android.net.Uri

/**
 * Jingles y cortinillas: 4 slots. Cada audio corto se decodifica
 * completo a memoria al cargarlo (se truncan a 60 s) y al pulsar su
 * botón se mezcla una sola vez sobre micrófono + música.
 *
 * La mezcla va en flotantes (-1..1) y el que llama hace el clamp al
 * final, para no saturar.
 */
class JinglePlayer {

    private val lock = Any()
    private val samples = arrayOfNulls<ShortArray>(SLOT_COUNT)
    private val positions = IntArray(SLOT_COUNT) { -1 }

    /** Carga (decodifica) el audio de un slot. Devuelve false si falló. */
    fun load(context: Context, slot: Int, uri: Uri): Boolean {
        if (slot !in 0 until SLOT_COUNT) return false
        val pcm = decodeAudioToPcm(context, uri) ?: return false
        synchronized(lock) {
            samples[slot] = pcm
            positions[slot] = -1
        }
        return true
    }

    /** Dispara el jingle (empieza desde el inicio, aunque ya esté sonando). */
    fun play(slot: Int) {
        synchronized(lock) {
            if (slot in 0 until SLOT_COUNT && samples[slot] != null) {
                positions[slot] = 0
            }
        }
    }

    fun isLoaded(slot: Int): Boolean =
        synchronized(lock) { slot in 0 until SLOT_COUNT && samples[slot] != null }

    fun clear(slot: Int) {
        synchronized(lock) {
            if (slot in 0 until SLOT_COUNT) {
                samples[slot] = null
                positions[slot] = -1
            }
        }
    }

    /**
     * Suma los jingles que estén sonando a [mix] (flotantes). Cada uno
     * avanza su posición; al terminar queda en -1 hasta el próximo play.
     */
    fun mixInto(mix: FloatArray, count: Int, gain: Float) {
        synchronized(lock) {
            for (slot in 0 until SLOT_COUNT) {
                val data = samples[slot] ?: continue
                var p = positions[slot]
                if (p < 0) continue
                for (i in 0 until count) {
                    if (p >= data.size) {
                        positions[slot] = -1
                        break
                    }
                    mix[i] += (data[p] / 32768f) * gain
                    p++
                }
                if (positions[slot] >= 0) positions[slot] = p
            }
        }
    }

    companion object {
        const val SLOT_COUNT = 4
    }
}

package com.babymetalradio.live

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * Playlist / AutoDJ local: reproduce las canciones elegidas una tras
 * otra (repite la lista, con aleatorio opcional) mientras está en vivo.
 *
 * La decodificación va por bloques con AudioDecoder y la pide el hilo
 * del stream (LiveService); si una canción falla se salta sola y avisa
 * por onError, sin tumbar la transmisión.
 *
 * Todo el acceso está sincronizado: la pantalla (hilo principal) cambia
 * la lista y el servicio (hilo del stream) lee el audio.
 */
class MusicPlayer(private val context: Context) {

    data class Track(val uri: String, val name: String)

    private val lock = Any()
    private val tracks = mutableListOf<Track>()
    private var index = -1
    private var decoder: AudioDecoder? = null

    @Volatile
    var paused = false
        private set

    @Volatile
    var shuffle = false

    /** Se llama al cambiar de canción (null si la lista quedó vacía). */
    var onTrackChanged: ((String?) -> Unit)? = null

    /** Se llama al saltar una canción que no se pudo reproducir. */
    var onError: ((String) -> Unit)? = null

    val trackCount: Int
        get() = synchronized(lock) { tracks.size }

    val currentTrack: Track?
        get() = synchronized(lock) { tracks.getOrNull(index) }

    val isPaused: Boolean
        get() = paused

    fun setPlaylist(newTracks: List<Track>) {
        synchronized(lock) {
            closeDecoderLocked()
            tracks.clear()
            tracks.addAll(newTracks)
            index = if (tracks.isEmpty()) -1 else 0
            paused = false
        }
        notifyTrackChanged()
    }

    fun addTracks(newTracks: List<Track>) {
        if (newTracks.isEmpty()) return
        var started = false
        synchronized(lock) {
            val wasEmpty = tracks.isEmpty()
            tracks.addAll(newTracks)
            if (wasEmpty) {
                index = 0
                paused = false
                started = true
            }
        }
        if (started) notifyTrackChanged()
    }

    fun clear() {
        synchronized(lock) {
            closeDecoderLocked()
            tracks.clear()
            index = -1
            paused = false
        }
        notifyTrackChanged()
    }

    fun next() {
        synchronized(lock) {
            if (tracks.isEmpty()) return
            closeDecoderLocked()
            index = pickNextIndexLocked()
        }
        notifyTrackChanged()
    }

    fun previous() {
        synchronized(lock) {
            if (tracks.isEmpty()) return
            closeDecoderLocked()
            index = if (shuffle && tracks.size > 1) {
                pickRandomIndexLocked(except = index)
            } else {
                (index - 1 + tracks.size) % tracks.size
            }
        }
        notifyTrackChanged()
    }

    fun togglePause() {
        paused = !paused
    }

    /**
     * Lee hasta [count] muestras de la canción actual. Al terminar una
     * canción pasa sola a la siguiente; si una falla, la salta. Devuelve
     * 0 si no hay nada que sonar (pausa, lista vacía o música apagada
     * desde el controlador).
     */
    fun read(out: ShortArray, count: Int): Int {
        synchronized(lock) {
            if (paused || tracks.isEmpty() || index < 0) return 0
            var attempts = 0
            while (attempts <= tracks.size) {
                if (decoder == null) {
                    decoder = openCurrentLocked()
                    if (decoder == null) {
                        onError?.invoke(
                            "No se pudo abrir ${tracks.getOrNull(index)?.name ?: "la canción"}" +
                                ", se pasó a la siguiente"
                        )
                        closeDecoderLocked()
                        index = pickNextIndexLocked()
                        attempts++
                        continue
                    }
                }
                val n = decoder!!.read(out, count)
                if (n > 0) return n
                if (n < 0) {
                    onError?.invoke(
                        "No se pudo reproducir ${tracks.getOrNull(index)?.name ?: "la canción"}" +
                            ", se pasó a la siguiente"
                    )
                    closeDecoderLocked()
                    index = pickNextIndexLocked()
                    attempts++
                    continue
                }
                // n == 0: se acabó la canción, a la siguiente.
                closeDecoderLocked()
                index = pickNextIndexLocked()
                attempts++
            }
            return 0
        }
    }

    fun close() {
        synchronized(lock) {
            closeDecoderLocked()
        }
    }

    /** La playlist como JSON, para guardarla en SharedPreferences. */
    fun playlistJson(): String {
        synchronized(lock) {
            val array = JSONArray()
            for (t in tracks) {
                array.put(JSONObject().put("u", t.uri).put("n", t.name))
            }
            return array.toString()
        }
    }

    private fun pickNextIndexLocked(): Int {
        if (tracks.isEmpty()) return -1
        if (tracks.size == 1) return 0
        return if (shuffle) pickRandomIndexLocked(except = index) else (index + 1) % tracks.size
    }

    private fun pickRandomIndexLocked(except: Int): Int {
        if (tracks.size <= 1) return 0
        var next = except
        while (next == except) {
            next = (0 until tracks.size).random()
        }
        return next
    }

    private fun openCurrentLocked(): AudioDecoder? {
        val track = tracks.getOrNull(index) ?: return null
        return try {
            AudioDecoder(context, Uri.parse(track.uri))
        } catch (_: Exception) {
            null
        }
    }

    private fun closeDecoderLocked() {
        try {
            decoder?.close()
        } catch (_: Exception) {
        }
        decoder = null
    }

    private fun notifyTrackChanged() {
        onTrackChanged?.invoke(currentTrack?.name)
    }
}

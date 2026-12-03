package com.babymetalradio.live

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject

/**
 * Control central de la música: lo comparten MainActivity (pantalla)
 * y LiveService (hilo del stream). Guarda playlist, jingles y
 * volúmenes en SharedPreferences "radio_en_vivo_music".
 *
 * La playlist y los jingles guardan URIs con permiso persistente, así
 * que sobreviven al cerrar la app.
 */
object RadioController {

    private const val PREFS_NAME = "radio_en_vivo_music"
    private const val KEY_PLAYLIST = "playlist_json"
    private const val KEY_JINGLES = "jingles_json"
    private const val KEY_MUSIC_VOLUME = "music_volume"
    private const val KEY_MIC_VOLUME = "mic_volume"
    private const val KEY_MUSIC_ENABLED = "music_enabled"
    private const val KEY_SHUFFLE = "shuffle"
    private const val KEY_MONITOR = "monitor_enabled"

    private var appContext: Context? = null
    private var musicPlayer: MusicPlayer? = null
    val jinglePlayer = JinglePlayer()

    /** Volumen de la música de fondo, 0-100. */
    @Volatile
    var musicVolume = 70

    /** Volumen del micrófono, 0-100. */
    @Volatile
    var micVolume = 100

    /** ¿Suena la música de fondo? */
    @Volatile
    var musicEnabled = true

    /**
     * ¿Se escucha la mezcla en el teléfono (monitoreo local)? Apagado
     * por defecto: con el micrófono abierto y el altavoz se retroalimenta.
     */
    @Volatile
    var monitorEnabled = false

    private val jingleUris = arrayOfNulls<String>(JinglePlayer.SLOT_COUNT)
    private val jingleNames = arrayOfNulls<String>(JinglePlayer.SLOT_COUNT)

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        val prefs = prefs()
        musicVolume = prefs.getInt(KEY_MUSIC_VOLUME, 70).coerceIn(0, 100)
        micVolume = prefs.getInt(KEY_MIC_VOLUME, 100).coerceIn(0, 100)
        musicEnabled = prefs.getBoolean(KEY_MUSIC_ENABLED, true)
        monitorEnabled = prefs.getBoolean(KEY_MONITOR, false)
        val player = MusicPlayer(app)
        player.shuffle = prefs.getBoolean(KEY_SHUFFLE, false)
        player.onTrackChanged = { name ->
            LiveState.setMusic(name ?: "", isPlaying())
        }
        player.onError = { msg ->
            LiveState.setMusicError(msg)
        }
        player.setPlaylist(loadPlaylist(prefs))
        musicPlayer = player
        loadJingles(prefs)
        LiveState.setMusic(player.currentTrack?.name ?: "", isPlaying())
    }

    val shuffle: Boolean
        get() = musicPlayer?.shuffle ?: false

    fun isPlaying(): Boolean {
        val player = musicPlayer ?: return false
        return musicEnabled && player.trackCount > 0 && !player.isPaused
    }

    fun currentTrackName(): String? = musicPlayer?.currentTrack?.name

    /** Agrega canciones a la playlist. Devuelve cuántas se agregaron. */
    fun addTracks(context: Context, uris: List<Uri>): Int {
        val player = musicPlayer ?: return 0
        val tracks = mutableListOf<MusicPlayer.Track>()
        for (uri in uris) {
            takePermission(context, uri)
            tracks.add(MusicPlayer.Track(uri.toString(), displayName(context, uri)))
        }
        if (tracks.isEmpty()) return 0
        player.addTracks(tracks)
        savePlaylist()
        LiveState.setMusic(player.currentTrack?.name ?: "", isPlaying())
        return tracks.size
    }

    fun clearPlaylist() {
        musicPlayer?.clear()
        savePlaylist()
        LiveState.setMusic("", false)
    }

    fun next() {
        musicPlayer?.next()
        LiveState.setMusic(currentTrackName() ?: "", isPlaying())
    }

    fun previous() {
        musicPlayer?.previous()
        LiveState.setMusic(currentTrackName() ?: "", isPlaying())
    }

    fun togglePause() {
        musicPlayer?.togglePause()
        LiveState.setMusic(currentTrackName() ?: "", isPlaying())
    }

    fun updateMusicEnabled(enabled: Boolean) {
        musicEnabled = enabled
        prefs().edit().putBoolean(KEY_MUSIC_ENABLED, enabled).apply()
        LiveState.setMusic(currentTrackName() ?: "", isPlaying())
    }

    fun updateMonitorEnabled(enabled: Boolean) {
        monitorEnabled = enabled
        prefs().edit().putBoolean(KEY_MONITOR, enabled).apply()
    }

    fun setShuffle(enabled: Boolean) {
        musicPlayer?.shuffle = enabled
        prefs().edit().putBoolean(KEY_SHUFFLE, enabled).apply()
    }

    fun updateMusicVolume(volume: Int) {
        musicVolume = volume.coerceIn(0, 100)
        prefs().edit().putInt(KEY_MUSIC_VOLUME, musicVolume).apply()
    }

    fun updateMicVolume(volume: Int) {
        micVolume = volume.coerceIn(0, 100)
        prefs().edit().putInt(KEY_MIC_VOLUME, micVolume).apply()
    }

    /** Lee música para mezclarla en el stream. 0 si no hay nada que sonar. */
    fun readMusic(out: ShortArray, count: Int): Int {
        if (!musicEnabled) return 0
        return musicPlayer?.read(out, count) ?: 0
    }

    fun mixJingles(mix: FloatArray, count: Int) {
        jinglePlayer.mixInto(mix, count, 1.0f)
    }

    /**
     * Asigna un audio a un slot de jingle. Devuelve el nombre que se
     * muestra en el botón. La decodificación va en segundo plano.
     */
    fun setJingle(context: Context, slot: Int, uri: Uri): String {
        if (slot !in 0 until JinglePlayer.SLOT_COUNT) return ""
        takePermission(context, uri)
        val name = displayName(context, uri)
        jingleUris[slot] = uri.toString()
        jingleNames[slot] = name
        saveJingles()
        val app = appContext ?: context.applicationContext
        Thread({
            val ok = jinglePlayer.load(app, slot, uri)
            if (!ok) {
                jingleUris[slot] = null
                jingleNames[slot] = null
                saveJingles()
                LiveState.setMusicError("No se pudo cargar el jingle, prueba con otro audio.")
            }
        }, "radio-load-jingle").start()
        return name
    }

    fun jingleName(slot: Int): String? =
        if (slot in 0 until JinglePlayer.SLOT_COUNT) jingleNames[slot] else null

    fun playJingle(slot: Int) {
        jinglePlayer.play(slot)
    }

    private fun prefs(): SharedPreferences =
        appContext!!.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun loadPlaylist(prefs: SharedPreferences): List<MusicPlayer.Track> {
        val tracks = mutableListOf<MusicPlayer.Track>()
        try {
            val array = JSONArray(prefs.getString(KEY_PLAYLIST, "[]") ?: "[]")
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                tracks.add(
                    MusicPlayer.Track(
                        uri = obj.getString("u"),
                        name = obj.optString("n", "Canción")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return tracks
    }

    private fun savePlaylist() {
        val player = musicPlayer ?: return
        try {
            prefs().edit().putString(KEY_PLAYLIST, player.playlistJson()).apply()
        } catch (_: Exception) {
        }
    }

    private fun loadJingles(prefs: SharedPreferences) {
        try {
            val array = JSONArray(prefs.getString(KEY_JINGLES, "[]") ?: "[]")
            for (i in 0 until minOf(array.length(), JinglePlayer.SLOT_COUNT)) {
                val obj = array.getJSONObject(i)
                jingleUris[i] = obj.optString("u", "").takeIf { it.isNotBlank() }
                jingleNames[i] = obj.optString("n", "").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
        }
        val app = appContext ?: return
        Thread({
            for (slot in 0 until JinglePlayer.SLOT_COUNT) {
                val uriString = jingleUris[slot] ?: continue
                try {
                    jinglePlayer.load(app, slot, Uri.parse(uriString))
                } catch (_: Exception) {
                }
            }
        }, "radio-load-jingles").start()
    }

    private fun saveJingles() {
        try {
            val array = JSONArray()
            for (slot in 0 until JinglePlayer.SLOT_COUNT) {
                val obj = JSONObject()
                obj.put("u", jingleUris[slot] ?: "")
                obj.put("n", jingleNames[slot] ?: "")
                array.put(obj)
            }
            prefs().edit().putString(KEY_JINGLES, array.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun takePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
            // Algunos proveedores no dan permiso persistente; igual se
            // puede usar la URI mientras la app siga viva.
        }
    }

    private fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Audio"
    }
}

package com.babymetalradio.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Estado de la transmisión que ven el servicio y la pantalla. */
enum class LiveStatus {
    DETENIDO,
    CONECTANDO,
    EN_VIVO,
    ERROR,
    /** Prueba de niveles: mic + música locales, sin transmitir. */
    PREVIEW
}

data class LiveUiState(
    val status: LiveStatus = LiveStatus.DETENIDO,
    val message: String = "",
    /** Nivel del micrófono, de 0 a 1. */
    val micLevel: Float = 0f,
    /** Nivel de la música de fondo (con ganancia y ducking), de 0 a 1. */
    val musicLevel: Float = 0f,
    val elapsedSeconds: Long = 0L,
    /** Canción actual de la playlist (vacío si no hay ninguna). */
    val trackName: String = "",
    /** ¿Está sonando la música de fondo ahora mismo? */
    val musicPlaying: Boolean = false,
    /** Último error de música (p. ej. canción saltada). Se limpia al mostrarlo. */
    val musicError: String = ""
)

/**
 * Estado compartido entre LiveService y MainActivity. El servicio lo
 * actualiza y la pantalla lo observa; así no hace falta enlazar (bind)
 * el servicio.
 */
object LiveState {
    private val _state = MutableStateFlow(LiveUiState())
    val state: StateFlow<LiveUiState> = _state.asStateFlow()

    fun setStatus(status: LiveStatus, message: String = "") {
        _state.value = _state.value.copy(status = status, message = message)
    }

    fun setLevel(level: Float) {
        _state.value = _state.value.copy(micLevel = level.coerceIn(0f, 1f))
    }

    fun setMusicLevel(level: Float) {
        _state.value = _state.value.copy(musicLevel = level.coerceIn(0f, 1f))
    }

    fun setElapsed(seconds: Long) {
        _state.value = _state.value.copy(elapsedSeconds = seconds)
    }

    fun setMusic(trackName: String, playing: Boolean) {
        _state.value = _state.value.copy(trackName = trackName, musicPlaying = playing)
    }

    fun setMusicError(message: String) {
        _state.value = _state.value.copy(musicError = message)
    }

    fun clearMusicError() {
        _state.value = _state.value.copy(musicError = "")
    }

    fun reset() {
        _state.value = LiveUiState()
    }
}

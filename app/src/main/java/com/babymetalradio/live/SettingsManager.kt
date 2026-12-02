package com.babymetalradio.live

import android.content.Context

/**
 * Datos del stream de Zeno. Se guardan SOLO en el teléfono
 * (SharedPreferences local); nunca se escriben en el código ni salen
 * del aparato.
 */
data class StreamSettings(
    val host: String,
    val port: Int,
    val mount: String,
    val password: String
) {
    /** El mountpoint de Zeno siempre lleva "/" al inicio. */
    fun normalizedMount(): String = if (mount.startsWith("/")) mount else "/$mount"

    /** Listo para transmitir: host, mount y contraseña llenos, puerto válido. */
    fun isComplete(): Boolean =
        host.isNotBlank() && mount.isNotBlank() && password.isNotBlank() && port in 1..65535
}

class SettingsManager(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): StreamSettings = StreamSettings(
        host = prefs.getString(KEY_HOST, DEFAULT_HOST) ?: DEFAULT_HOST,
        port = prefs.getInt(KEY_PORT, DEFAULT_PORT),
        mount = prefs.getString(KEY_MOUNT, "") ?: "",
        password = prefs.getString(KEY_PASSWORD, "") ?: ""
    )

    fun save(settings: StreamSettings) {
        prefs.edit()
            .putString(KEY_HOST, settings.host.trim())
            .putInt(KEY_PORT, settings.port)
            .putString(KEY_MOUNT, settings.normalizedMount())
            .putString(KEY_PASSWORD, settings.password)
            .apply()
    }

    /**
     * ¿La transmisión quedó activa? Sirve para reanudar solos si Android
     * mata el servicio en segundo plano.
     */
    fun setStreamingActive(active: Boolean) {
        prefs.edit().putBoolean(KEY_STREAMING_ACTIVE, active).apply()
    }

    fun isStreamingActive(): Boolean = prefs.getBoolean(KEY_STREAMING_ACTIVE, false)

    companion object {
        private const val PREFS_NAME = "radio_en_vivo_settings"
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_MOUNT = "mount"
        private const val KEY_PASSWORD = "password"
        private const val KEY_STREAMING_ACTIVE = "streaming_active"
        const val DEFAULT_HOST = "stream.zeno.fm"
        const val DEFAULT_PORT = 80
    }
}

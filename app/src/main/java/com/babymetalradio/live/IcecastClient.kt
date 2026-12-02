package com.babymetalradio.live

import android.util.Base64
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Cliente mínimo del protocolo fuente de Icecast, que es el que acepta
 * Zeno para transmitir en vivo.
 *
 * Protocolo (verificado en la ayuda de Zeno):
 *   1. TCP a host:puerto.
 *   2. Enviar: "SOURCE <mountpoint> HTTP/1.0" + "Authorization: Basic
 *      base64(source:<contraseña>)" + "Content-Type: audio/mpeg" +
 *      headers Ice-* y una línea en blanco.
 *   3. El servidor responde "HTTP/1.0 200 OK" y a partir de ahí se
 *      mandan frames MP3 sin parar.
 *   4. Cuando este codificador se conecta, el AutoDJ de Zeno se detiene
 *      solo; al desconectar, el AutoDJ vuelve solo.
 *
 * Esta clase es sincrónica a propósito: la usa el hilo de transmisión
 * del servicio. Cerrar el socket desde otro hilo interrumpe un envío
 * bloqueado (eso es lo que hace LiveService al detener).
 */
class IcecastClient(private val settings: StreamSettings) {

    private var socket: Socket? = null
    private var output: OutputStream? = null

    /**
     * Conecta y hace el handshake. Lanza IOException con un mensaje en
     * español si algo falla (contraseña, host, mountpoint...).
     */
    @Throws(IOException::class)
    fun connect() {
        val socket = Socket()
        try {
            socket.connect(
                InetSocketAddress(settings.host, settings.port),
                CONNECT_TIMEOUT_MS
            )
            socket.soTimeout = READ_TIMEOUT_MS
            val auth = Base64.encodeToString(
                "source:${settings.password}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP
            )
            val headers = StringBuilder()
                .append("SOURCE ${settings.normalizedMount()} HTTP/1.0\r\n")
                .append("Authorization: Basic ").append(auth).append("\r\n")
                .append("Content-Type: audio/mpeg\r\n")
                .append("Ice-Name: Babymetal Radio en Vivo\r\n")
                .append("Ice-Description: Transmision en vivo desde la app Radio en Vivo\r\n")
                .append("Ice-Public: 0\r\n")
                .append("\r\n")
                .toString()
            val out = socket.getOutputStream()
            out.write(headers.toByteArray(Charsets.UTF_8))
            out.flush()
            val statusLine = BufferedReader(
                InputStreamReader(socket.getInputStream(), Charsets.UTF_8)
            ).readLine()
                ?: throw IOException("El servidor cerró la conexión sin responder")
            if (!statusLine.contains("200")) {
                throw IOException(mapStatusToMessage(statusLine))
            }
            this.socket = socket
            this.output = out
        } catch (e: IOException) {
            try {
                socket.close()
            } catch (_: IOException) {
                // Ya estamos en un error; no hay nada más que hacer.
            }
            throw e
        }
    }

    /** Manda un bloque de bytes MP3 al servidor. */
    @Throws(IOException::class)
    fun send(data: ByteArray) {
        output?.write(data)
            ?: throw IOException("No hay conexión con el servidor")
    }

    /** Cierra la conexión. No lanza excepciones. */
    fun disconnect() {
        try {
            output?.close()
        } catch (_: IOException) {
        }
        try {
            socket?.close()
        } catch (_: IOException) {
        }
        output = null
        socket = null
    }

    private fun mapStatusToMessage(statusLine: String): String = when {
        statusLine.contains("401") ->
            "Contraseña de fuente incorrecta (HTTP 401). Revisa la contraseña en Ajustes."
        statusLine.contains("403") ->
            "El servidor rechazó la conexión (HTTP 403). Revisa el mountpoint en Ajustes."
        statusLine.contains("404") ->
            "Mountpoint no encontrado (HTTP 404). Revisa el mountpoint en Ajustes."
        else -> "El servidor rechazó la conexión: $statusLine"
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 10_000
    }
}

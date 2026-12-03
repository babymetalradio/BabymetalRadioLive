package com.babymetalradio.live

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Servicio en primer plano que transmite el micrófono en vivo a Zeno.
 *
 * Flujo: micrófono (AudioRecord, 44.1 kHz mono) -> mezcla con música
 * de fondo (con ducking) y jingles -> MP3 con LAME (128 kbps estéreo)
 * -> cliente Icecast -> Zeno. La notificación persistente es lo que
 * evita que Android mate la transmisión mientras está en vivo.
 *
 * Si el monitoreo local está prendido, la misma mezcla también se
 * escucha en el teléfono (AudioTrack); un fallo ahí nunca tumba el
 * stream.
 *
 * Si se cae la conexión, reintenta solo con espera creciente (2 s, 4 s,
 * 8 s... hasta 30 s). El micrófono sigue prendido y lo que se codifica
 * mientras no hay conexión se descarta, para no acumular retraso.
 */
class LiveService : Service() {

    companion object {
        const val ACTION_START = "com.babymetalradio.live.action.START"
        const val ACTION_STOP = "com.babymetalradio.live.action.STOP"
        const val ACTION_PREVIEW_START = "com.babymetalradio.live.action.PREVIEW_START"
        const val ACTION_PREVIEW_STOP = "com.babymetalradio.live.action.PREVIEW_STOP"
        private const val CHANNEL_ID = "radio_en_vivo_live"
        private const val NOTIFICATION_ID = 1
        private const val SAMPLE_RATE = 44100
        private const val PCM_CHUNK_SAMPLES = 4096
        private const val RECONNECT_INITIAL_MS = 2_000L
        private const val RECONNECT_MAX_MS = 30_000L
        // Ducking: si el mic pasa este RMS, la música baja a DUCK_LEVEL.
        private const val DUCK_THRESHOLD = 0.08
        private const val DUCK_LEVEL = 0.2f
    }

    @Volatile
    private var running = false
    private var streamThread: Thread? = null
    private var client: IcecastClient? = null
    private var startTimeMs = 0L

    @Volatile
    private var previewing = false
    private var previewThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startStreaming()
            ACTION_STOP -> stopStreaming()
            ACTION_PREVIEW_START -> startPreview()
            ACTION_PREVIEW_STOP -> stopPreview()
            null -> {
                // Android nos reinició tras matarnos: si estábamos en vivo,
                // reanudamos solos. La prueba nunca se reanuda sola.
                if (SettingsManager(this).isStreamingActive()) startStreaming()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        streamThread?.interrupt()
        previewing = false
        previewThread?.interrupt()
        try {
            client?.disconnect()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun startStreaming() {
        if (running) return
        // Si estábamos probando niveles, la prueba se detiene sola antes
        // de transmitir: el vivo usa el micrófono a partir de aquí.
        if (previewing) stopPreview()
        RadioController.init(applicationContext)
        val settings = SettingsManager(this).load()
        if (!settings.isComplete()) {
            LiveState.setStatus(
                LiveStatus.ERROR,
                "Faltan los datos de Zeno. Llena host, mountpoint y contraseña en Ajustes."
            )
            stopSelf()
            return
        }
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Conectando con Zeno…"))
        SettingsManager(this).setStreamingActive(true)
        LiveState.reset()
        LiveState.setStatus(LiveStatus.CONECTANDO, "Conectando con Zeno…")
        running = true
        startTimeMs = SystemClock.elapsedRealtime()
        streamThread = Thread({ streamLoop(settings) }, "radio-live-stream").apply { start() }
    }

    private fun stopStreaming() {
        if (!running && streamThread == null) {
            stopSelf()
            return
        }
        running = false
        SettingsManager(this).setStreamingActive(false)
        streamThread?.interrupt()
        try {
            // Cerrar el socket desbloquea un envío que esté esperando.
            client?.disconnect()
        } catch (_: Exception) {
        }
        // El hilo termina solo en su finally: ahí hace stopForeground y stopSelf.
    }

    /**
     * Estado que lleva la mezcla entre bloques: la ganancia de ducking
     * sube y baja suave, no de golpe, para que no se oigan clics.
     */
    private class MixState {
        var duckGain = 1f
    }

    /**
     * Mezcla un bloque de micrófono con la música de fondo (con
     * ducking: baja sola cuando se habla) y los jingles, en flotantes
     * y con clamp al final para no saturar. Escribe el PCM mezclado de
     * vuelta en [pcm] y devuelve el RMS del micrófono y el de la
     * música (0 si no suena). La usan igual el vivo y la prueba de
     * niveles, para que lo que se ve en las barras sea lo mismo que
     * sale al aire.
     */
    private fun mixBlock(
        pcm: ShortArray,
        read: Int,
        musicBuf: ShortArray,
        state: MixState
    ): Pair<Double, Double> {
        val micRms = rms(pcm, read)
        val targetDuck = if (micRms > DUCK_THRESHOLD) DUCK_LEVEL else 1f
        state.duckGain += if (targetDuck < state.duckGain) {
            (targetDuck - state.duckGain) * 0.25f
        } else {
            (targetDuck - state.duckGain) * 0.02f
        }
        val mix = FloatArray(read)
        val micGain = RadioController.micVolume / 100f
        for (i in 0 until read) {
            mix[i] = (pcm[i] / 32768f) * micGain
        }
        var musicRms = 0.0
        if (RadioController.musicEnabled) {
            val got = RadioController.readMusic(musicBuf, read)
            if (got > 0) {
                val musicGain = (RadioController.musicVolume / 100f) * state.duckGain
                var sumSq = 0.0
                for (i in 0 until got) {
                    val s = (musicBuf[i] / 32768f) * musicGain
                    mix[i] += s
                    sumSq += s * s
                }
                musicRms = sqrt(sumSq / got)
            }
        }
        RadioController.mixJingles(mix, read)
        for (i in 0 until read) {
            pcm[i] = (mix[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        return micRms to musicRms
    }

    /**
     * Prueba de niveles: abre el micrófono y reproduce la música de la
     * playlist en local, SIN transmitir nada a Zeno (sin Icecast, sin
     * codificar MP3, sin tocar el estado de streaming). Solo mueve las
     * barras de mic y música con los niveles reales. Si el monitoreo
     * está prendido, la mezcla también suena en el teléfono; si no,
     * la prueba es solo visual. Vive solo mientras la pantalla está
     * abierta: la actividad la detiene al salir.
     */
    private fun startPreview() {
        if (previewing || running) return
        RadioController.init(applicationContext)
        LiveState.reset()
        LiveState.setStatus(LiveStatus.PREVIEW, "Probando niveles")
        previewing = true
        previewThread = Thread({ previewLoop() }, "radio-live-preview").apply { start() }
    }

    private fun stopPreview() {
        if (!previewing && previewThread == null) return
        previewing = false
        previewThread?.interrupt()
        // El hilo termina solo en su finally: ahí libera el micrófono
        // y, si no se está transmitiendo, detiene el servicio.
    }

    private fun previewLoop() {
        var audioRecord: AudioRecord? = null
        var monitor: MonitorPlayer? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = max(if (minBuf > 0) minBuf else 0, 16384)
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                LiveState.setStatus(
                    LiveStatus.ERROR,
                    "No se pudo abrir el micrófono. Revisa el permiso de micrófono."
                )
                return
            }
            audioRecord.startRecording()
            val pcm = ShortArray(PCM_CHUNK_SAMPLES)
            val musicBuf = ShortArray(PCM_CHUNK_SAMPLES)
            val mixState = MixState()
            var lastLevelMs = 0L
            var lastTrackMs = 0L
            while (previewing) {
                val read = audioRecord.read(pcm, 0, pcm.size)
                if (read < 0) {
                    LiveState.setStatus(
                        LiveStatus.ERROR,
                        "Error al leer el micrófono (código $read)."
                    )
                    break
                }
                if (read == 0) continue
                val (micRms, musicRms) = mixBlock(pcm, read, musicBuf, mixState)
                // Monitoreo local solo si está prendido; si no, la
                // prueba es solo visual (las barras se mueven igual).
                if (RadioController.monitorEnabled) {
                    if (monitor == null) monitor = MonitorPlayer()
                    monitor?.write(pcm, read)
                } else if (monitor != null) {
                    monitor?.release()
                    monitor = null
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastLevelMs >= 100) {
                    LiveState.setLevel((micRms * 4).coerceIn(0.0, 1.0).toFloat())
                    LiveState.setMusicLevel((musicRms * 4).coerceIn(0.0, 1.0).toFloat())
                    lastLevelMs = now
                }
                if (now - lastTrackMs >= 1000) {
                    LiveState.setMusic(
                        RadioController.currentTrackName() ?: "",
                        RadioController.isPlaying()
                    )
                    lastTrackMs = now
                }
            }
        } catch (_: InterruptedException) {
            // Nos pidieron parar; salimos del bucle.
        } finally {
            try {
                audioRecord?.stop()
            } catch (_: Exception) {
            }
            audioRecord?.release()
            try {
                monitor?.release()
            } catch (_: Exception) {
            }
            previewing = false
            // Si terminamos por un error, que el mensaje quede visible
            // en la pantalla (solo se limpian los niveles). Si fue una
            // parada normal, se vuelve a "Detenido".
            if (LiveState.state.value.status == LiveStatus.ERROR) {
                LiveState.setLevel(0f)
                LiveState.setMusicLevel(0f)
            } else {
                LiveState.reset()
            }
            // Solo se detiene el servicio si no se está transmitiendo:
            // si el usuario pasó de la prueba al vivo, el servicio
            // sigue con la transmisión y no se debe matar aquí.
            if (!running) stopSelf()
        }
    }

    private fun streamLoop(settings: StreamSettings) {
        var encoder: Mp3Encoder? = null
        var audioRecord: AudioRecord? = null
        var monitor: MonitorPlayer? = null
        var reconnectDelayMs = RECONNECT_INITIAL_MS
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = max(if (minBuf > 0) minBuf else 0, 16384)
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                LiveState.setStatus(
                    LiveStatus.ERROR,
                    "No se pudo abrir el micrófono. Revisa el permiso de micrófono."
                )
                return
            }
            try {
                encoder = Mp3Encoder(SAMPLE_RATE, 2, 128)
            } catch (e: Exception) {
                LiveState.setStatus(
                    LiveStatus.ERROR,
                    "No se pudo iniciar el codificador MP3: ${e.message}"
                )
                return
            }
            audioRecord.startRecording()
            val pcm = ShortArray(PCM_CHUNK_SAMPLES)
            val musicBuf = ShortArray(PCM_CHUNK_SAMPLES)
            val mixState = MixState()
            var lastLevelMs = 0L
            var lastTimerMs = 0L
            var lastRms = 0.0
            while (running) {
                if (client == null) {
                    try {
                        val connected = IcecastClient(settings)
                        connected.connect()
                        client = connected
                        reconnectDelayMs = RECONNECT_INITIAL_MS
                        LiveState.setStatus(LiveStatus.EN_VIVO, "En vivo")
                        updateNotification("En vivo — Babymetal Radio")
                    } catch (e: IOException) {
                        LiveState.setStatus(LiveStatus.CONECTANDO, "Sin conexión: ${e.message}")
                        try {
                            Thread.sleep(reconnectDelayMs)
                        } catch (_: InterruptedException) {
                            break
                        }
                        reconnectDelayMs = min(reconnectDelayMs * 2, RECONNECT_MAX_MS)
                        continue
                    }
                }
                val read = audioRecord.read(pcm, 0, pcm.size)
                if (read < 0) {
                    LiveState.setStatus(
                        LiveStatus.ERROR,
                        "Error al leer el micrófono (código $read)."
                    )
                    break
                }
                if (read == 0) continue
                val (micRms, musicRms) = mixBlock(pcm, read, musicBuf, mixState)
                lastRms = micRms
                // Monitoreo local: la misma mezcla que va al aire suena
                // en el teléfono. Si se apaga, se libera el reproductor.
                if (RadioController.monitorEnabled) {
                    if (monitor == null) monitor = MonitorPlayer()
                    monitor?.write(pcm, read)
                } else if (monitor != null) {
                    monitor?.release()
                    monitor = null
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastLevelMs >= 100) {
                    LiveState.setLevel((lastRms * 4).coerceIn(0.0, 1.0).toFloat())
                    LiveState.setMusicLevel((musicRms * 4).coerceIn(0.0, 1.0).toFloat())
                    lastLevelMs = now
                }
                if (now - lastTimerMs >= 1000) {
                    LiveState.setElapsed((now - startTimeMs) / 1000)
                    LiveState.setMusic(
                        RadioController.currentTrackName() ?: "",
                        RadioController.isPlaying()
                    )
                    lastTimerMs = now
                }
                val mp3 = encoder.encode(pcm, read) ?: continue
                try {
                    client?.send(mp3)
                } catch (e: IOException) {
                    try {
                        client?.disconnect()
                    } catch (_: IOException) {
                    }
                    client = null
                    LiveState.setStatus(LiveStatus.CONECTANDO, "Se cortó la conexión, reintentando…")
                }
            }
        } catch (_: InterruptedException) {
            // Nos pidieron parar; salimos del bucle.
        } finally {
            try {
                val tail = encoder?.flush()
                if (tail != null && tail.isNotEmpty()) {
                    try {
                        client?.send(tail)
                    } catch (_: IOException) {
                    }
                }
            } catch (_: Exception) {
            }
            try {
                client?.disconnect()
            } catch (_: Exception) {
            }
            client = null
            try {
                audioRecord?.stop()
            } catch (_: Exception) {
            }
            audioRecord?.release()
            try {
                monitor?.release()
            } catch (_: Exception) {
            }
            try {
                encoder?.close()
            } catch (_: Exception) {
            }
            running = false
            // Si terminamos por un error, que el mensaje quede visible en
            // la pantalla (solo se limpian nivel y temporizador). Si fue
            // una parada normal, se vuelve a "Detenido".
            if (LiveState.state.value.status == LiveStatus.ERROR) {
                LiveState.setLevel(0f)
                LiveState.setMusicLevel(0f)
                LiveState.setElapsed(0)
            } else {
                LiveState.reset()
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** RMS del bloque PCM, de 0 a ~1. Sirve para el nivel y el ducking. */
    private fun rms(pcm: ShortArray, count: Int): Double {
        var sum = 0.0
        for (i in 0 until count) {
            val s = pcm[i].toDouble() / 32768.0
            sum += s * s
        }
        return sqrt(sum / count)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Transmisión en vivo",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Aviso mientras la app transmite en vivo a Zeno"
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_radio)
            .setContentTitle("Babymetal Radio — En vivo")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, buildNotification(text))
    }
}

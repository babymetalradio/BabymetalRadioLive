package com.babymetalradio.live

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.babymetalradio.live.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settingsManager: SettingsManager

    private var pendingJingleSlot = 0
    private var lastTrackName: String? = null
    private var lastMusicPlaying: Boolean? = null
    private var lastMusicError = ""
    /** ¿El permiso que se pidió era para la prueba de niveles? */
    private var pendingPreview = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) {
            if (pendingPreview) {
                pendingPreview = false
                startPreview()
            } else {
                startLive()
            }
        } else {
            pendingPreview = false
            Toast.makeText(
                this,
                "Sin permiso de micrófono no se puede transmitir.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val addMusicLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@registerForActivityResult
        val added = RadioController.addTracks(this, uris)
        if (added > 0) {
            Toast.makeText(this, getString(R.string.music_added, added), Toast.LENGTH_SHORT).show()
        }
    }

    private val pickJingleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val name = RadioController.setJingle(this, pendingJingleSlot, uri)
        setJingleButtonLabel(pendingJingleSlot, name)
        Toast.makeText(
            this,
            getString(R.string.jingle_set, pendingJingleSlot + 1),
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settingsManager = SettingsManager(this)
        RadioController.init(this)

        binding.buttonTransmit.setOnClickListener { onTransmitClicked() }
        binding.buttonPreview.setOnClickListener { onPreviewClicked() }
        binding.buttonSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // --- Música de fondo ---
        binding.switchMusic.isChecked = RadioController.musicEnabled
        binding.switchMusic.setOnCheckedChangeListener { _, checked ->
            RadioController.updateMusicEnabled(checked)
        }
        binding.switchShuffle.isChecked = RadioController.shuffle
        binding.switchShuffle.setOnCheckedChangeListener { _, checked ->
            RadioController.setShuffle(checked)
        }
        binding.switchMonitor.isChecked = RadioController.monitorEnabled
        binding.switchMonitor.setOnCheckedChangeListener { _, checked ->
            RadioController.updateMonitorEnabled(checked)
        }
        binding.buttonAddMusic.setOnClickListener {
            addMusicLauncher.launch(arrayOf("audio/*"))
        }
        binding.buttonClearPlaylist.setOnClickListener {
            RadioController.clearPlaylist()
            Toast.makeText(this, R.string.playlist_cleared, Toast.LENGTH_SHORT).show()
        }
        binding.buttonPrev.setOnClickListener { RadioController.previous() }
        binding.buttonNext.setOnClickListener { RadioController.next() }
        binding.buttonPlayPause.setOnClickListener { RadioController.togglePause() }

        // --- Volúmenes ---
        binding.textMicVolume.text = getString(R.string.mic_volume, RadioController.micVolume)
        binding.seekMic.max = 100
        binding.seekMic.progress = RadioController.micVolume
        binding.seekMic.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                RadioController.updateMicVolume(progress)
                binding.textMicVolume.text = getString(R.string.mic_volume, progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        binding.textMusicVolume.text =
            getString(R.string.music_volume, RadioController.musicVolume)
        binding.seekMusic.max = 100
        binding.seekMusic.progress = RadioController.musicVolume
        binding.seekMusic.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                RadioController.updateMusicVolume(progress)
                binding.textMusicVolume.text = getString(R.string.music_volume, progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // --- Jingles ---
        for (slot in 0 until JinglePlayer.SLOT_COUNT) {
            setJingleButtonLabel(slot, RadioController.jingleName(slot))
            jinglePlayButton(slot).setOnClickListener { RadioController.playJingle(slot) }
            jinglePickButton(slot).setOnClickListener {
                pendingJingleSlot = slot
                pickJingleLauncher.launch(arrayOf("audio/*"))
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LiveState.state.collect { render(it) }
            }
        }
        renderConfigSummary()
    }

    override fun onResume() {
        super.onResume()
        renderConfigSummary()
    }

    override fun onStop() {
        super.onStop()
        // La prueba de niveles solo vive mientras la pantalla está abierta.
        if (LiveState.state.value.status == LiveStatus.PREVIEW) {
            stopPreview()
        }
    }

    private fun renderConfigSummary() {
        val s = settingsManager.load()
        binding.textConfig.text = if (s.host.isBlank() && s.mount.isBlank()) {
            getString(R.string.config_empty)
        } else {
            getString(R.string.config_summary, s.host, s.port, s.normalizedMount())
        }
    }

    private fun onTransmitClicked() {
        val status = LiveState.state.value.status
        if (status == LiveStatus.EN_VIVO || status == LiveStatus.CONECTANDO) {
            stopLive()
            return
        }
        if (status == LiveStatus.PREVIEW) {
            // De la prueba al vivo: se detiene la prueba y se transmite.
            stopPreview()
        }
        if (!settingsManager.load().isComplete()) {
            Toast.makeText(this, "Primero llena los datos de Zeno en Ajustes.", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing += Manifest.permission.POST_NOTIFICATIONS
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            startLive()
        }
    }

    private fun onPreviewClicked() {
        if (LiveState.state.value.status == LiveStatus.PREVIEW) {
            stopPreview()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingPreview = true
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        } else {
            startPreview()
        }
    }

    private fun startPreview() {
        val intent = Intent(this, LiveService::class.java).apply {
            action = LiveService.ACTION_PREVIEW_START
        }
        startService(intent)
    }

    private fun stopPreview() {
        val intent = Intent(this, LiveService::class.java).apply {
            action = LiveService.ACTION_PREVIEW_STOP
        }
        startService(intent)
    }

    private fun startLive() {
        val intent = Intent(this, LiveService::class.java).apply {
            action = LiveService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopLive() {
        val intent = Intent(this, LiveService::class.java).apply {
            action = LiveService.ACTION_STOP
        }
        startService(intent)
    }

    private fun render(state: LiveUiState) {
        binding.textStatus.text = when (state.status) {
            LiveStatus.DETENIDO -> getString(R.string.status_stopped)
            LiveStatus.CONECTANDO -> getString(R.string.status_connecting, state.message)
            LiveStatus.EN_VIVO -> getString(R.string.status_live)
            LiveStatus.PREVIEW -> getString(R.string.status_preview)
            LiveStatus.ERROR -> getString(R.string.status_error, state.message)
        }
        binding.buttonTransmit.text = when (state.status) {
            LiveStatus.EN_VIVO, LiveStatus.CONECTANDO -> getString(R.string.stop)
            else -> getString(R.string.transmit)
        }
        // La prueba solo existe cuando no se está en vivo.
        binding.buttonPreview.visibility = when (state.status) {
            LiveStatus.EN_VIVO, LiveStatus.CONECTANDO -> View.GONE
            else -> View.VISIBLE
        }
        binding.buttonPreview.text = when (state.status) {
            LiveStatus.PREVIEW -> getString(R.string.stop_preview)
            else -> getString(R.string.preview_levels)
        }
        binding.levelBar.progress = (state.micLevel * 100).toInt()
        binding.levelBarMusic.progress = (state.musicLevel * 100).toInt()
        binding.textTimer.text = formatTime(state.elapsedSeconds)

        // Música: solo se toca la pantalla cuando algo cambió, para no
        // pelear con los switches y sliders mientras el usuario los usa.
        if (state.trackName != lastTrackName) {
            lastTrackName = state.trackName
            binding.textTrack.text = state.trackName.ifBlank { getString(R.string.no_track) }
        }
        if (state.musicPlaying != lastMusicPlaying) {
            lastMusicPlaying = state.musicPlaying
            binding.buttonPlayPause.text = getString(
                if (state.musicPlaying) R.string.pause else R.string.play
            )
        }
        if (state.musicError.isNotBlank() && state.musicError != lastMusicError) {
            lastMusicError = ""
            Toast.makeText(this, state.musicError, Toast.LENGTH_LONG).show()
            LiveState.clearMusicError()
        }
    }

    private fun jinglePlayButton(slot: Int): Button = when (slot) {
        0 -> binding.buttonJingle1
        1 -> binding.buttonJingle2
        2 -> binding.buttonJingle3
        else -> binding.buttonJingle4
    }

    private fun jinglePickButton(slot: Int): Button = when (slot) {
        0 -> binding.buttonJinglePick1
        1 -> binding.buttonJinglePick2
        2 -> binding.buttonJinglePick3
        else -> binding.buttonJinglePick4
    }

    private fun setJingleButtonLabel(slot: Int, name: String?) {
        jinglePlayButton(slot).text = name ?: getString(R.string.jingle_default, slot + 1)
    }

    private fun formatTime(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }
}

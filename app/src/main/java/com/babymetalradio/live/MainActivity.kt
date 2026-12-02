package com.babymetalradio.live

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) {
            startLive()
        } else {
            Toast.makeText(
                this,
                "Sin permiso de micrófono no se puede transmitir.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settingsManager = SettingsManager(this)

        binding.buttonTransmit.setOnClickListener { onTransmitClicked() }
        binding.buttonSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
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
            LiveStatus.ERROR -> getString(R.string.status_error, state.message)
        }
        binding.buttonTransmit.text = when (state.status) {
            LiveStatus.EN_VIVO, LiveStatus.CONECTANDO -> getString(R.string.stop)
            else -> getString(R.string.transmit)
        }
        binding.levelBar.progress = (state.micLevel * 100).toInt()
        binding.textTimer.text = formatTime(state.elapsedSeconds)
    }

    private fun formatTime(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }
}

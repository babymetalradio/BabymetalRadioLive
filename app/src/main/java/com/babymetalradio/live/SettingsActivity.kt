package com.babymetalradio.live

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.babymetalradio.live.databinding.ActivitySettingsBinding

/**
 * Pantalla de ajustes: host, puerto, mountpoint y contraseña de fuente
 * de Zeno. Todo se guarda solo en el teléfono (SharedPreferences).
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settingsManager: SettingsManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settingsManager = SettingsManager(this)

        val current = settingsManager.load()
        binding.editHost.setText(current.host)
        binding.editPort.setText(current.port.toString())
        binding.editMount.setText(current.mount)
        binding.editPassword.setText(current.password)

        binding.buttonSave.setOnClickListener { save() }
    }

    private fun save() {
        val host = binding.editHost.text.toString().trim()
        val port = binding.editPort.text.toString().trim().toIntOrNull()
        val mount = binding.editMount.text.toString().trim()
        val password = binding.editPassword.text.toString()

        if (host.isEmpty()) {
            binding.editHost.error = getString(R.string.error_host_required)
            return
        }
        if (port == null || port !in 1..65535) {
            binding.editPort.error = getString(R.string.error_port_invalid)
            return
        }
        if (mount.isEmpty()) {
            binding.editMount.error = getString(R.string.error_mount_required)
            return
        }
        if (password.isEmpty()) {
            binding.editPassword.error = getString(R.string.error_password_required)
            return
        }
        settingsManager.save(StreamSettings(host, port, mount, password))
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
        finish()
    }
}

package com.voicetochat.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggleOverlay: Button

    private val languages = listOf(
        "en-US" to "English (US)",
        "en-PH" to "English (Philippines)",
        "fil-PH" to "Filipino (Tagalog)",
        "en-GB" to "English (UK)",
        "es-ES" to "Spanish",
        "ja-JP" to "Japanese"
    )

    private val turnOptions = listOf(
        2 to "2 turns",
        4 to "4 turns",
        6 to "6 turns",
        10 to "10 turns",
        999 to "Unlimited (tap mic to stop)"
    )

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvPermissionStatus)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)

        findViewById<Button>(R.id.btnMicPermission).setOnClickListener {
            requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnAccessibilitySettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        val spinner = findViewById<Spinner>(R.id.spinnerLanguage)
        spinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            languages.map { it.second }
        )
        val savedLang = Prefs.getLanguage(this)
        val initialIndex = languages.indexOfFirst { it.first == savedLang }.coerceAtLeast(0)
        spinner.setSelection(initialIndex)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                Prefs.setLanguage(this@MainActivity, languages[pos].first)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val switchAutoSend = findViewById<SwitchMaterial>(R.id.switchAutoSend)
        switchAutoSend.isChecked = Prefs.isAutoSend(this)
        switchAutoSend.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setAutoSend(this, isChecked)
        }

        val switchReadReplies = findViewById<SwitchMaterial>(R.id.switchReadReplies)
        switchReadReplies.isChecked = Prefs.isReadReplies(this)
        switchReadReplies.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setReadReplies(this, isChecked)
        }

        val switchContinuous = findViewById<SwitchMaterial>(R.id.switchContinuous)
        switchContinuous.isChecked = Prefs.isContinuous(this)
        switchContinuous.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setContinuous(this, isChecked)
        }

        val switchBridgeMode = findViewById<SwitchMaterial>(R.id.switchBridgeMode)
        switchBridgeMode.isChecked = Prefs.isBridgeMode(this)
        switchBridgeMode.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setBridgeMode(this, isChecked)
        }

        val switchBridgeSpeak = findViewById<SwitchMaterial>(R.id.switchBridgeSpeak)
        switchBridgeSpeak.isChecked = Prefs.isBridgeSpeak(this)
        switchBridgeSpeak.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setBridgeSpeak(this, isChecked)
        }

        val spinnerTurns = findViewById<Spinner>(R.id.spinnerBridgeTurns)
        spinnerTurns.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            turnOptions.map { it.second }
        )
        val savedTurns = Prefs.getBridgeMaxTurns(this)
        val initialTurnIdx = turnOptions.indexOfFirst { it.first == savedTurns }.coerceAtLeast(2)
        spinnerTurns.setSelection(initialTurnIdx)
        spinnerTurns.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                Prefs.setBridgeMaxTurns(this@MainActivity, turnOptions[pos].first)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnToggleOverlay.setOnClickListener {
            if (FloatingMicService.isRunning) {
                stopService(Intent(this, FloatingMicService::class.java))
                btnToggleOverlay.text = "Start Floating Mic"
            } else {
                if (!hasMicPermission() || !Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "Grant Microphone and Overlay permissions first", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val serviceIntent = Intent(this, FloatingMicService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }
                btnToggleOverlay.text = "Stop Floating Mic"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun refreshStatus() {
        val micOk = hasMicPermission()
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = ChatAutoSendAccessibilityService.instance != null

        tvStatus.text = "Mic: ${if (micOk) "OK" else "Missing"} | " +
            "Overlay: ${if (overlayOk) "OK" else "Missing"} | " +
            "Accessibility: ${if (accOk) "Enabled" else "Off"}"

        btnToggleOverlay.text = if (FloatingMicService.isRunning) {
            "Stop Floating Mic"
        } else {
            "Start Floating Mic"
        }
    }
}

package com.intercompuente

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS = 1
        private const val REQ_PROJECTION = 2
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pendingStart = false
    private var clientRole = false

    private lateinit var powerBtn: FrameLayout
    private lateinit var powerText: TextView
    private lateinit var powerHint: TextView
    private lateinit var stateDot: View
    private lateinit var stateText: TextView
    private lateinit var errorBox: TextView
    private lateinit var dotBt: View
    private lateinit var dotNet: View
    private lateinit var dotPeer: View
    private lateinit var dotAudio: View
    private lateinit var valBt: TextView
    private lateinit var valNet: TextView
    private lateinit var valPeer: TextView
    private lateinit var valAudio: TextView
    private lateinit var segHost: TextView
    private lateinit var segClient: TextView
    private lateinit var roleHint: TextView
    private lateinit var clientBox: View
    private lateinit var ssidInput: EditText
    private lateinit var passInput: EditText
    private lateinit var peerInput: EditText
    private lateinit var muteSwitch: Switch
    private lateinit var effectSwitch: Switch
    private lateinit var captureSwitch: Switch
    private lateinit var musicStatus: TextView
    private lateinit var advStats: TextView

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    private fun color(id: Int) = getColor(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        powerBtn = findViewById(R.id.powerBtn)
        powerText = findViewById(R.id.powerText)
        powerHint = findViewById(R.id.powerHint)
        stateDot = findViewById(R.id.stateDot)
        stateText = findViewById(R.id.stateText)
        errorBox = findViewById(R.id.errorBox)
        dotBt = findViewById(R.id.dotBt)
        dotNet = findViewById(R.id.dotNet)
        dotPeer = findViewById(R.id.dotPeer)
        dotAudio = findViewById(R.id.dotAudio)
        valBt = findViewById(R.id.valBt)
        valNet = findViewById(R.id.valNet)
        valPeer = findViewById(R.id.valPeer)
        valAudio = findViewById(R.id.valAudio)
        segHost = findViewById(R.id.segHost)
        segClient = findViewById(R.id.segClient)
        roleHint = findViewById(R.id.roleHint)
        clientBox = findViewById(R.id.clientBox)
        ssidInput = findViewById(R.id.ssidInput)
        passInput = findViewById(R.id.passInput)
        peerInput = findViewById(R.id.peerInput)
        muteSwitch = findViewById(R.id.muteSwitch)
        effectSwitch = findViewById(R.id.effectSwitch)
        captureSwitch = findViewById(R.id.captureSwitch)
        musicStatus = findViewById(R.id.musicStatus)
        advStats = findViewById(R.id.advStats)

        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        ssidInput.setText(prefs.getString("ssid", ""))
        passInput.setText(prefs.getString("pass", ""))
        peerInput.setText(prefs.getString("peer", ""))
        setRole(prefs.getBoolean("client", false))

        segHost.setOnClickListener { if (!BridgeState.running) setRole(false) }
        segClient.setOnClickListener { if (!BridgeState.running) setRole(true) }

        setupSlider(R.id.voiceBar, R.id.voiceVal, "gain2", 5) { BridgeState.gain = it }
        setupSlider(R.id.musicBar, R.id.musicVal, "mgain", 2) {
            BridgeState.musicGain = it
            EffectBooster.setGain(it)
        }

        effectSwitch.isChecked = prefs.getBoolean("effect", false)
        effectSwitch.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean("effect", on).apply()
        }
        // la captura necesita confirmación de Android: solo reacciona a toques del usuario
        captureSwitch.setOnClickListener {
            if (BridgeState.running) {
                if (captureSwitch.isChecked) requestProjection(false) else stopMusic()
            }
        }

        val advBox = findViewById<View>(R.id.advBox)
        val advArrow = findViewById<TextView>(R.id.advArrow)
        findViewById<View>(R.id.advHeader).setOnClickListener {
            val show = advBox.visibility != View.VISIBLE
            advBox.visibility = if (show) View.VISIBLE else View.GONE
            advArrow.text = if (show) "▴" else "▾"
        }

        powerBtn.setOnClickListener {
            if (BridgeState.running) stopBridge() else ensurePermissionsThenStart()
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        saveInputs()
        super.onPause()
    }

    // ---------------------------------------------------------------- controles

    private fun setRole(client: Boolean) {
        clientRole = client
        getSharedPreferences("cfg", MODE_PRIVATE).edit().putBoolean("client", client).apply()
        styleSegment(segHost, !client)
        styleSegment(segClient, client)
        clientBox.visibility = if (client) View.VISIBLE else View.GONE
        roleHint.text = if (client) {
            "Escribe el nombre y la contraseña del hotspot del otro teléfono. La app se " +
                "conecta sola y se mantiene en esa red aunque no haya datos ni cobertura. " +
                "La primera vez Android te pedirá confirmar la conexión."
        } else {
            "Activa el hotspot de este teléfono y deja que el otro se conecte. Desactiva el " +
                "apagado automático del hotspot en los ajustes."
        }
    }

    private fun styleSegment(v: TextView, on: Boolean) {
        if (on) {
            v.setBackgroundResource(R.drawable.bg_segment_on)
            v.setTextColor(0xFFFFFFFF.toInt())
        } else {
            v.background = null
            v.setTextColor(color(R.color.text2))
        }
    }

    private fun setupSlider(barId: Int, valId: Int, key: String, def: Int, onGain: (Float) -> Unit) {
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        val bar = findViewById<SeekBar>(barId)
        val label = findViewById<TextView>(valId)
        bar.progress = prefs.getInt(key, def)
        fun update() {
            val g = 1 + bar.progress
            onGain(g.toFloat())
            label.text = "${g}x"
            prefs.edit().putInt(key, bar.progress).apply()
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = update()
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        update()
    }

    private fun saveInputs() {
        getSharedPreferences("cfg", MODE_PRIVATE).edit()
            .putString("ssid", ssidInput.text.toString().trim())
            .putString("pass", passInput.text.toString())
            .putString("peer", peerInput.text.toString().trim())
            .apply()
    }

    // ---------------------------------------------------------------- permisos

    private fun neededPermissions(): List<String> {
        val l = ArrayList<String>()
        l.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) l.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        if (clientRole) {
            // algunos teléfonos necesitan ubicación para buscar el hotspot
            l.add(Manifest.permission.ACCESS_FINE_LOCATION)
            l.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        return l
    }

    private fun ensurePermissionsThenStart() {
        if (clientRole && ssidInput.text.toString().isBlank()) {
            Toast.makeText(this, "Escribe el nombre del hotspot", Toast.LENGTH_LONG).show()
            return
        }
        saveInputs()
        val missing = neededPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) proceedStart() else requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            proceedStart()
        } else {
            Toast.makeText(this, "Se necesita el permiso de micrófono", Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- inicio / paro

    private fun proceedStart() {
        if (captureSwitch.isChecked && Build.VERSION.SDK_INT >= 29) {
            requestProjection(true)
        } else {
            startBridge(0, null)
        }
    }

    /** Android pide confirmar la captura de audio; la app solo toma el audio, no la pantalla. */
    @Suppress("DEPRECATION")
    private fun requestProjection(thenStart: Boolean) {
        pendingStart = thenStart
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
        } catch (e: Exception) {
            captureSwitch.isChecked = false
            Toast.makeText(this, "No se pudo pedir la captura de audio", Toast.LENGTH_LONG).show()
            if (thenStart) startBridge(0, null)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        val ok = resultCode == RESULT_OK && data != null
        if (!ok) {
            captureSwitch.isChecked = false
            Toast.makeText(this, "Sin permiso de captura no hay música", Toast.LENGTH_LONG).show()
        }
        if (pendingStart) {
            startBridge(resultCode, if (ok) data else null)
        } else if (ok && data != null) {
            val i = Intent(this, BridgeService::class.java)
                .putExtra(BridgeService.EXTRA_MP_CODE, resultCode)
                .putExtra(BridgeService.EXTRA_MP_DATA, data)
            startService(i)
        }
        pendingStart = false
    }

    private fun startBridge(mpCode: Int, mpData: Intent?) {
        BridgeState.error = ""
        val i = Intent(this, BridgeService::class.java)
            .putExtra(BridgeService.EXTRA_PEER, peerInput.text.toString().trim())
        if (clientRole) {
            i.putExtra(BridgeService.EXTRA_SSID, ssidInput.text.toString().trim())
            i.putExtra(BridgeService.EXTRA_PASS, passInput.text.toString())
        }
        if (mpData != null) {
            i.putExtra(BridgeService.EXTRA_MP_CODE, mpCode)
            i.putExtra(BridgeService.EXTRA_MP_DATA, mpData)
        }
        startForegroundService(i)
        BridgeState.running = true
        askBatteryExemption()
    }

    private fun stopBridge() {
        stopService(Intent(this, BridgeService::class.java))
        BridgeState.running = false
    }

    private fun stopMusic() {
        startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_MUSIC_OFF))
    }

    /** Pide (una sola vez) que Android no cierre la app ni apague el Wi-Fi para ahorrar batería. */
    private fun askBatteryExemption() {
        try {
            val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName) && !prefs.getBoolean("asked_battery", false)) {
                prefs.edit().putBoolean("asked_battery", true).apply()
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
            }
        } catch (e: Exception) { }
    }

    // ---------------------------------------------------------------- pantalla

    private enum class Level { OK, WARN, BAD, OFF }

    private fun dot(v: View, level: Level) {
        val c = when (level) {
            Level.OK -> color(R.color.ok)
            Level.WARN -> color(R.color.warn)
            Level.BAD -> color(R.color.bad)
            Level.OFF -> color(R.color.text3)
        }
        v.backgroundTintList = ColorStateList.valueOf(c)
    }

    /** Nombre del intercom conectado, o null; y si el Bluetooth está encendido. */
    private fun btState(): Pair<Boolean, String?> {
        var on = true
        try {
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter != null && !adapter.isEnabled) on = false
        } catch (e: Exception) { }
        if (!on) return Pair(false, null)
        val names = LinkedHashSet<String>()
        try {
            val am = getSystemService(AudioManager::class.java)
            for (d in am.getDevices(AudioManager.GET_DEVICES_ALL)) {
                val t = d.type
                val isBt = t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET)
                if (isBt) {
                    val n = d.productName.toString()
                    names.add(if (n.isBlank()) "Dispositivo Bluetooth" else n)
                }
            }
        } catch (e: Exception) { }
        return Pair(true, if (names.isEmpty()) null else names.joinToString(", "))
    }

    private fun refresh() {
        val s = BridgeState
        s.muted = muteSwitch.isChecked
        // el potenciador por sesión de audio solo trabaja mientras el puente está activo
        EffectBooster.enable(effectSwitch.isChecked && s.running)

        // encabezado y botón
        if (s.running) {
            stateText.text = "ACTIVO"
            dot(stateDot, Level.OK)
            powerBtn.setBackgroundResource(R.drawable.bg_power_on)
            powerText.text = "DETENER"
            powerHint.text = "Puente activo · puedes apagar la pantalla"
        } else {
            stateText.text = "DETENIDO"
            dot(stateDot, Level.OFF)
            powerBtn.setBackgroundResource(R.drawable.bg_power_off)
            powerText.text = "INICIAR"
            powerHint.text = "Toca para conectar con el otro teléfono"
        }
        val editable = !s.running
        ssidInput.isEnabled = editable
        passInput.isEnabled = editable
        peerInput.isEnabled = editable
        segHost.alpha = if (editable || !clientRole) 1f else 0.5f
        segClient.alpha = if (editable || clientRole) 1f else 0.5f

        // Bluetooth
        val (btOn, btName) = btState()
        when {
            !btOn -> { valBt.text = "Apagado"; dot(dotBt, Level.BAD) }
            btName == null -> { valBt.text = "Sin intercom"; dot(dotBt, Level.WARN) }
            else -> { valBt.text = btName; dot(dotBt, Level.OK) }
        }

        // red
        if (!s.running) {
            valNet.text = if (clientRole) "Me conecto al hotspot" else "Comparto hotspot"
            dot(dotNet, Level.OFF)
        } else {
            valNet.text = s.wifi.replaceFirstChar { it.uppercase() }
            dot(dotNet, if (s.wifiOk) Level.OK else Level.WARN)
        }

        // otro teléfono
        val now = SystemClock.elapsedRealtime()
        if (!s.running) {
            valPeer.text = "—"
            dot(dotPeer, Level.OFF)
        } else if (s.lastRxMs > 0 && now - s.lastRxMs < 2000) {
            valPeer.text = "Conectado · ${s.peer}"
            dot(dotPeer, Level.OK)
        } else if (s.lastRxMs > 0) {
            valPeer.text = "Sin señal hace ${(now - s.lastRxMs) / 1000} s"
            dot(dotPeer, Level.BAD)
        } else {
            valPeer.text = "Buscando…"
            dot(dotPeer, Level.WARN)
        }

        // audio
        if (!s.running) {
            valAudio.text = "—"
            dot(dotAudio, Level.OFF)
        } else {
            valAudio.text = s.route.replaceFirstChar { it.uppercase() }
            dot(dotAudio, if (s.route.startsWith("Bluetooth")) Level.OK else Level.WARN)
        }

        // música
        musicStatus.text = buildString {
            append("Spotify: ").append(EffectBooster.status())
            append("\nOtros: ")
            if (s.musicOn) {
                append("entra ").append(s.musicIn).append("% · sale ").append(s.musicOut).append('%')
                if (s.musicSilentSec >= 3) append(" · sin audio (la app bloquea la captura o está en pausa)")
            } else {
                append("apagado")
            }
        }

        // error
        if (s.error.isNotEmpty()) {
            errorBox.text = s.error
            errorBox.visibility = View.VISIBLE
        } else {
            errorBox.visibility = View.GONE
        }

        advStats.text = buildString {
            append("Enviados  ").append(s.tx).append('\n')
            append("Recibidos ").append(s.rx).append('\n')
            append("Cola      ").append(s.queued).append('\n')
            append("Mis IPs\n").append(s.myIps)
        }
    }
}

package com.viciuz.tellopilot

import android.annotation.TargetApi
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.input.InputManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PatternMatcher
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : Activity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var videoContainer: FrameLayout
    private lateinit var status: TextView
    private lateinit var hud: HudView
    private lateinit var btnPalm: Button
    private lateinit var btnSpeed: Button
    private lateinit var btnRec: Button

    private lateinit var connectivity: ConnectivityManager
    private val handler = Handler(Looper.getMainLooper())

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var client: TelloClient? = null
    private var decoder: VideoDecoder? = null

    // Bumped on every connect/disconnect so callbacks from an old attempt are ignored.
    private var session = 0
    private var linkUp = false

    // On-screen sticks and gamepad sticks are tracked separately and summed.
    private var leftX = 0f
    private var leftY = 0f
    private var rightX = 0f
    private var rightY = 0f
    private var padLeftX = 0f
    private var padLeftY = 0f
    private var padRightX = 0f
    private var padRightY = 0f

    private var speedPercent = 70
    private var autoLand = true
    private var lastResponse = ""
    private var lastState: TelloState? = null
    @Volatile private var lastFrameAt = 0L

    private var palmLanding = false
    private var palmStartedAt = 0L

    private lateinit var runner: SequenceRunner
    private var sequenceStatus = ""
    private lateinit var flightLog: FlightLog

    @Volatile private var recorder: Mp4Recorder? = null
    private var recStartedAt = 0L

    private var timelapseMs = 0L
    private var timelapseCount = 0

    private var lowWarned = false
    private var autoLanded = false

    private var throwActive = false
    private var throwStartedAt = 0L

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            val device = InputDevice.getDevice(deviceId) ?: return
            if (isGamepad(device)) runOnUiThread {
                toast("Gamepad connected: ${device.name}")
                renderStatus()
            }
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            runOnUiThread {
                padLeftX = 0f
                padLeftY = 0f
                padRightX = 0f
                padRightY = 0f
                pushSticks()
                renderStatus()
            }
        }

        override fun onInputDeviceChanged(deviceId: Int) = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        connectivity = getSystemService(ConnectivityManager::class.java)
        val prefs = getPreferences(Context.MODE_PRIVATE)
        speedPercent = prefs.getInt("speed", 70)
        autoLand = prefs.getBoolean("autoLand", true)

        flightLog = FlightLog(File(filesDir, "flight.txt"))
        runner = SequenceRunner(
            client = { client },
            takePhoto = { runOnUiThread { takePhoto(quiet = true) } },
            setRecording = { on -> runOnUiThread { if (on) startRecording() else stopRecording() } },
            onProgress = { text -> runOnUiThread { sequenceStatus = text; renderStatus() } },
            onDone = { error ->
                runOnUiThread {
                    val name = sequenceStatus.substringBefore(":")
                    sequenceStatus = ""
                    if (error != null) toast(error) else toast("$name finished")
                    renderStatus()
                }
            }
        )

        surfaceView = findViewById(R.id.video)
        videoContainer = findViewById(R.id.videoContainer)
        status = findViewById(R.id.status)
        hud = findViewById(R.id.hud)
        btnPalm = findViewById(R.id.btnPalm)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnRec = findViewById(R.id.btnRec)
        surfaceView.holder.addCallback(this)
        videoContainer.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            fitVideo(r - l, b - t)
        }
        updateSpeedLabel()

        findViewById<Button>(R.id.btnConnect).setOnClickListener { startConnect() }
        findViewById<Button>(R.id.btnTakeoff).setOnClickListener { doTakeoff() }
        findViewById<Button>(R.id.btnLand).setOnClickListener { doLand() }
        findViewById<Button>(R.id.btnThrow).setOnClickListener { throwAndGo() }
        btnPalm.setOnClickListener { togglePalmLanding() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { confirmEmergencyStop() }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener { takePhoto(quiet = false) }
        btnRec.setOnClickListener { toggleRecording() }
        findViewById<Button>(R.id.btnHover).setOnClickListener { doHover() }
        btnSpeed.setOnClickListener { showSpeedDialog() }
        findViewById<Button>(R.id.btnMore).setOnClickListener { showMenu() }

        findViewById<FlipPadView>(R.id.flipPad).onFlip = { code, label ->
            if (client == null) {
                toast("Not connected")
            } else {
                // The text SDK only knows f/b/l/r; diagonals exist only as binary packets.
                val diagonal = mapOf("fl" to 4, "bl" to 5, "rb" to 6, "fr" to 7)[code]
                if (diagonal != null) {
                    client?.flipDiagonal(diagonal)
                    flightLog.command("flip $code")
                } else {
                    sendCmd("flip $code")
                }
                toast("$label flip")
            }
        }
        findViewById<JoystickView>(R.id.leftStick).onMove = { x, y ->
            leftX = x
            leftY = y
            pushSticks()
        }
        findViewById<JoystickView>(R.id.rightStick).onMove = { x, y ->
            rightX = x
            rightY = y
            pushSticks()
        }
    }

    override fun onStart() {
        super.onStart()
        getSystemService(InputManager::class.java).registerInputDeviceListener(deviceListener, handler)
        startConnect()
    }

    override fun onStop() {
        super.onStop()
        getSystemService(InputManager::class.java).unregisterInputDeviceListener(deviceListener)
        stopConnection()
        setStatus("Not connected")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    // ---- Gamepad ----------------------------------------------------------------------

    private fun deadzone(v: Float) = if (abs(v) < 0.12f) 0f else v

    private fun isGamepad(device: InputDevice): Boolean {
        val s = device.sources
        return (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    private fun connectedGamepads(): List<String> =
        InputDevice.getDeviceIds().toList()
            .mapNotNull { id -> InputDevice.getDevice(id) }
            .filter { device -> isGamepad(device) && !device.isVirtual }
            .map { device -> device.name }

    private fun showGamepadDialog() {
        val pads = connectedGamepads()
        val state = if (pads.isEmpty()) "No controller detected." else "Connected: " + pads.joinToString(", ")
        AlertDialog.Builder(this)
            .setTitle("Gamepad / Bluetooth controller")
            .setMessage(
                state + "\n\n" +
                    "1. Put your controller in pairing mode.\n" +
                    "2. Tap Open Bluetooth settings and pair it.\n" +
                    "3. Come back here. The app reconnects to the Tello by itself.\n\n" +
                    "Left stick: throttle and yaw\nRight stick: pitch and roll\n" +
                    "A: take off   B: land   X: photo   Y: hover   R1: record video"
            )
            .setPositiveButton("Open Bluetooth settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val isStick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (isStick && event.action == MotionEvent.ACTION_MOVE) {
            padLeftX = deadzone(event.getAxisValue(MotionEvent.AXIS_X))
            padLeftY = deadzone(-event.getAxisValue(MotionEvent.AXIS_Y))
            var rx = event.getAxisValue(MotionEvent.AXIS_Z)
            var ry = event.getAxisValue(MotionEvent.AXIS_RZ)
            if (abs(rx) < 0.12f && abs(ry) < 0.12f) {
                rx = event.getAxisValue(MotionEvent.AXIS_RX)
                ry = event.getAxisValue(MotionEvent.AXIS_RY)
            }
            padRightX = deadzone(rx)
            padRightY = deadzone(-ry)
            pushSticks()
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    // A: take off, B: land, X: photo, Y: hover, R1: record video.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val handled = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> true.also { if (event.repeatCount == 0) doTakeoff() }
            KeyEvent.KEYCODE_BUTTON_B -> true.also { if (event.repeatCount == 0) doLand() }
            KeyEvent.KEYCODE_BUTTON_X -> true.also { if (event.repeatCount == 0) takePhoto(quiet = false) }
            KeyEvent.KEYCODE_BUTTON_Y -> true.also { if (event.repeatCount == 0) doHover() }
            KeyEvent.KEYCODE_BUTTON_R1 -> true.also { if (event.repeatCount == 0) toggleRecording() }
            else -> false
        }
        return handled || super.onKeyDown(keyCode, event)
    }

    // ---- Connection -------------------------------------------------------------------

    // The Tello Wi-Fi has no internet, so Android would route traffic over mobile data.
    // Requesting the Wi-Fi network explicitly and binding the process to it avoids that.
    // First try the Wi-Fi the phone is already on; if the Tello doesn't answer, ask Android
    // to find and join a TELLO-xxxxxx network itself (Android 10+).
    private fun startConnect() {
        stopConnection()
        val id = ++session
        setStatus("Searching for Tello...")
        requestWifi(id, searchForTello = false)
    }

    private fun stopConnection() {
        session++
        linkUp = false
        cancelAutomation()
        stopRecording()
        stopTimelapse(announce = false)
        flightLog.stop()
        handler.removeCallbacksAndMessages(null)
        client?.stop()
        client = null
        networkCallback?.let {
            try {
                connectivity.unregisterNetworkCallback(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        networkCallback = null
        connectivity.bindProcessToNetwork(null)
        lastState = null
        lastResponse = ""
        hud.update(0, 0)
    }

    private fun requestWifi(id: Int, searchForTello: Boolean) {
        networkCallback?.let {
            try {
                connectivity.unregisterNetworkCallback(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        val builder = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (searchForTello) {
            builder.setNetworkSpecifier(telloSpecifier())
            setStatus("Looking for the Tello Wi-Fi network...\nAccept the Android prompt to join it.")
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread { if (id == session) onNetworkReady(id, network, searchForTello) }
            }

            override fun onLost(network: Network) {
                runOnUiThread {
                    if (id == session && linkUp) {
                        setStatus("Wi-Fi connection lost. Tap Reconnect.")
                    }
                }
            }

            override fun onUnavailable() {
                runOnUiThread { if (id == session) onTelloNotFound(id, searchForTello) }
            }
        }
        networkCallback = callback
        connectivity.requestNetwork(builder.build(), callback, if (searchForTello) 30_000 else 3_000)
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun telloSpecifier(): WifiNetworkSpecifier =
        WifiNetworkSpecifier.Builder()
            .setSsidPattern(PatternMatcher("TELLO", PatternMatcher.PATTERN_PREFIX))
            .build()

    private fun canSearchForTello() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    private fun onTelloNotFound(id: Int, wasSearching: Boolean) {
        if (!wasSearching && canSearchForTello()) {
            requestWifi(id, searchForTello = true)
        } else {
            giveUp("Tello Wi-Fi not found.\nTurn the Tello on, wait for the blinking yellow light, keep Wi-Fi on, then tap Reconnect.")
        }
    }

    private fun giveUp(message: String) {
        client?.stop()
        client = null
        networkCallback?.let {
            try {
                connectivity.unregisterNetworkCallback(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        networkCallback = null
        connectivity.bindProcessToNetwork(null)
        setStatus(message)
    }

    private fun onNetworkReady(id: Int, network: Network, wasSearching: Boolean) {
        if (client != null) return
        connectivity.bindProcessToNetwork(network)
        setStatus("Wi-Fi found, contacting Tello...")
        client = TelloClient(
            network,
            onResponse = { text ->
                lastResponse = text
                runOnUiThread { if (id == session) onLinkUp() }
            },
            onState = { state ->
                lastState = state
                runOnUiThread {
                    if (id == session) {
                        onLinkUp()
                        onTelemetry(state)
                    }
                }
            },
            onVideoFrame = { frame ->
                lastFrameAt = SystemClock.elapsedRealtime()
                decoder?.submit(frame)
                recorder?.onFrame(frame)
            }
        ).also { it.start() }
        pushSticks()

        handler.postDelayed({
            if (id == session && !linkUp) {
                client?.stop()
                client = null
                connectivity.bindProcessToNetwork(null)
                if (!wasSearching && canSearchForTello()) {
                    requestWifi(id, searchForTello = true)
                } else {
                    giveUp("Connected to Wi-Fi but the Tello did not answer.\nCheck it is on and tap Reconnect.")
                }
            }
        }, 5_000)
    }

    private fun onLinkUp() {
        linkUp = true
        if (throwActive && (lastResponse.startsWith("error") || lastResponse.startsWith("unknown"))) {
            toast("The drone refused Throw & Go: $lastResponse")
            endThrowMode()
        }
        renderStatus()
    }

    private fun setStatus(text: String) {
        status.setTextColor(Color.WHITE)
        status.text = text
    }

    private fun renderStatus() {
        val s = lastState
        if (s == null) {
            status.setTextColor(Color.WHITE)
            status.text = "Connected. Waiting for telemetry... $lastResponse"
            return
        }
        status.setTextColor(if (s.battery in 1..20) Color.rgb(255, 138, 128) else Color.WHITE)
        status.text = "Battery ${s.battery}%  Height ${s.height} cm  ToF ${s.tof} cm\n" +
            "Temp ${s.tempHigh}°C  Flight ${s.flightTime}s  Baro ${"%.1f".format(s.baro)} m\n" + statusLine()
    }

    private fun statusLine(): String = when {
        throwActive -> {
            val left = (15_000 - (SystemClock.elapsedRealtime() - throwStartedAt)) / 1000
            val reply = lastResponse.takeIf { it.isNotEmpty() && it != "ok" }?.let { "\n$it" } ?: ""
            "THROW NOW, gently up and forward ($left s)$reply"
        }
        flightLog.recording -> "● Recording your flight (More > Stop)"
        flightLog.replaying -> "Replaying flight (Hover aborts)"
        sequenceStatus.isNotEmpty() -> "$sequenceStatus (Hover aborts)"
        palmLanding -> "Landing in hand: keep your palm flat under the drone"
        timelapseMs > 0 -> "Timelapse: $timelapseCount photos"
        lastResponse.isNotEmpty() && lastResponse != "ok" -> lastResponse
        else -> connectedGamepads().firstOrNull()?.let { "Ready. Gamepad: $it" } ?: "Ready"
    }

    private fun onTelemetry(s: TelloState) {
        hud.update(s.pitch, s.roll)
        renderStatus()
        if (s.battery <= 0) return
        if (s.battery > 25) {
            lowWarned = false
            autoLanded = false
        }
        if (s.battery <= 20 && !lowWarned) {
            lowWarned = true
            toast("Low battery: ${s.battery}%")
        }
        if (s.battery <= 10 && autoLand && !autoLanded && s.height > 0) {
            autoLanded = true
            cancelAutomation()
            client?.send("land")
            toast("Battery critical: landing now")
        }
    }

    // ---- Flight controls --------------------------------------------------------------

    private fun sendCmd(command: String) {
        client?.send(command)
        flightLog.command(command)
    }

    private fun doTakeoff() {
        cancelAutomation()
        sendCmd("takeoff")
    }

    private fun doLand() {
        cancelAutomation()
        sendCmd("land")
    }

    private fun doHover() {
        cancelAutomation()
        client?.setSticks(0, 0, 0, 0)
        client?.send("stop")
        toast("Hover")
    }

    // Aborts anything automatic (palm landing, presets, flight replay). Timelapse and
    // recordings are not flight actions and keep running.
    private fun cancelAutomation() {
        if (palmLanding) finishPalmLanding()
        if (throwActive) endThrowMode()
        runner.cancel()
        flightLog.cancelReplay()
    }

    private fun clamp1(v: Float) = v.coerceIn(-1f, 1f)

    // Mode 2 layout: left = throttle/yaw, right = pitch/roll. Scaled by the speed setting.
    private fun pushSticks() {
        val lx = clamp1(leftX + padLeftX)
        val ly = clamp1(leftY + padLeftY)
        val rx = clamp1(rightX + padRightX)
        val ry = clamp1(rightY + padRightY)
        if (palmLanding || runner.running || flightLog.replaying) {
            val moved = listOf(lx, ly, rx, ry).any { abs(it) > 0.3f }
            if (!moved) return
            cancelAutomation()
        }
        val k = speedPercent / 100f
        val roll = (rx * 100 * k).roundToInt()
        val pitch = (ry * 100 * k).roundToInt()
        val throttle = (ly * 100 * k).roundToInt()
        val yaw = (lx * 100 * k).roundToInt()
        client?.setSticks(roll, pitch, throttle, yaw)
        flightLog.sticks(roll, pitch, throttle, yaw)
    }

    private fun confirmEmergencyStop() {
        AlertDialog.Builder(this)
            .setTitle("Emergency stop")
            .setMessage("This cuts all motors immediately. A flying drone will fall.")
            .setPositiveButton("Cut motors") { _, _ ->
                cancelAutomation()
                client?.send("emergency")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun throwAndGo() {
        if (client == null) {
            toast("Not connected")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Throw & Go")
            .setMessage("Hold the Tello flat and level in your open hand, then tap Start and throw it gently up and forward within 5 seconds.")
            .setPositiveButton("Start") { _, _ -> startThrowMode() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // The drone ignores a throw launch while it keeps receiving stick packets, so stick
    // streaming is paused until it has taken off (or 15 seconds pass).
    private fun startThrowMode() {
        val c = client ?: return
        cancelAutomation()
        lastResponse = ""
        throwActive = true
        throwStartedAt = SystemClock.elapsedRealtime()
        c.rcPaused = true
        c.throwAndGo()
        handler.post(throwTick)
    }

    private val throwTick = object : Runnable {
        override fun run() {
            if (!throwActive) return
            val elapsed = SystemClock.elapsedRealtime() - throwStartedAt
            val airborne = (lastState?.height ?: 0) > 30 && elapsed > 1500
            if (elapsed > 15_000 || airborne) {
                endThrowMode()
                return
            }
            renderStatus()
            handler.postDelayed(this, 250)
        }
    }

    private fun endThrowMode() {
        throwActive = false
        handler.removeCallbacks(throwTick)
        client?.rcPaused = false
        client?.setSticks(0, 0, 0, 0)
        renderStatus()
    }

    // The SDK has no palm-landing command, so descend slowly and issue "land" once the
    // downward sensor reads a surface (the hand) close below.
    private fun togglePalmLanding() {
        if (palmLanding) {
            finishPalmLanding()
            return
        }
        if (client == null) {
            toast("Not connected")
            return
        }
        palmLanding = true
        palmStartedAt = SystemClock.elapsedRealtime()
        btnPalm.setText(R.string.cancel_palm)
        renderStatus()
        handler.post(palmTick)
    }

    private val palmTick = object : Runnable {
        override fun run() {
            if (!palmLanding) return
            val s = lastState
            val distance = s?.let { if (it.tof > 0) min(it.tof, it.height.coerceAtLeast(1)) else it.height }
            val timedOut = SystemClock.elapsedRealtime() - palmStartedAt > 20_000
            if (timedOut || (distance != null && distance <= 25)) {
                client?.send("land")
                finishPalmLanding()
                return
            }
            client?.setSticks(0, 0, -25, 0)
            handler.postDelayed(this, 100)
        }
    }

    private fun finishPalmLanding() {
        palmLanding = false
        handler.removeCallbacks(palmTick)
        client?.setSticks(0, 0, 0, 0)
        btnPalm.setText(R.string.land_hand)
        renderStatus()
    }

    private fun showSpeedDialog() {
        val label = TextView(this).apply {
            text = "Flight speed: $speedPercent%"
            textSize = 16f
        }
        val bar = SeekBar(this).apply {
            max = 90
            progress = speedPercent - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                    speedPercent = value + 10
                    label.text = "Flight speed: $speedPercent%"
                    updateSpeedLabel()
                    pushSticks()
                }

                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 0)
            addView(label)
            addView(bar)
        }
        AlertDialog.Builder(this)
            .setTitle("Flight speed")
            .setView(box)
            .setPositiveButton("Done", null)
            .setOnDismissListener {
                getPreferences(Context.MODE_PRIVATE).edit().putInt("speed", speedPercent).apply()
            }
            .show()
    }

    private fun updateSpeedLabel() {
        btnSpeed.text = "Speed $speedPercent%"
    }

    // ---- More menu: presets, panorama, timelapse, flight record/replay ----------------

    private fun showMenu() {
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        fun add(label: String, action: () -> Unit) {
            labels += label
            actions += action
        }

        add("Gamepad / Bluetooth controller...") { showGamepadDialog() }
        add("360° turn") { runPreset("360° turn", Presets.turn360(), "The drone will spin once in place.") }
        add("Square flight (1 m sides)") {
            runPreset("Square", Presets.square(), "Keep at least 2 x 2 m clear in front of and to one side of the drone.")
        }
        add("Circle path (1 m radius)") {
            runPreset("Circle", Presets.circle(), "Keep at least 2 x 2 m clear around the drone.")
        }
        add("Dronie (back and up, records video)") {
            runPreset("Dronie", Presets.dronie(), "The drone flies 2.5 m backwards and 1.2 m up while recording, then returns. Keep that path clear.")
        }
        add("Panorama (8 photos)") {
            runPreset("Panorama", Presets.panorama(), "The drone turns in 45° steps and takes a photo at each.")
        }
        if (timelapseMs > 0) {
            add("Stop timelapse") { stopTimelapse(announce = true) }
        } else {
            add("Timelapse photos...") { chooseTimelapseInterval() }
        }
        if (flightLog.recording) {
            add("Stop recording my flight") {
                flightLog.stop()
                toast("Flight saved")
                renderStatus()
            }
        } else {
            add("Record my flight") { startFlightRecording() }
        }
        if (flightLog.hasFlight && !flightLog.recording) {
            add("Replay recorded flight") { confirmReplay() }
        }
        add("Auto-land at 10% battery: " + if (autoLand) "ON" else "OFF") {
            autoLand = !autoLand
            getPreferences(Context.MODE_PRIVATE).edit().putBoolean("autoLand", autoLand).apply()
            toast("Auto-land " + if (autoLand) "on" else "off")
        }

        AlertDialog.Builder(this)
            .setTitle("More")
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .show()
    }

    private fun runPreset(name: String, steps: List<Step>, warning: String) {
        if (client == null) {
            toast("Not connected")
            return
        }
        if ((lastState?.height ?: 0) < 30) {
            toast("Take off first")
            return
        }
        if (runner.running || flightLog.replaying) {
            toast("Something is already running. Tap Hover to abort it.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle(name)
            .setMessage("$warning\n\nTap Hover at any time to abort.")
            .setPositiveButton("Start") { _, _ ->
                if (palmLanding) finishPalmLanding()
                sequenceStatus = "$name: starting"
                runner.start(name, steps)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseTimelapseInterval() {
        if (client == null) {
            toast("Not connected")
            return
        }
        val options = arrayOf("Every 2 seconds", "Every 5 seconds", "Every 10 seconds", "Every 30 seconds")
        val millis = longArrayOf(2_000, 5_000, 10_000, 30_000)
        AlertDialog.Builder(this)
            .setTitle("Timelapse")
            .setItems(options) { _, i ->
                timelapseMs = millis[i]
                timelapseCount = 0
                handler.post(timelapseTick)
                renderStatus()
            }
            .show()
    }

    private val timelapseTick = object : Runnable {
        override fun run() {
            if (timelapseMs <= 0) return
            takePhoto(quiet = true)
            timelapseCount++
            renderStatus()
            handler.postDelayed(this, timelapseMs)
        }
    }

    private fun stopTimelapse(announce: Boolean) {
        if (timelapseMs <= 0) return
        timelapseMs = 0
        handler.removeCallbacks(timelapseTick)
        if (announce) toast("Timelapse stopped: $timelapseCount photos saved")
    }

    private fun startFlightRecording() {
        if (client == null) {
            toast("Not connected")
            return
        }
        flightLog.start()
        toast("Recording your flight. Fly, then use More > Stop.")
        renderStatus()
    }

    private fun confirmReplay() {
        if (client == null) {
            toast("Not connected")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Replay flight")
            .setMessage("Put the drone at the same starting spot, facing the same way. It will repeat your takeoff, stick inputs and landing. Tap Hover to abort.")
            .setPositiveButton("Start") { _, _ ->
                val c = client ?: return@setPositiveButton
                flightLog.replay(c) { runOnUiThread { renderStatus() } }
                renderStatus()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- Photos and video recording ---------------------------------------------------

    private fun videoFresh() = SystemClock.elapsedRealtime() - lastFrameAt < 3000

    // The Tello SDK has no photo command, so this saves the current live video frame (960x720).
    private fun takePhoto(quiet: Boolean) {
        if (client == null) {
            if (!quiet) toast("Not connected")
            return
        }
        if (!videoFresh()) {
            if (!quiet) toast("No video yet")
            return
        }
        val bitmap = Bitmap.createBitmap(960, 720, Bitmap.Config.ARGB_8888)
        PixelCopy.request(surfaceView, bitmap, { result ->
            if (result == PixelCopy.SUCCESS) {
                Thread {
                    try {
                        val where = savePhoto(bitmap)
                        if (!quiet) runOnUiThread { toast("Photo saved to $where") }
                    } catch (e: Exception) {
                        runOnUiThread { toast("Could not save photo: ${e.message}") }
                    }
                }.start()
            } else if (!quiet) {
                toast("Could not capture the video frame")
            }
        }, handler)
    }

    private fun timestamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun savePhoto(bitmap: Bitmap): String {
        val name = "Tello_${timestamp()}_${System.nanoTime() % 1000}.jpg"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TelloPilot")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            return "Pictures/TelloPilot"
        }
        val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "TelloPilot").apply { mkdirs() }
        FileOutputStream(File(dir, name)).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return dir.absolutePath
    }

    private fun toggleRecording() {
        if (recorder != null) stopRecording() else startRecording()
    }

    private fun startRecording() {
        if (recorder != null) return
        if (client == null || !videoFresh()) {
            toast("No video yet")
            return
        }
        try {
            recorder = createRecorder()
        } catch (e: Exception) {
            toast("Could not start recording: ${e.message}")
            return
        }
        recStartedAt = SystemClock.elapsedRealtime()
        handler.post(recTick)
    }

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        handler.removeCallbacks(recTick)
        btnRec.setText(R.string.rec)
        Thread {
            r.stop()
            runOnUiThread { toast("Video saved to Movies/TelloPilot") }
        }.start()
    }

    private val recTick = object : Runnable {
        override fun run() {
            if (recorder == null) return
            val s = (SystemClock.elapsedRealtime() - recStartedAt) / 1000
            btnRec.text = "■ %d:%02d".format(s / 60, s % 60)
            handler.postDelayed(this, 1000)
        }
    }

    private fun createRecorder(): Mp4Recorder {
        val name = "Tello_${timestamp()}.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/TelloPilot")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            val pfd = contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Cannot open output file")
            return Mp4Recorder(pfd) { hadVideo ->
                if (hadVideo) {
                    val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(uri, done, null, null)
                } else {
                    contentResolver.delete(uri, null, null)
                }
            }
        }
        val dir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "TelloPilot").apply { mkdirs() }
        val file = File(dir, name)
        val pfd = ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
        )
        return Mp4Recorder(pfd) { hadVideo -> if (!hadVideo) file.delete() }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // ---- Video ------------------------------------------------------------------------

    // Keep the 4:3 video undistorted, letterboxed inside the container.
    private fun fitVideo(w: Int, h: Int) {
        if (w == 0 || h == 0) return
        val scale = min(w / 4f, h / 3f)
        surfaceView.layoutParams = FrameLayout.LayoutParams((scale * 4).toInt(), (scale * 3).toInt(), Gravity.CENTER)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        decoder = VideoDecoder(holder.surface).also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        decoder?.stop()
        decoder = null
    }
}

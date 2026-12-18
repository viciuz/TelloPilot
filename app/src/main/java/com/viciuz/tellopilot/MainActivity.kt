package com.viciuz.tellopilot

import android.annotation.TargetApi
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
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
import android.os.PatternMatcher
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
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
    private lateinit var btnPalm: Button
    private lateinit var btnSpeed: Button

    private lateinit var connectivity: ConnectivityManager
    private val handler = Handler(Looper.getMainLooper())

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var client: TelloClient? = null
    private var decoder: VideoDecoder? = null

    // Bumped on every connect/disconnect so callbacks from an old attempt are ignored.
    private var session = 0
    private var linkUp = false

    private var leftX = 0f
    private var leftY = 0f
    private var rightX = 0f
    private var rightY = 0f
    private var speedPercent = 70
    private var lastResponse = ""
    private var lastState: TelloState? = null

    private var palmLanding = false
    private var palmStartedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        connectivity = getSystemService(ConnectivityManager::class.java)
        speedPercent = getPreferences(Context.MODE_PRIVATE).getInt("speed", 70)

        surfaceView = findViewById(R.id.video)
        videoContainer = findViewById(R.id.videoContainer)
        status = findViewById(R.id.status)
        btnPalm = findViewById(R.id.btnPalm)
        btnSpeed = findViewById(R.id.btnSpeed)
        surfaceView.holder.addCallback(this)
        videoContainer.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            fitVideo(r - l, b - t)
        }
        updateSpeedLabel()

        findViewById<Button>(R.id.btnConnect).setOnClickListener { startConnect() }
        findViewById<Button>(R.id.btnTakeoff).setOnClickListener {
            cancelPalmLanding()
            client?.send("takeoff")
        }
        findViewById<Button>(R.id.btnLand).setOnClickListener {
            cancelPalmLanding()
            client?.send("land")
        }
        findViewById<Button>(R.id.btnThrow).setOnClickListener { throwAndGo() }
        btnPalm.setOnClickListener { togglePalmLanding() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { confirmEmergencyStop() }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener { takePhoto() }
        btnSpeed.setOnClickListener { showSpeedDialog() }

        findViewById<FlipPadView>(R.id.flipPad).onFlip = { code, label ->
            if (client == null) {
                toast("Not connected")
            } else {
                client?.send("flip $code")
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
        startConnect()
    }

    override fun onStop() {
        super.onStop()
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
        cancelPalmLanding()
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
                runOnUiThread { if (id == session) onLinkUp() }
            },
            onVideoFrame = { frame -> decoder?.submit(frame) }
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
        renderStatus()
    }

    private fun setStatus(text: String) {
        status.text = text
    }

    private fun renderStatus() {
        val s = lastState
        status.text = if (s != null) {
            "Battery ${s.battery}%  Height ${s.height} cm  Temp ${s.tempHigh}°C\n${statusLine()}"
        } else {
            "Connected. Waiting for telemetry... $lastResponse"
        }
    }

    private fun statusLine(): String = when {
        palmLanding -> "Landing in hand: keep your palm flat under the drone"
        lastResponse.isNotEmpty() && lastResponse != "ok" -> lastResponse
        else -> "Ready"
    }

    // ---- Flight controls --------------------------------------------------------------

    // Mode 2 layout: left = throttle/yaw, right = pitch/roll. Scaled by the speed setting.
    private fun pushSticks() {
        if (palmLanding) {
            val moved = listOf(leftX, leftY, rightX, rightY).any { abs(it) > 0.3f }
            if (!moved) return
            cancelPalmLanding()
        }
        val k = speedPercent / 100f
        client?.setSticks(
            roll = (rightX * 100 * k).roundToInt(),
            pitch = (rightY * 100 * k).roundToInt(),
            throttle = (leftY * 100 * k).roundToInt(),
            yaw = (leftX * 100 * k).roundToInt()
        )
    }

    private fun confirmEmergencyStop() {
        AlertDialog.Builder(this)
            .setTitle("Emergency stop")
            .setMessage("This cuts all motors immediately. A flying drone will fall.")
            .setPositiveButton("Cut motors") { _, _ ->
                cancelPalmLanding()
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
            .setMessage("Hold the Tello flat in your hand. After you tap Start, throw it gently within 5 seconds.")
            .setPositiveButton("Start") { _, _ -> client?.send("throwfly") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // The SDK has no palm-landing command, so descend slowly and issue "land" once the
    // downward sensor reads a surface (the hand) close below.
    private fun togglePalmLanding() {
        if (palmLanding) {
            cancelPalmLanding()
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

    private fun cancelPalmLanding() {
        if (!palmLanding) return
        finishPalmLanding()
        pushSticks()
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

    // ---- Photos -----------------------------------------------------------------------

    // The Tello SDK has no photo command, so this saves the current live video frame (960x720).
    private fun takePhoto() {
        if (client == null) {
            toast("Not connected")
            return
        }
        val bitmap = Bitmap.createBitmap(960, 720, Bitmap.Config.ARGB_8888)
        PixelCopy.request(surfaceView, bitmap, { result ->
            if (result == PixelCopy.SUCCESS) {
                Thread {
                    try {
                        val where = savePhoto(bitmap)
                        runOnUiThread { toast("Photo saved to $where") }
                    } catch (e: Exception) {
                        runOnUiThread { toast("Could not save photo: ${e.message}") }
                    }
                }.start()
            } else {
                toast("Could not capture the video frame")
            }
        }, handler)
    }

    private fun savePhoto(bitmap: Bitmap): String {
        val name = "Tello_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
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

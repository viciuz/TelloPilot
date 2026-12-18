package com.viciuz.tellopilot

import android.app.Activity
import android.app.AlertDialog
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : Activity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var videoContainer: FrameLayout
    private lateinit var status: TextView
    private lateinit var btnConnect: Button

    private lateinit var connectivity: ConnectivityManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var client: TelloClient? = null
    private var decoder: VideoDecoder? = null

    private var leftX = 0f
    private var leftY = 0f
    private var rightX = 0f
    private var rightY = 0f
    private var lastResponse = ""
    private var lastState: TelloState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        connectivity = getSystemService(ConnectivityManager::class.java)

        surfaceView = findViewById(R.id.video)
        videoContainer = findViewById(R.id.videoContainer)
        status = findViewById(R.id.status)
        btnConnect = findViewById(R.id.btnConnect)
        surfaceView.holder.addCallback(this)
        videoContainer.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            fitVideo(r - l, b - t)
        }

        btnConnect.setOnClickListener {
            if (client == null && networkCallback == null) connect() else disconnect()
        }
        findViewById<Button>(R.id.btnTakeoff).setOnClickListener { client?.send("takeoff") }
        findViewById<Button>(R.id.btnLand).setOnClickListener { client?.send("land") }
        findViewById<Button>(R.id.btnStop).setOnClickListener { client?.send("emergency") }
        findViewById<Button>(R.id.btnFlip).setOnClickListener { showFlipMenu() }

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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onStop() {
        super.onStop()
        disconnect()
    }

    // Mode 2 layout: left = throttle/yaw, right = pitch/roll.
    private fun pushSticks() {
        client?.setSticks(
            roll = (rightX * 100).roundToInt(),
            pitch = (rightY * 100).roundToInt(),
            throttle = (leftY * 100).roundToInt(),
            yaw = (leftX * 100).roundToInt()
        )
    }

    // The Tello Wi-Fi has no internet, so Android would route traffic over mobile data.
    // Requesting the Wi-Fi network explicitly and binding the process to it avoids that.
    private fun connect() {
        status.text = "Looking for Tello Wi-Fi... (join the TELLO-XXXXXX network first)"
        btnConnect.setText(R.string.disconnect)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread { onNetworkReady(network) }
            }

            override fun onLost(network: Network) {
                runOnUiThread { status.text = "Wi-Fi lost" }
            }

            override fun onUnavailable() {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "No Wi-Fi network found", Toast.LENGTH_LONG).show()
                    disconnect()
                }
            }
        }
        networkCallback = callback
        connectivity.requestNetwork(request, callback, 10_000)
    }

    private fun onNetworkReady(network: Network) {
        if (client != null) return
        connectivity.bindProcessToNetwork(network)
        client = TelloClient(
            network,
            onResponse = { text ->
                lastResponse = text
                runOnUiThread { renderStatus() }
            },
            onState = { state ->
                lastState = state
                runOnUiThread { renderStatus() }
            },
            onVideoFrame = { frame -> decoder?.submit(frame) }
        ).also { it.start() }
        status.text = "Connecting to Tello..."
    }

    private fun disconnect() {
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
        status.text = "Not connected"
        btnConnect.setText(R.string.connect)
    }

    private fun renderStatus() {
        val s = lastState
        status.text = if (s != null) {
            "Battery ${s.battery}%  Height ${s.height} cm  Temp ${s.tempHigh}°C  Flight ${s.flightTime}s\n$lastResponse"
        } else {
            "Connecting to Tello... $lastResponse"
        }
    }

    private fun showFlipMenu() {
        val options = arrayOf("Forward", "Back", "Left", "Right")
        val codes = arrayOf("f", "b", "l", "r")
        AlertDialog.Builder(this)
            .setTitle("Flip (needs battery above 50%)")
            .setItems(options) { _, i -> client?.send("flip ${codes[i]}") }
            .show()
    }

    // Keep the 4:3 video undistorted, letterboxed inside the container.
    private fun fitVideo(w: Int, h: Int) {
        if (w == 0 || h == 0) return
        val scale = min(w / 4f, h / 3f)
        surfaceView.layoutParams = FrameLayout.LayoutParams((scale * 4).toInt(), (scale * 3).toInt(), android.view.Gravity.CENTER)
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

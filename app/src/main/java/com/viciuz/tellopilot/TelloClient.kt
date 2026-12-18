package com.viciuz.tellopilot

import android.net.Network
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

data class TelloState(val battery: Int, val height: Int, val tempHigh: Int, val flightTime: Int)

/**
 * Tello UDP protocol: commands on 192.168.10.1:8889, state on local 8890,
 * H.264 video on local 11111.
 */
class TelloClient(
    private val network: Network?,
    private val onResponse: (String) -> Unit,
    private val onState: (TelloState) -> Unit,
    private val onVideoFrame: (ByteArray) -> Unit
) {
    @Volatile private var running = false
    @Volatile private var commandAcked = false
    private val threads = mutableListOf<Thread>()
    private var cmdSocket: DatagramSocket? = null
    private var stateSocket: DatagramSocket? = null
    private var videoSocket: DatagramSocket? = null
    private val tello = InetAddress.getByName("192.168.10.1")

    @Volatile private var roll = 0
    @Volatile private var pitch = 0
    @Volatile private var throttle = 0
    @Volatile private var yaw = 0

    fun setSticks(roll: Int, pitch: Int, throttle: Int, yaw: Int) {
        this.roll = roll
        this.pitch = pitch
        this.throttle = throttle
        this.yaw = yaw
    }

    fun start() {
        if (running) return
        running = true
        cmdSocket = open(null)
        stateSocket = open(8890)
        videoSocket = open(11111)
        spawn("tello-cmd-rx", ::commandReceiver)
        spawn("tello-state-rx", ::stateReceiver)
        spawn("tello-video-rx", ::videoReceiver)
        spawn("tello-rc", ::controlLoop)
    }

    fun stop() {
        running = false
        listOf(cmdSocket, stateSocket, videoSocket).forEach { it?.close() }
        threads.forEach { it.interrupt() }
        threads.clear()
    }

    fun send(command: String) {
        Thread {
            try {
                transmit(command)
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun open(port: Int?): DatagramSocket {
        val socket = DatagramSocket(null)
        socket.reuseAddress = true
        network?.bindSocket(socket)
        socket.bind(if (port != null) InetSocketAddress(port) else InetSocketAddress(0))
        socket.soTimeout = 1000
        return socket
    }

    private fun spawn(name: String, body: () -> Unit) {
        threads += Thread(body, name).also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun transmit(command: String) {
        val data = command.toByteArray()
        cmdSocket?.send(DatagramPacket(data, data.size, tello, 8889))
    }

    private fun commandReceiver() {
        val buf = ByteArray(1024)
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                cmdSocket?.receive(packet) ?: return
                val text = String(packet.data, 0, packet.length).trim()
                if (!commandAcked && text == "ok") {
                    commandAcked = true
                    send("streamon")
                }
                onResponse(text)
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (running) Thread.sleep(100)
            }
        }
    }

    private fun stateReceiver() {
        val buf = ByteArray(1024)
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                stateSocket?.receive(packet) ?: return
                val fields = String(packet.data, 0, packet.length).trim()
                    .split(';')
                    .mapNotNull { f -> f.split(':').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
                    .toMap()
                onState(
                    TelloState(
                        battery = fields["bat"]?.toIntOrNull() ?: 0,
                        height = fields["h"]?.toIntOrNull() ?: 0,
                        tempHigh = fields["temph"]?.toIntOrNull() ?: 0,
                        flightTime = fields["time"]?.toIntOrNull() ?: 0
                    )
                )
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (running) Thread.sleep(100)
            }
        }
    }

    // A frame ends on the first packet shorter than the 1460-byte payload size.
    private fun videoReceiver() {
        val buf = ByteArray(4096)
        val frame = ByteArrayOutputStream()
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                videoSocket?.receive(packet) ?: return
                frame.write(packet.data, 0, packet.length)
                if (packet.length < 1460) {
                    onVideoFrame(frame.toByteArray())
                    frame.reset()
                } else if (frame.size() > 2_000_000) {
                    frame.reset()
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (running) Thread.sleep(100)
            }
        }
    }

    // Sends "command" until the drone acknowledges, then streams stick input at 20 Hz.
    // This also acts as the keep-alive that stops the Tello landing after 15 s of silence.
    private fun controlLoop() {
        while (running) {
            try {
                if (!commandAcked) {
                    transmit("command")
                    Thread.sleep(500)
                } else {
                    transmit("rc $roll $pitch $throttle $yaw")
                    Thread.sleep(50)
                }
            } catch (_: InterruptedException) {
                return
            } catch (_: Exception) {
                if (running) Thread.sleep(200)
            }
        }
    }
}

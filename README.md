# TelloPilot

An open-source Android controller for the DJI/Ryze Tello, written from the public Tello UDP protocol. It has live video, virtual joysticks, takeoff, land, flips, an emergency stop and a battery and height readout.

## Why the stock app fails on recent Samsung phones

The Tello Wi-Fi has no internet. Android and Samsung's *Auto switch to mobile data* then send app traffic over cellular, so the drone is unreachable. TelloPilot requests the Wi-Fi network and binds the whole process to it, so commands and video go to the drone.

## Use

1. Power on the Tello and join its `TELLO-XXXXXX` Wi-Fi network. Accept the "no internet, stay connected?" prompt.
2. Open TelloPilot and tap **Connect**.
3. Left stick: throttle (up and down) and yaw (left and right). Right stick: pitch (forward and back) and roll (left and right).
4. **STOP** cuts the motors immediately. Use it only in an emergency.

If the video stays black, turn off Settings > Connections > Wi-Fi > Intelligent Wi-Fi / Auto switch to mobile data. The Tello also needs a few seconds after boot.

## Build

CI builds the APK on every push (Actions > latest run > Artifacts). To build locally you need JDK 17, the Android SDK and Gradle 8.10:

```
gradle assembleDebug
```

Pushing a tag such as `v1.0.0` publishes the debug-signed APK as a GitHub Release.

## Protocol

| Purpose | Address |
| --- | --- |
| Commands (`command`, `takeoff`, `rc a b c d`, ...) | UDP to 192.168.10.1:8889 |
| Telemetry | UDP on local port 8890 |
| H.264 video (after `streamon`) | UDP on local port 11111 |

Not affiliated with DJI or Ryze Tech. Fly responsibly and follow local drone regulations.

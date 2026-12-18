# TelloPilot

An open-source Android controller for the DJI/Ryze Tello, written from the public Tello UDP protocol.

## Features

- **Auto-connect.** On launch it looks for the Tello Wi-Fi. If the phone isn't already on it, Android's own prompt offers the nearby `TELLO-XXXXXX` network (Android 10+). If none is visible, the app says so. **Reconnect** retries.
- Live video, two virtual joysticks (left: throttle and yaw, right: pitch and roll), telemetry readout.
- **Flight speed.** The **Speed** button sets stick sensitivity from 10 to 100%. It is remembered between sessions.
- **Flips in 8 directions.** Swipe in the centre of the screen. The swipe direction picks the flip: up is forward, down is back, left, right and the four diagonals. Diagonal flips (`fl`, `fr`, `bl`, `rb`) are SDK 2.0 commands. If your drone answers `error`, it only supports the four basic flips.
- **Throw & Go** (`throwfly`): hold the drone flat, tap Start, throw within 5 seconds.
- **Land in hand.** The drone descends slowly and lands when its downward sensor sees your palm close below. Move a stick or tap again to cancel. The SDK has no palm-landing command, so this is emulated.
- **Photo.** Saves the current video frame (960x720) to `Pictures/TelloPilot`. The SDK has no photo command, so photos are video-frame quality, not the 5 MP camera.
- **STOP** (emergency motor cut) asks for confirmation first.

## Why the stock app fails on recent Samsung phones

The Tello Wi-Fi has no internet. Android and Samsung's *Auto switch to mobile data* then send app traffic over cellular, so the drone is unreachable. TelloPilot requests the Wi-Fi network and binds the whole process to it, so commands and video go to the drone.

## Use

1. Power on the Tello and wait for the blinking yellow light.
2. Open TelloPilot. It connects by itself. If Android asks to join the `TELLO-XXXXXX` network, accept.
3. Left stick: throttle (up and down) and yaw (left and right). Right stick: pitch (forward and back) and roll (left and right).
4. **STOP** cuts the motors after you confirm. Use it only in an emergency.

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

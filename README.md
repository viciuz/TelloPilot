# TelloPilot

An open-source Android controller for the DJI/Ryze Tello, written from the public Tello UDP protocol.

## Features

- **Auto-connect.** On launch it looks for the Tello Wi-Fi. If the phone isn't already on it, Android's own prompt offers the nearby `TELLO-XXXXXX` network (Android 10+). If none is visible, the app says so. **Reconnect** retries.
- Live video, two virtual joysticks (left: throttle and yaw, right: pitch and roll), telemetry readout.
- **Flight speed.** The **Speed** button sets stick sensitivity from 10 to 100%. It is remembered between sessions.
- **Flips in 8 directions.** Swipe in the centre of the screen. The swipe direction picks the flip: up is forward, down is back, left, right and the four diagonals. The four basic flips use the text SDK. The diagonals use the Tello's binary protocol, because the text SDK on a standard Tello doesn't have them.
- **Throw & Go.** The text SDK has no such command on a standard Tello (`throwfly` returns `unknown command`), so the app sends the binary packet the official app uses. Hold the drone flat, tap Start, throw within 5 seconds.
- **Land in hand.** The drone descends slowly and lands when its downward sensor sees your palm close below. Move a stick or tap again to cancel. The SDK has no palm-landing command, so this is emulated.
- **Photo.** Saves the current video frame (960x720) to `Pictures/TelloPilot`. The SDK has no photo command, so photos are video-frame quality, not the 5 MP camera.
- **STOP** (emergency motor cut) asks for confirmation first.
- **Video recording.** **Rec** saves the live stream to `Movies/TelloPilot` as MP4. The stream is not re-encoded, so it stays 960x720.
- **Hover** sends the SDK `stop` command: the drone brakes and holds position. It also aborts any running preset, panorama or flight replay.
- **Low-battery protection.** A warning at 20%. At 10% the drone lands by itself while flying (switch it off in **More**).
- **Gamepad.** Bluetooth controllers work: left stick throttle and yaw, right stick pitch and roll, A take off, B land, X photo, Y hover, R1 record video.
- **Telemetry HUD.** Battery, height, ToF distance, temperature, flight time, barometer and an artificial horizon (pitch and roll).
- **More menu:**
  - 360° turn, square flight, circle path (two `curve` arcs), dronie (back and up while recording).
  - Panorama (8 photos in 45° steps) and timelapse photos (every 2 to 30 seconds).
  - Flight record and replay: records your takeoff, sticks and landing, then repeats them.
  - Presets need space and a drone that is already flying. Tap **Hover** to abort.
  - Moving a stick (or gamepad stick) also aborts a preset, palm landing or replay.

## Why the stock app fails on recent Samsung phones

The Tello Wi-Fi has no internet. Android and Samsung's *Auto switch to mobile data* then send app traffic over cellular, so the drone is unreachable. TelloPilot requests the Wi-Fi network and binds the whole process to it, so commands and video go to the drone.

## Use

1. Power on the Tello and wait for the blinking yellow light.
2. Open TelloPilot. It connects by itself. If Android asks to join the `TELLO-XXXXXX` network, accept.
3. Left stick: throttle (up and down) and yaw (left and right). Right stick: pitch (forward and back) and roll (left and right).
4. **STOP** cuts the motors after you confirm. Use it only in an emergency.

If the video stays black, turn off Settings > Connections > Wi-Fi > Intelligent Wi-Fi / Auto switch to mobile data. The Tello also needs a few seconds after boot.

## Build

Every build is signed with the same key (`app/tellopilot.jks`), so a new APK installs over the old one. Builds before v1.4.1 used a random key per build: uninstall such a version once before installing v1.4.1 or newer.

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

# twsens — head direction sensor

A camera tool that watches your head and says where it is pointing:
**LEFT**, **RIGHT**, **UP**, **DOWN**, **CENTER** (plus the four diagonals).

Everything runs in the browser. No server, no account, no upload — the video
never leaves your device.

## Run it

1. Open `index.html` in Chrome or Edge (double-click works).
2. Press **Start camera** and allow the camera.
3. First run downloads the face model (~4 MB) from a CDN, so it needs internet
   once; after that the browser caches it.

If the camera is blocked when the file is opened directly, serve the folder:

```
python3 -m http.server 8000
# then open http://localhost:8000
```

## What it shows

| Field | Meaning |
|---|---|
| Big label | Current direction: `LEFT`, `RIGHT`, `UP`, `DOWN`, `CENTER`, `UP-LEFT`, … |
| Yaw | Head turned left (+) / right (−), in degrees |
| Pitch | Head up (+) / down (−), in degrees |
| Roll | Tilt of the eye line, display only |
| FPS / Infer ms | Frames processed per second and time spent per frame |
| Face | Whether a face is currently detected |

**Set center (calibrate)** makes your current pose the new zero — useful if you
sit at an angle to the camera.

## How it works

- **Detection** — MediaPipe `FaceLandmarker` (Tasks Vision) runs on every webcam
  frame and gives 478 face landmarks with 3D depth.
- **Yaw** — the face-forward vector (nose tip minus the middle of the two cheeks)
  is compared with the camera axis: `atan2(vx, -vz)`.
- **Pitch** — the forehead → chin vector: looking up brings the chin closer to
  the camera (smaller z), so `atan2(-dz, |dx,dy|)` grows.
- **Smoothing** — adaptive exponential moving average: 1° of noise is damped, a
  large jump is followed in one frame, so a quick head flick is not delayed.
- **Direction** — per-axis hysteresis: an axis has to cross `enterDeg` (default
  14°) to claim a direction and has to fall below `exitDeg` (7°) to let go, so
  the label does not flicker at the threshold.
- **Stability** — a new direction must hold for `minHoldMs` (default 40 ms)
  before it is emitted. Set it to 0 for the fastest possible reaction.

At 30 fps one frame is 33 ms, so a direction change is reported within a couple
of frames of the head crossing the threshold. On a typical laptop the model
takes about 10–30 ms per frame; the FPS and Infer ms readouts show the real
numbers on your machine.

## Settings (on the page)

| Control | Default | Effect |
|---|---|---|
| Turn threshold | 14° | Degrees of yaw/pitch needed before a direction counts |
| Smoothing | 0.55 | Higher reacts faster, lower is steadier |
| Stability | 40 ms | How long a new direction must hold before it is emitted |
| Invert left / right | off | Swap LEFT and RIGHT if your camera reads them backwards |
| Invert up / down | off | Swap UP and DOWN |
| Draw face outline | on | Face oval and nose dot on the video |

## Use it from your own script

```js
// every direction change
window.twsens.onDirectionChange(function (e) {
  console.log(e.direction, e.yaw, e.pitch, e.t);
});

// or as a window event
window.addEventListener('headpose', function (e) {
  console.log(e.detail.direction);
});

// live state, read any time
window.twsens.state;   // { direction, yaw, pitch, roll, face, fps, inferMs, t }

// change settings from code
window.twsens.setConfig({ enterDeg: 10, minHoldMs: 0, smoothAlpha: 0.7 });
window.twsens.calibrate();
window.twsens.start();   // returns a Promise
window.twsens.stop();
```

The `headpose` event fires only when the direction changes, so it is cheap to
subscribe to.

## Files

| File | What it is |
|---|---|
| `index.html` | Page structure |
| `style.css` | Styling |
| `pose.js` | Angle maths and the direction state machine (no DOM) |
| `app.js` | Camera loop, MediaPipe loading, UI, `window.twsens` API |
| `test/pose.test.js` | Node test for the maths and the state machine |

## Test

```
node test/pose.test.js
```

## Notes

- Works best in even light, facing the camera, one face in frame.
- Needs a recent Chrome, Edge, Firefox or Safari (WebGL/WASM).
- On a phone the page works too (front camera), but the model is heavier to
  download on mobile data.
- The first run of the model is slower while it warms up.

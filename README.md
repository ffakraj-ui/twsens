# twsens — head direction sensor + head-dodge game

A camera tool that watches your head and says where it is pointing:
**LEFT**, **RIGHT**, **UP**, **DOWN** — and **CENTER** when your head is straight.

Everything runs in the browser. No server, no account, no upload — the video
never leaves your device. No settings to fiddle with.

## Run it

1. Open `index.html` in Chrome or Edge (double-click works).
2. Press **Start camera** and allow the camera.
3. Look straight at the camera for 3 seconds — that pose becomes your CENTER.
4. Move your head: the label changes to LEFT / RIGHT / UP / DOWN as soon as
   your head crosses the threshold.

The first run downloads the face model (~4 MB) from a CDN, so it needs internet
once; after that the browser caches it.

If the camera is blocked when the file is opened directly, serve the folder:

```
python3 -m http.server 8000
# then open http://localhost:8000
```

On a phone (Termux): `pkg install python`, then `python -m http.server 8000`
and open `http://localhost:8000` in Chrome.

## What it shows

| Field | Meaning |
|---|---|
| Big label | Current direction: `LEFT`, `RIGHT`, `UP`, `DOWN`, or `CENTER` when straight (`WAIT` for the 3 seconds while centring) |
| Yaw | Head turned left (+) / right (−), in degrees |
| Pitch | Head up (+) / down (−), in degrees |
| Roll | Tilt of the eye line, display only |
| FPS / Infer ms | Frames processed per second and time spent per frame |
| Face | Whether a face is currently detected |

## Centre is automatic

After **Start camera** the app watches you for 3 seconds, averages the pose it
sees, and makes that the zero point. Nothing to press, nothing to reset — if
you want a new centre, press **Stop camera** and **Start camera** again.

## How it works

- **Detection** — MediaPipe `FaceLandmarker` (Tasks Vision) runs on every webcam
  frame and gives 478 face landmarks with 3D depth.
- **Yaw** — the face-forward vector (nose tip minus the middle of the two cheeks)
  is compared with the camera axis: `atan2(vx, -vz)`.
- **Pitch** — the forehead → chin vector: looking up brings the chin closer to
  the camera (smaller z), so `atan2(-dz, |dx,dy|)` grows.
- **Smoothing** — adaptive exponential moving average (weight 0.8): small noise
  is damped, a big jump is followed in the same frame.
- **Direction** — only four: LEFT, RIGHT, UP, DOWN (no diagonals). Per-axis
  hysteresis: an axis has to cross 12° to claim a direction and has to fall
  below 6° to let go, so the label does not flicker. If both axes are over the
  threshold at once, the stronger angle wins.
- **No stability delay** — a new direction is emitted on the very frame the
  threshold is crossed (minHoldMs = 0).

At 30 fps one frame is 33 ms, so a change is reported within one frame of the
head crossing the threshold. On a typical laptop the model takes about 10–30 ms
per frame; the FPS and Infer ms readouts show the real numbers on your machine.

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
window.twsens.state;   // { direction, yaw, pitch, roll, face, fps, inferMs, t, calibrating, calibrated }

// tuning from code (there is no settings UI)
window.twsens.setConfig({ enterDeg: 10, smoothAlpha: 0.9, invertYaw: true });
window.twsens.calibrate();   // make the current pose CENTER
window.twsens.start();       // returns a Promise
window.twsens.stop();
```

The `headpose` event fires only when the direction changes, so it is cheap to
subscribe to.

## The game — `game.html`

A neon corridor, 100 red walls coming at you. Each wall has one gap: lean left,
lean right, stay centre, or lift your head up to jump through the bottom gap.

- **Start game** → camera + 3 s to centre your head → 3-2-1 → walls start.
- **Level 1** (walls 1–20) *DODGE WITH YOUR REAL HEAD* · **Level 2** (21–50)
  *FASTER!* (cyan corridor) · **Level 3** (51–80) *THE GAP MOVES!* (purple
  corridor; the gap slides to a random other spot when the wall is 5.6 units
  away) · **FINAL 20** (81–100) *SUPER FAST!*
- HUD: `WALL n OF 100`, `HITS n`, a progress bar, `PASSED n / 100`, dots for
  the walls of the current level, a `YOU` bar showing where your head is, the
  persistent level title, and a `LEAN LEFT / LEAN RIGHT / STAY CENTER / JUMP`
  hint with a big arrow and a timing bar (full = the moment of truth).
- End screen: *HOW MANY WALLS HIT YOU? N / 100* with the three tiers
  (0 UNTOUCHABLE · 1–9 FAST REFLEXES · 10+ TRY AGAIN).
- The result screen shows how many of the 20 walls you dodged and how many hit
  you. **Play again** restarts without redoing the 3 s centre.

Head input: the nose tip's position relative to the calibrated centre —
sideways shift = lean (right/left), upward shift = jump. Thresholds are 3.5%
of the frame width / height (`LEAN_TH`, `JUMP_TH` in `game.js`). Head
detection runs ~12 times a second so the drawing stays at 60 fps. Sounds are
synthesised with the Web Audio API (no audio files).

## Files

| File | What it is |
|---|---|
| `index.html` | Page structure |
| `style.css` | Styling |
| `pose.js` | Angle maths and the direction state machine (no DOM) |
| `app.js` | Camera loop, MediaPipe loading, UI, `window.twsens` API |
| `game.html`, `game.css`, `game.js` | The dodge-the-walls game |
| `test/pose.test.js` | Node test for the maths and the state machine |

## Test

```
node test/pose.test.js
```

## Notes

- Works best in even light, facing the camera, one face in frame.
- Needs a recent Chrome, Edge, Firefox or Safari (WebGL/WASM).
- If left/right ever looks swapped on your camera, run
  `window.twsens.setConfig({ invertYaw: true })` in the browser console
  (same for `invertPitch`).
- On a phone the page works too (front camera), but the model is heavier to
  download on mobile data.
- The first run of the model is slower while it warms up.

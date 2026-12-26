/*
 * Node test for pose.js — run with: node test/pose.test.js
 * Uses synthetic landmarks: a face turned by a known angle must read back
 * that angle, and the direction state machine must follow the hysteresis.
 */
'use strict';

const assert = require('assert');
const POSE = require('../pose.js');

let passed = 0;
function ok(name, cond, extra) {
  if (!cond) {
    console.error('FAIL: ' + name + (extra ? ' — ' + extra : ''));
    process.exitCode = 1;
  } else {
    passed++;
    console.log('ok  ' + name);
  }
}
function near(a, b, tol) { return Math.abs(a - b) <= tol; }

// A neutral face in MediaPipe normalised coordinates (x, y by frame, z by width).
function baseFace() {
  const pts = [];
  const set = (i, x, y, z) => { pts[i] = { x, y, z }; };
  // fill all 478 so index access never reads undefined
  for (let i = 0; i < 478; i++) pts[i] = { x: 0.5, y: 0.5, z: 0 };
  set(1, 0.50, 0.52, -0.06);  // nose tip
  set(234, 0.40, 0.50, 0.00); // cheek A
  set(454, 0.60, 0.50, 0.00); // cheek B
  set(10, 0.50, 0.30, 0.00);  // forehead
  set(152, 0.50, 0.70, 0.00); // chin
  set(33, 0.45, 0.42, 0.00);  // eye A
  set(263, 0.55, 0.42, 0.00); // eye B
  return pts;
}

const ASPECT = 640 / 480;

// Rotate the face about its centre. yaw>0 = head turned to the person's LEFT.
// MediaPipe's z is on the same scale as x (normalised by width), while y is
// normalised by height, so rotate in isotropic (aspect-corrected) units.
function rotate(pts, yawDeg, pitchDeg) {
  const th = (yawDeg || 0) * Math.PI / 180;
  const ph = (pitchDeg || 0) * Math.PI / 180;
  const cx = 0.5 * ASPECT, cy = 0.5;
  return pts.map((p) => {
    const X = p.x * ASPECT, Y = p.y, Z = p.z * ASPECT;
    let x = X - cx, y = Y - cy, z = Z;
    // yaw: nose swings towards +x (image right) for positive yaw
    let x1 = x * Math.cos(th) - z * Math.sin(th);
    let z1 = x * Math.sin(th) + z * Math.cos(th);
    // pitch: looking up lifts the nose (negative y in image coords)
    let y1 = y * Math.cos(ph) + z1 * Math.sin(ph);
    let z2 = -y * Math.sin(ph) + z1 * Math.cos(ph);
    return { x: (x1 + cx) / ASPECT, y: y1 + cy, z: z2 / ASPECT };
  });
}

// Feed the same angle for a few frames (the smoother needs a moment to settle).
function settle(tracker, yaw, pitch, startMs, frames) {
  let r, changed = false;
  for (let i = 0; i < (frames || 6); i++) {
    r = tracker.update(yaw, pitch, startMs + i * 33);
    if (r.changed) changed = true;
  }
  r.changed = changed;
  return r;
}

// --- angles ---------------------------------------------------------------

{
  const a = POSE.anglesFromLandmarks(baseFace(), ASPECT);
  ok('neutral face reads ~0 yaw', near(a.yaw, 0, 1), 'got ' + a.yaw.toFixed(2));
  ok('neutral face reads ~0 pitch', near(a.pitch, 0, 1), 'got ' + a.pitch.toFixed(2));
  ok('neutral face reads ~0 roll', near(a.roll, 0, 1), 'got ' + a.roll.toFixed(2));
}
{
  const a = POSE.anglesFromLandmarks(rotate(baseFace(), 20, 0), ASPECT);
  ok('head turned LEFT 20 deg reads +20 yaw', near(a.yaw, 20, 1.5), 'got ' + a.yaw.toFixed(2));
}
{
  const a = POSE.anglesFromLandmarks(rotate(baseFace(), -25, 0), ASPECT);
  ok('head turned RIGHT 25 deg reads -25 yaw', near(a.yaw, -25, 1.5), 'got ' + a.yaw.toFixed(2));
}
{
  const a = POSE.anglesFromLandmarks(rotate(baseFace(), 0, 20), ASPECT);
  ok('head UP 20 deg reads +20 pitch', near(a.pitch, 20, 1.5), 'got ' + a.pitch.toFixed(2));
}
{
  const a = POSE.anglesFromLandmarks(rotate(baseFace(), 0, -20), ASPECT);
  ok('head DOWN 20 deg reads -20 pitch', near(a.pitch, -20, 1.5), 'got ' + a.pitch.toFixed(2));
}

// --- direction state machine ---------------------------------------------

{
  const t = new POSE.DirectionTracker({ minHoldMs: 0 });
  let r = t.update(0, 0, 1000);
  ok('starts CENTER', r.direction === 'CENTER' && !r.changed);

  r = t.update(20, 0, 1100); // single frame jump
  ok('20 deg yaw -> LEFT at once when minHold is 0', r.direction === 'LEFT' && r.changed);

  r = t.update(8, 0, 1200); // above exit (7) -> stays LEFT
  ok('8 deg keeps LEFT (hysteresis)', r.direction === 'LEFT' && !r.changed);

  r = settle(t, 4, 0, 1300, 5); // below exit -> CENTER once the smoother settles
  ok('4 deg returns to CENTER', r.direction === 'CENTER' && r.changed);

  r = t.update(-20, 0, 1600);
  ok('-20 deg yaw -> RIGHT', r.direction === 'RIGHT');

  r = t.update(0, 20, 1700);
  ok('20 deg pitch -> UP', r.direction === 'UP');

  r = t.update(0, -20, 1800);
  ok('-20 deg pitch -> DOWN', r.direction === 'DOWN');

  ok('no diagonal direction exists', POSE.DIRECTIONS.indexOf('UP_LEFT') === -1 && POSE.DIRECTIONS.length === 5);
}

{
  // both axes over the threshold at once: only the stronger one is reported
  const t = new POSE.DirectionTracker({ minHoldMs: 0 });
  let r = settle(t, 20, 20, 0, 3);
  ok('yaw 20, pitch 20 -> LEFT (yaw at least as strong)', r.direction === 'LEFT', 'got ' + r.direction);

  r = settle(t, 14, 30, 300, 6);
  ok('yaw 14, pitch 30 -> UP (pitch stronger)', r.direction === 'UP', 'got ' + r.direction);

  r = settle(t, -25, 15, 600, 6);
  ok('yaw -25, pitch 15 -> RIGHT (yaw stronger)', r.direction === 'RIGHT', 'got ' + r.direction);
}

{
  // stability filter: a direction must hold for minHoldMs
  const t = new POSE.DirectionTracker({ minHoldMs: 100 });
  let r = t.update(0, 0, 0);
  ok('minHold: starts CENTER', r.direction === 'CENTER');
  r = t.update(25, 0, 100);
  ok('minHold: not emitted on first frame', r.direction === 'CENTER' && !r.changed);
  r = t.update(25, 0, 150);
  ok('minHold: still waiting at 50 ms', r.direction === 'CENTER');
  r = t.update(25, 0, 200);
  ok('minHold: emitted at 100 ms', r.direction === 'LEFT' && r.changed);
}

{
  // a fast flick must be caught within a couple of frames
  const t = new POSE.DirectionTracker(); // default config: alpha 0.55, minHold 40
  t.update(0, 0, 0);
  t.update(0, 0, 33);
  let changedAt = null;
  let dir = 'CENTER';
  for (let i = 1; i <= 5; i++) {
    const r = t.update(30, 0, 33 + i * 33); // 30 deg flick, ~30 fps
    dir = r.direction;
    if (r.changed && changedAt === null) changedAt = 33 + i * 33;
  }
  ok('30 deg flick is caught within 5 frames (~165 ms)', dir === 'LEFT', 'ended ' + dir);
  ok('flick latency under 150 ms', changedAt !== null && changedAt - 33 <= 150, 'latency ' + (changedAt - 33));
}

{
  // smoothing follows a big jump almost immediately, but damps 1 deg noise
  const t = new POSE.DirectionTracker({ smoothAlpha: 0.3, minHoldMs: 0 });
  t.update(0, 0, 0);
  let r = t.update(30, 0, 33);
  ok('big jump: smoothed value reaches >20 deg in one frame', r.yaw > 20, 'got ' + r.yaw.toFixed(2));

  const t2 = new POSE.DirectionTracker({ smoothAlpha: 0.3, minHoldMs: 0 });
  t2.update(0, 0, 0);
  for (let i = 1; i <= 20; i++) t2.update(i % 2 ? 1 : -1, 0, i * 33); // +-1 deg jitter
  r = t2.update(1, 0, 700);
  ok('1 deg jitter never leaves CENTER', r.direction === 'CENTER', 'got ' + r.direction);
}

{
  // calibration: the pose shown while calibrating becomes CENTER
  const t = new POSE.DirectionTracker({ minHoldMs: 0 });
  t.calibrate(12, -5);
  let r = t.update(12, -5, 0);
  ok('calibrated pose reads CENTER', r.direction === 'CENTER' && near(r.yaw, 0, 0.01));
  r = t.update(12 + 25, -5, 100);
  ok('25 deg away from calibrated pose -> LEFT', r.direction === 'LEFT');
}

{
  // invert switches
  const t = new POSE.DirectionTracker({ minHoldMs: 0, invertYaw: true });
  const r = t.update(25, 0, 0);
  ok('invertYaw turns LEFT into RIGHT', r.direction === 'RIGHT');
}

console.log('\n' + passed + ' checks passed' + (process.exitCode ? ' — SOME FAILED' : ''));

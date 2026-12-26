/*
 * pose.js — twsens head-pose math and direction state machine.
 *
 * Pure JavaScript: no DOM, no MediaPipe. Loaded as a classic script in the
 * browser (exposes window.TWSENS_POSE) and required by the Node tests.
 */
(function (root) {
  'use strict';

  // MediaPipe FaceMesh landmark indices we use.
  var L = {
    NOSE_TIP: 1,
    CHIN: 152,
    FOREHEAD: 10,
    CHEEK_A: 234,
    CHEEK_B: 454,
    EYE_A: 33,
    EYE_B: 263
  };

  var DEG = 180 / Math.PI;

  /**
   * Turn MediaPipe face landmarks into head angles, in degrees.
   *
   * landmarks: [{x, y, z}] normalised the way MediaPipe returns them
   *            (x by frame width, y by frame height, z roughly the same scale as x).
   * aspect:    video width / height.
   *
   * Returns { yaw, pitch, roll }:
   *   yaw   > 0  head turned to the person's LEFT
   *   pitch > 0  head tilted UP
   *   roll       tilt of the eye line, for display only
   */
  function anglesFromLandmarks(landmarks, aspect) {
    var a = aspect > 0 ? aspect : 1;
    function P(i) {
      var p = landmarks[i];
      return { x: p.x * a, y: p.y, z: p.z * a };
    }

    var nose = P(L.NOSE_TIP);
    var ca = P(L.CHEEK_A);
    var cb = P(L.CHEEK_B);
    var fore = P(L.FOREHEAD);
    var chin = P(L.CHIN);
    var ea = P(L.EYE_A);
    var eb = P(L.EYE_B);

    // Face-forward vector: nose tip relative to the middle of the two cheeks.
    // Straight ahead it points at the camera (z negative); turning the head
    // rotates it sideways (x) which is the yaw.
    var vx = nose.x - (ca.x + cb.x) / 2;
    var vz = nose.z - (ca.z + cb.z) / 2;
    var yaw = Math.atan2(vx, -vz) * DEG;

    // Forehead -> chin vector. Looking up brings the chin closer to the camera
    // (smaller z), so -dz grows with the upward pitch.
    var dx = chin.x - fore.x;
    var dy = chin.y - fore.y;
    var dz = chin.z - fore.z;
    var pitch = Math.atan2(-dz, Math.hypot(dx, dy)) * DEG;

    var ex = eb.x - ea.x;
    var ey = eb.y - ea.y;
    var roll = Math.atan2(ey, ex) * DEG;

    return { yaw: yaw, pitch: pitch, roll: roll };
  }

  var DEFAULT_CONFIG = {
    enterDeg: 12,      // |angle| needed to claim a direction
    exitDeg: 6,        // |angle| below which the direction is released
    smoothAlpha: 0.8,  // EMA weight for a new sample (higher = faster, noisier)
    minHoldMs: 0,      // no waiting: a direction is emitted on the frame it crosses
    invertYaw: false,  // swap LEFT <-> RIGHT
    invertPitch: false // swap UP <-> DOWN
  };

  var DIRECTIONS = ['CENTER', 'LEFT', 'RIGHT', 'UP', 'DOWN'];

  /** One axis of the hysteresis: returns -1, 0 or +1. */
  function axisState(value, prevSign, enter, exit) {
    var mag = Math.abs(value);
    if (mag >= enter) return value > 0 ? 1 : -1;
    if (prevSign !== 0 && mag >= exit) return prevSign;
    return 0;
  }

  // Only four directions. When both axes are active the stronger one wins.
  function labelFor(ySign, pSign, yaw, pitch) {
    if (ySign && pSign) {
      if (Math.abs(yaw) >= Math.abs(pitch)) pSign = 0; else ySign = 0;
    }
    if (ySign) return ySign > 0 ? 'LEFT' : 'RIGHT';
    if (pSign) return pSign > 0 ? 'UP' : 'DOWN';
    return 'CENTER';
  }

  /**
   * DirectionTracker — calibration, smoothing and the direction state machine.
   * Call update() once per camera frame.
   */
  function DirectionTracker(config) {
    this.config = Object.assign({}, DEFAULT_CONFIG, config || {});
    this.sanitise();
    this.reset();
  }

  DirectionTracker.prototype.sanitise = function () {
    var c = this.config;
    if (!(c.enterDeg > 0)) c.enterDeg = DEFAULT_CONFIG.enterDeg;
    if (!(c.exitDeg > 0) || c.exitDeg >= c.enterDeg) c.exitDeg = c.enterDeg * 0.5;
    c.smoothAlpha = Math.min(1, Math.max(0.05, c.smoothAlpha));
    c.minHoldMs = Math.max(0, c.minHoldMs);
  };

  DirectionTracker.prototype.reset = function () {
    this.offsetYaw = 0;
    this.offsetPitch = 0;
    this.smoothYaw = null;
    this.smoothPitch = null;
    this.yawSign = 0;
    this.pitchSign = 0;
    this.direction = 'CENTER';
    this.candidate = 'CENTER';
    this.candidateSince = 0;
    this.lastChangeAt = 0;
  };

  /** Forget the smoothed values (e.g. the face left the frame). */
  DirectionTracker.prototype.resetSmoothing = function () {
    this.smoothYaw = null;
    this.smoothPitch = null;
    this.yawSign = 0;
    this.pitchSign = 0;
    this.candidate = this.direction;
    this.candidateSince = 0;
  };

  /** Make the current raw angles the new zero ("look straight"). */
  DirectionTracker.prototype.calibrate = function (rawYaw, rawPitch) {
    this.offsetYaw = rawYaw || 0;
    this.offsetPitch = rawPitch || 0;
    this.smoothYaw = 0;
    this.smoothPitch = 0;
    this.yawSign = 0;
    this.pitchSign = 0;
    this.candidate = 'CENTER';
    this.candidateSince = 0;
    this.direction = 'CENTER';
  };

  /**
   * Feed one sample (raw, uncalibrated angles in degrees).
   * Returns { yaw, pitch, direction, changed, changedAt }.
   */
  DirectionTracker.prototype.update = function (rawYaw, rawPitch, nowMs) {
    var c = this.config;
    var yaw = rawYaw - this.offsetYaw;
    var pitch = rawPitch - this.offsetPitch;
    if (c.invertYaw) yaw = -yaw;
    if (c.invertPitch) pitch = -pitch;

    if (this.smoothYaw === null) {
      this.smoothYaw = yaw;
      this.smoothPitch = pitch;
    } else {
      // Adaptive EMA: small jitter is smoothed, a big jump is followed almost
      // at once, so a quick head flick is not delayed by the filter.
      var aY = Math.min(1, Math.max(c.smoothAlpha, Math.abs(yaw - this.smoothYaw) / 25));
      var aP = Math.min(1, Math.max(c.smoothAlpha, Math.abs(pitch - this.smoothPitch) / 25));
      this.smoothYaw += (yaw - this.smoothYaw) * aY;
      this.smoothPitch += (pitch - this.smoothPitch) * aP;
    }

    this.yawSign = axisState(this.smoothYaw, this.yawSign, c.enterDeg, c.exitDeg);
    this.pitchSign = axisState(this.smoothPitch, this.pitchSign, c.enterDeg, c.exitDeg);

    var dir = labelFor(this.yawSign, this.pitchSign, this.smoothYaw, this.smoothPitch);

    if (dir !== this.candidate) {
      this.candidate = dir;
      this.candidateSince = nowMs;
    }

    var changed = false;
    if (this.candidate !== this.direction && nowMs - this.candidateSince >= c.minHoldMs) {
      this.direction = this.candidate;
      this.lastChangeAt = nowMs;
      changed = true;
    }

    return {
      yaw: this.smoothYaw,
      pitch: this.smoothPitch,
      direction: this.direction,
      changed: changed,
      changedAt: this.lastChangeAt
    };
  };

  var api = {
    anglesFromLandmarks: anglesFromLandmarks,
    DirectionTracker: DirectionTracker,
    DEFAULT_CONFIG: DEFAULT_CONFIG,
    DIRECTIONS: DIRECTIONS,
    LANDMARK: L
  };

  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  root.TWSENS_POSE = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);

/*
 * app.js — twsens camera loop, UI and the window.twsens API.
 * Classic script (works when index.html is opened straight from disk).
 */
(function () {
  'use strict';

  var POSE = window.TWSENS_POSE;
  var VERSION = '1.0.0';
  var BUILD = '2026-12-26 09:45 IST';

  var VISION_URL = 'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.5.0/vision_bundle.mjs';
  var WASM_URL = 'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.5.0/wasm';
  var MODEL_URL = 'https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task';

  // Face oval landmark ring, drawn on the overlay when it is switched on.
  var FACE_OVAL = [10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109];

  var ARROWS = {
    CENTER: '•', LEFT: '←', RIGHT: '→', UP: '↑', DOWN: '↓',
    UP_LEFT: '↖', UP_RIGHT: '↗', DOWN_LEFT: '↙', DOWN_RIGHT: '↘'
  };

  var $ = function (id) { return document.getElementById(id); };
  var el = {
    video: $('video'), overlay: $('overlay'), placeholder: $('placeholder'),
    startBtn: $('startBtn'), calBtn: $('calBtn'),
    badge: $('badge'), arrow: $('arrow'), dirLabel: $('dirLabel'),
    yawVal: $('yawVal'), pitchVal: $('pitchVal'), rollVal: $('rollVal'),
    yawThumb: $('yawThumb'), pitchThumb: $('pitchThumb'),
    fps: $('fps'), infer: $('infer'), faceState: $('faceState'),
    enterDeg: $('enterDeg'), enterOut: $('enterOut'),
    alpha: $('alpha'), alphaOut: $('alphaOut'),
    hold: $('hold'), holdOut: $('holdOut'),
    invertYaw: $('invertYaw'), invertPitch: $('invertPitch'), overlayOn: $('overlayOn'),
    log: $('log'), status: $('status'), error: $('error'), stamp: $('stamp')
  };

  var tracker = new POSE.DirectionTracker();
  var landmarker = null;
  var stream = null;
  var running = false;
  var rafId = 0;
  var lastVideoTime = -1;
  var tsMonotonic = 0;
  var lastRaw = null;
  var lastFaceSeenAt = 0;
  var frameTimes = [];
  var listeners = [];
  var oCtx = el.overlay.getContext('2d');

  var state = {
    direction: 'CENTER', yaw: 0, pitch: 0, roll: 0,
    face: false, fps: 0, inferMs: 0, t: 0, calibrated: false
  };

  function setStatus(text) { el.status.textContent = text; }

  function fail(err) {
    var msg = (err && err.message) ? err.message : String(err);
    if (err && err.name) msg = err.name + ': ' + msg;
    el.error.hidden = false;
    el.error.textContent = 'Error — ' + msg;
    setStatus('Stopped');
    console.error('[twsens]', err);
    stop(true);
  }

  // ---- model ------------------------------------------------------------

  function ensureModel() {
    if (landmarker) return Promise.resolve(landmarker);
    setStatus('Loading face model (about 4 MB, first run only)…');
    return import(VISION_URL).then(function (vision) {
      return vision.FilesetResolver.forVisionTasks(WASM_URL).then(function (fileset) {
        function opts(delegate) {
          return {
            baseOptions: { modelAssetPath: MODEL_URL, delegate: delegate },
            runningMode: 'VIDEO',
            numFaces: 1,
            outputFaceBlendshapes: false,
            outputFacialTransformationMatrixes: false
          };
        }
        return vision.FaceLandmarker.createFromOptions(fileset, opts('GPU')).catch(function (gpuErr) {
          console.warn('[twsens] GPU delegate failed, using CPU:', gpuErr);
          return vision.FaceLandmarker.createFromOptions(fileset, opts('CPU'));
        });
      });
    }).then(function (lm) {
      landmarker = lm;
      return lm;
    });
  }

  // ---- camera -----------------------------------------------------------

  function start() {
    if (running) return Promise.resolve();
    el.error.hidden = true;
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      fail(new Error('This browser has no camera access here. Open the page over https:// or http://localhost.'));
      return Promise.resolve();
    }
    setStatus('Waiting for camera permission…');
    return navigator.mediaDevices.getUserMedia({
      video: { facingMode: 'user', width: { ideal: 640 }, height: { ideal: 480 } },
      audio: false
    }).then(function (s) {
      stream = s;
      el.video.srcObject = s;
      return el.video.play();
    }).then(function () {
      el.overlay.width = el.video.videoWidth || 640;
      el.overlay.height = el.video.videoHeight || 480;
      return ensureModel();
    }).then(function () {
      running = true;
      lastVideoTime = -1;
      frameTimes = [];
      el.placeholder.hidden = true;
      el.startBtn.textContent = 'Stop camera';
      setStatus('Running — move your head');
      rafId = requestAnimationFrame(loop);
    }).catch(function (err) {
      fail(err);
    });
  }

  function stop(quiet) {
    running = false;
    if (rafId) cancelAnimationFrame(rafId);
    rafId = 0;
    if (stream) {
      stream.getTracks().forEach(function (t) { t.stop(); });
      stream = null;
    }
    el.video.srcObject = null;
    el.placeholder.hidden = false;
    el.startBtn.textContent = 'Start camera';
    if (!quiet) setStatus('Camera off');
  }

  function loop() {
    if (!running) return;
    var v = el.video;
    if (v.readyState >= 2 && v.currentTime !== lastVideoTime) {
      lastVideoTime = v.currentTime;
      var t0 = performance.now();
      tsMonotonic = Math.max(tsMonotonic + 1, Math.floor(t0));
      var res;
      try {
        res = landmarker.detectForVideo(v, tsMonotonic);
      } catch (e) {
        fail(e);
        return;
      }
      state.inferMs = performance.now() - t0;
      handle(res, t0);
    }
    rafId = requestAnimationFrame(loop);
  }

  // ---- per-frame handling ------------------------------------------------

  function handle(res, now) {
    var lm = res && res.faceLandmarks && res.faceLandmarks[0];

    frameTimes.push(now);
    while (frameTimes.length && now - frameTimes[0] > 1000) frameTimes.shift();
    state.fps = frameTimes.length;

    if (!lm) {
      state.face = false;
      lastRaw = null;
      tracker.resetSmoothing();
      if (state.direction !== 'CENTER' && now - lastFaceSeenAt > 400) {
        tracker.direction = 'CENTER';
        tracker.candidate = 'CENTER';
        state.direction = 'CENTER';
        state.yaw = 0;
        state.pitch = 0;
        emit({ direction: 'CENTER', yaw: 0, pitch: 0, roll: 0, t: now });
      }
      drawOverlay(null);
      render();
      return;
    }

    state.face = true;
    lastFaceSeenAt = now;

    var aspect = (el.video.videoWidth || 640) / (el.video.videoHeight || 480);
    var a = POSE.anglesFromLandmarks(lm, aspect);
    lastRaw = a;

    var out = tracker.update(a.yaw, a.pitch, now);
    state.yaw = out.yaw;
    state.pitch = out.pitch;
    state.roll = a.roll;
    state.t = now;

    if (out.changed) {
      state.direction = out.direction;
      emit({ direction: out.direction, yaw: out.yaw, pitch: out.pitch, roll: a.roll, t: out.changedAt });
    }

    drawOverlay(lm);
    render();
  }

  function emit(detail) {
    try {
      window.dispatchEvent(new CustomEvent('headpose', { detail: detail }));
    } catch (e) { /* old browsers */ }
    listeners.slice().forEach(function (fn) {
      try { fn(detail); } catch (e) { console.error('[twsens] listener error', e); }
    });
    addLog(detail);
  }

  // ---- drawing -----------------------------------------------------------

  function drawOverlay(lm) {
    if (!el.overlayOn.checked || !oCtx) {
      if (oCtx) oCtx.clearRect(0, 0, el.overlay.width, el.overlay.height);
      return;
    }
    var w = el.overlay.width, h = el.overlay.height;
    oCtx.clearRect(0, 0, w, h);
    if (!lm) return;

    oCtx.strokeStyle = 'rgba(94, 234, 212, 0.9)';
    oCtx.lineWidth = Math.max(1, w / 320);
    oCtx.beginPath();
    for (var i = 0; i < FACE_OVAL.length; i++) {
      var p = lm[FACE_OVAL[i]];
      var x = p.x * w, y = p.y * h;
      if (i === 0) oCtx.moveTo(x, y); else oCtx.lineTo(x, y);
    }
    oCtx.closePath();
    oCtx.stroke();

    var n = lm[POSE.LANDMARK.NOSE_TIP];
    oCtx.fillStyle = 'rgba(250, 204, 21, 0.95)';
    oCtx.beginPath();
    oCtx.arc(n.x * w, n.y * h, Math.max(2, w / 120), 0, Math.PI * 2);
    oCtx.fill();
  }

  // ---- UI ----------------------------------------------------------------

  function pct(v) {
    var p = Math.max(-1, Math.min(1, v / 45));
    return (50 + p * 50).toFixed(1) + '%';
  }

  function render() {
    el.badge.dataset.dir = state.direction;
    el.arrow.textContent = ARROWS[state.direction] || '•';
    el.dirLabel.textContent = state.direction.replace('_', '-');
    el.yawVal.textContent = state.yaw.toFixed(1) + '°';
    el.pitchVal.textContent = state.pitch.toFixed(1) + '°';
    el.rollVal.textContent = state.roll.toFixed(1) + '°';
    el.yawThumb.style.left = pct(state.yaw);
    el.pitchThumb.style.left = pct(state.pitch);
    el.fps.textContent = state.fps;
    el.infer.textContent = state.inferMs.toFixed(1);
    el.faceState.textContent = state.face ? 'yes' : 'no';
  }

  function addLog(d) {
    var row = document.createElement('div');
    row.className = 'log-row';
    var t = new Date();
    var hh = String(t.getHours()).padStart(2, '0');
    var mm = String(t.getMinutes()).padStart(2, '0');
    var ss = String(t.getSeconds()).padStart(2, '0');
    var ms = String(t.getMilliseconds()).padStart(3, '0');
    row.innerHTML = '<span class="log-time">' + hh + ':' + mm + ':' + ss + '.' + ms + '</span>' +
      '<span class="log-dir" data-dir="' + d.direction + '">' + d.direction.replace('_', '-') + '</span>' +
      '<span class="log-num">yaw ' + d.yaw.toFixed(1) + '°  pitch ' + d.pitch.toFixed(1) + '°</span>';
    el.log.insertBefore(row, el.log.firstChild);
    while (el.log.children.length > 12) el.log.removeChild(el.log.lastChild);
  }

  function calibrate() {
    if (!lastRaw) { setStatus('Show your face to the camera first'); return; }
    tracker.calibrate(lastRaw.yaw, lastRaw.pitch);
    state.calibrated = true;
    state.direction = 'CENTER';
    state.yaw = 0;
    state.pitch = 0;
    setStatus('Center set — this pose is now "CENTER"');
  }

  function syncControls() {
    el.enterDeg.value = tracker.config.enterDeg;
    el.enterOut.textContent = tracker.config.enterDeg + '°';
    el.alpha.value = tracker.config.smoothAlpha;
    el.alphaOut.textContent = Number(tracker.config.smoothAlpha).toFixed(2);
    el.hold.value = tracker.config.minHoldMs;
    el.holdOut.textContent = tracker.config.minHoldMs + ' ms';
    el.invertYaw.checked = tracker.config.invertYaw;
    el.invertPitch.checked = tracker.config.invertPitch;
  }

  // ---- controls ----------------------------------------------------------

  el.startBtn.addEventListener('click', function () {
    if (running) stop(); else start();
  });
  el.calBtn.addEventListener('click', calibrate);

  el.enterDeg.addEventListener('input', function () {
    var v = Number(el.enterDeg.value);
    tracker.config.enterDeg = v;
    tracker.config.exitDeg = v * 0.5;
    el.enterOut.textContent = v + '°';
  });
  el.alpha.addEventListener('input', function () {
    tracker.config.smoothAlpha = Number(el.alpha.value);
    el.alphaOut.textContent = Number(el.alpha.value).toFixed(2);
  });
  el.hold.addEventListener('input', function () {
    tracker.config.minHoldMs = Number(el.hold.value);
    el.holdOut.textContent = el.hold.value + ' ms';
  });
  el.invertYaw.addEventListener('change', function () { tracker.config.invertYaw = el.invertYaw.checked; });
  el.invertPitch.addEventListener('change', function () { tracker.config.invertPitch = el.invertPitch.checked; });
  el.overlayOn.addEventListener('change', function () { if (!el.overlayOn.checked) drawOverlay(null); });

  // ---- public API --------------------------------------------------------

  window.twsens = {
    version: VERSION,
    build: BUILD,
    get state() { return state; },
    get config() { return tracker.config; },
    setConfig: function (c) { Object.assign(tracker.config, c); tracker.sanitise(); syncControls(); },
    calibrate: calibrate,
    start: start,
    stop: stop,
    onDirectionChange: function (fn) {
      listeners.push(fn);
      return function () {
        var i = listeners.indexOf(fn);
        if (i >= 0) listeners.splice(i, 1);
      };
    }
  };

  el.stamp.textContent = 'twsens v' + VERSION + ' · build ' + BUILD;
  syncControls();
  render();
})();

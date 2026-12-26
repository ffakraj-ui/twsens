/*
 * game.js — twsens "dodge the walls" game.
 * A neon corridor, 20 walls coming at you. Lean left / right or duck with your
 * real head to get through the gap. Head position comes from pose.js.
 */
(function () {
  'use strict';

  var VERSION = '1.0.0';
  var BUILD = '2026-12-26 10:45 IST';

  var VISION_URL = 'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.5.0/vision_bundle.mjs';
  var WASM_URL = 'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.5.0/wasm';
  var MODEL_URL = 'https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task';

  // ---- tuning ------------------------------------------------------------

  var TOTAL = 20;            // walls in one run
  var W = 1.18, H = 1.62;    // corridor half width / half height (world units)
  var Z_FAR = 24;            // where a new wall appears
  var SPACING = 5.2;         // distance between walls
  var HIT_Z = 1.8;           // a wall is judged when it gets this close
  var GONE_Z = 0.9;          // past this it is gone
  var LEAN_TH = 0.045;       // normalised head shift to count as a lean
  var DUCK_TH = 0.05;        // normalised head drop to count as a duck
  var CALIB_MS = 3000;       // straight-ahead centre, measured after Start
  var COUNTDOWN_S = 3;

  var LEVELS = [
    { name: 'LEVEL 1', sub: 'DODGE THE WALLS', speed: 3.2 },
    { name: 'LEVEL 2', sub: 'FASTER!', speed: 4.4 },
    { name: 'LEVEL 3', sub: 'THE GAP MOVES!', speed: 5.2 },
    { name: 'FINAL 5', sub: 'SUPER FAST!', speed: 6.6 }
  ];
  function levelOf(index) {
    if (index >= 16) return 3;
    if (index >= 11) return 2;
    if (index >= 5) return 1;
    return 0;
  }

  var HINTS = { left: 'LEAN LEFT', right: 'LEAN RIGHT', center: 'STAY CENTER', duck: 'DUCK' };
  var ARROWS = { left: '←', right: '→', center: '•', duck: '↓' };

  // ---- DOM ---------------------------------------------------------------

  var $ = function (id) { return document.getElementById(id); };
  var el = {
    stage: $('stage'), canvas: $('view'), video: $('video'),
    wallCount: $('wallCount'), hits: $('hits'), dots: $('dots'),
    banner: $('banner'), hint: $('hint'), msg: $('msg'), flash: $('flash'),
    camWrap: $('camWrap'), leanDot: $('leanDot'), duckDot: $('duckDot'),
    startScreen: $('startScreen'), startBtn: $('startBtn'), loadNote: $('loadNote'),
    resultScreen: $('resultScreen'), resultTitle: $('resultTitle'),
    resultText: $('resultText'), againBtn: $('againBtn'), stamp: $('stamp')
  };
  var ctx = el.canvas.getContext('2d');

  // ---- game state --------------------------------------------------------

  var phase = 'idle';   // idle | loading | calibrating | countdown | playing | over
  var walls = [];
  var nextWall = 0;
  var hits = 0, dodged = 0;
  var lean = 0;         // -1 left, 0 centre, +1 right
  var duck = false;
  var headX = 0, headY = 0;      // raw nose position, 0..1
  var baseX = 0.5, baseY = 0.5;  // calibrated centre
  var shake = 0;
  var bannerUntil = 0;
  var msgUntil = 0;
  var levelShown = -1;
  var overrideInput = null;      // { lean, duck } — used by tests

  var CW = 0, CH = 0, cx = 0, cy = 0, FOCAL = 0;

  // ---- mediapipe ---------------------------------------------------------

  var landmarker = null, stream = null, lastVideoTime = -1, tsMono = 0, modelReady = false;

  function ensureModel() {
    if (modelReady) return Promise.resolve(landmarker);
    el.loadNote.textContent = 'Loading face model (about 4 MB, first run only)…';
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
        return vision.FaceLandmarker.createFromOptions(fileset, opts('GPU')).catch(function () {
          return vision.FaceLandmarker.createFromOptions(fileset, opts('CPU'));
        });
      });
    }).then(function (lm) {
      landmarker = lm;
      modelReady = true;
      return lm;
    });
  }

  // ---- sizing ------------------------------------------------------------

  function resize() {
    var r = el.stage.getBoundingClientRect();
    var dpr = Math.min(2, window.devicePixelRatio || 1);
    el.canvas.width = Math.max(1, Math.round(r.width * dpr));
    el.canvas.height = Math.max(1, Math.round(r.height * dpr));
    CW = el.canvas.width;
    CH = el.canvas.height;
    cx = CW / 2;
    cy = CH * 0.46;
    FOCAL = CH * 0.42;
  }
  window.addEventListener('resize', resize);

  // ---- walls -------------------------------------------------------------

  function pickGap(index, prevGap) {
    if (index === 1) return 'right';
    var bag = ['left', 'left', 'right', 'right', 'duck', 'duck', 'center'];
    var g = bag[Math.floor(Math.random() * bag.length)];
    var guard = 0;
    while (g === prevGap && guard++ < 5) g = bag[Math.floor(Math.random() * bag.length)];
    return g;
  }

  function spawnWall(index, z) {
    var prev = walls.length ? walls[walls.length - 1].gap : null;
    walls.push({
      index: index,
      z: z === undefined ? Z_FAR : z,
      gap: pickGap(index, prev),
      moved: false,
      resolved: false,
      hit: false
    });
  }

  function resetGame() {
    walls = [];
    nextWall = 1;
    hits = 0;
    dodged = 0;
    shake = 0;
    levelShown = -1;
    spawnWall(nextWall++, Z_FAR - 6);
    renderDots();
    updateHud();
  }

  function currentSpeed() {
    for (var i = 0; i < walls.length; i++) {
      if (!walls[i].resolved) return LEVELS[levelOf(walls[i].index)].speed;
    }
    return LEVELS[3].speed;
  }

  function judge(w) {
    var ok;
    if (w.gap === 'left') ok = lean === -1;
    else if (w.gap === 'right') ok = lean === 1;
    else if (w.gap === 'center') ok = lean === 0 && !duck;
    else ok = duck;

    if (ok) {
      dodged++;
      flash('good');
    } else {
      hits++;
      w.hit = true;
      flash('bad');
      shake = 1;
    }
    updateHud();
  }

  function update(dt) {
    if (overrideInput) { lean = overrideInput.lean; duck = overrideInput.duck; }
    var speed = currentSpeed();

    for (var i = 0; i < walls.length; i++) {
      var w = walls[i];
      w.z -= speed * dt;

      // level 3: the gap jumps to another spot at the last moment
      if (!w.moved && levelOf(w.index) === 2 && w.z <= 2.7) {
        var other;
        do { other = pickGap(w.index + 3, w.gap); } while (other === w.gap);
        w.gap = other;
        w.moved = true;
        showMsg('GAP MOVED!', 700);
      }

      if (!w.resolved && w.z <= HIT_Z) {
        w.resolved = true;
        judge(w);
      }
    }

    // drop the walls that went past
    walls = walls.filter(function (w) { return w.z > GONE_Z; });

    // spawn the next one
    if (nextWall <= TOTAL) {
      var last = walls.length ? walls[walls.length - 1].z : Z_FAR;
      if (walls.length === 0 || last <= Z_FAR - SPACING) spawnWall(nextWall++);
    }

    // level banner
    var nearest = null;
    for (var j = 0; j < walls.length; j++) {
      if (!walls[j].resolved) { nearest = walls[j]; break; }
    }
    if (nearest) {
      var lv = levelOf(nearest.index);
      if (lv !== levelShown) {
        levelShown = lv;
        showBanner(lv);
      }
      // hint for the wall you are about to reach
      if (nearest.z < 11) {
        el.hint.textContent = HINTS[nearest.gap] + '  ' + ARROWS[nearest.gap];
        el.hint.className = 'hint on' + (nearest.gap === 'duck' ? ' duck' : nearest.gap === 'center' ? ' center' : '');
      } else {
        el.hint.className = 'hint';
      }
    } else {
      el.hint.className = 'hint';
    }

    // finished?
    if (nextWall > TOTAL && walls.length === 0) endGame();
  }

  // ---- HUD ---------------------------------------------------------------

  function renderDots() {
    el.dots.innerHTML = '';
    for (var i = 1; i <= TOTAL; i++) {
      var d = document.createElement('div');
      d.className = 'dot';
      d.dataset.i = i;
      el.dots.appendChild(d);
    }
  }

  function updateHud() {
    el.hits.textContent = 'HITS ' + hits;
    var done = dodged + hits;
    el.wallCount.textContent = 'WALL ' + Math.min(done, TOTAL) + ' OF ' + TOTAL;
    var dots = el.dots.children;
    for (var i = 0; i < dots.length; i++) {
      var n = i + 1;
      dots[i].className = 'dot' + (n <= done ? ' done' : '') + (n === done + 1 ? ' now' : '');
    }
  }

  function showBanner(lv) {
    var L = LEVELS[lv];
    el.banner.className = 'banner on lvl' + (lv + 1);
    el.banner.innerHTML = '<div class="l1">' + L.name + '</div><div class="l2">' + L.sub + '</div>';
    bannerUntil = performance.now() + 1700;
  }

  function showMsg(text, ms) {
    el.msg.innerHTML = '<span class="big">' + text + '</span>';
    el.msg.className = 'msg on';
    msgUntil = performance.now() + (ms || 900);
  }

  function flash(kind) {
    el.flash.className = 'flash ' + kind;
    setTimeout(function () { el.flash.className = 'flash'; }, 220);
  }

  // ---- drawing -----------------------------------------------------------

  function proj(x, y, z) {
    var s = FOCAL / Math.max(z, 0.05);
    return { x: cx + x * s, y: cy + y * s, s: s };
  }

  function gapRect(gap) {
    var col = (2 * W) / 3;
    if (gap === 'left') return { x0: -W, x1: -W + col, y0: -H, y1: H };
    if (gap === 'center') return { x0: -col / 2, x1: col / 2, y0: -H, y1: H };
    if (gap === 'right') return { x0: W - col, x1: W, y0: -H, y1: H };
    return { x0: -W, x1: W, y0: H * 0.32, y1: H };   // duck: bottom strip
  }

  function panelRects(g) {
    var out = [];
    if (g.y0 > -H) out.push({ x0: -W, x1: W, y0: -H, y1: g.y0 });
    if (g.x0 > -W) out.push({ x0: -W, x1: g.x0, y0: -H, y1: H });
    if (g.x1 < W) out.push({ x0: g.x1, x1: W, y0: -H, y1: H });
    return out;
  }

  function drawBackdrop() {
    var g = ctx.createRadialGradient(cx, cy, CH * 0.05, cx, cy, CH * 0.75);
    g.addColorStop(0, '#0a3a26');
    g.addColorStop(0.45, '#04201a');
    g.addColorStop(1, '#010805');
    ctx.fillStyle = g;
    ctx.fillRect(0, 0, CW, CH);
  }

  function drawCorridor() {
    var nz = 0.55, fz = 60;

    // floor
    var nl = proj(-W, H, nz), nr = proj(W, H, nz), fl = proj(-W, H, fz), fr = proj(W, H, fz);
    ctx.fillStyle = '#04281c';
    ctx.beginPath();
    ctx.moveTo(nl.x, nl.y); ctx.lineTo(fl.x, fl.y); ctx.lineTo(fr.x, fr.y); ctx.lineTo(nr.x, nr.y);
    ctx.closePath(); ctx.fill();

    // ceiling
    var cl = proj(-W, -H, nz), cr = proj(W, -H, nz), cfl = proj(-W, -H, fz), cfr = proj(W, -H, fz);
    ctx.fillStyle = '#031a12';
    ctx.beginPath();
    ctx.moveTo(cl.x, cl.y); ctx.lineTo(cfl.x, cfl.y); ctx.lineTo(cfr.x, cfr.y); ctx.lineTo(cr.x, cr.y);
    ctx.closePath(); ctx.fill();

    // side walls
    ctx.fillStyle = '#03301f';
    [1, -1].forEach(function (sx) {
      var a = proj(sx * W, -H, nz), b = proj(sx * W, H, nz);
      var c = proj(sx * W, H, fz), d = proj(sx * W, -H, fz);
      ctx.beginPath();
      ctx.moveTo(a.x, a.y); ctx.lineTo(d.x, d.y); ctx.lineTo(c.x, c.y); ctx.lineTo(b.x, b.y);
      ctx.closePath(); ctx.fill();
    });

    // floor + ceiling grid
    ctx.strokeStyle = 'rgba(46, 220, 140, 0.22)';
    ctx.lineWidth = Math.max(1, CW / 520);
    for (var z = 0.7; z < 30; z += 1.4) {
      var a1 = proj(-W, H, z), b1 = proj(W, H, z);
      ctx.beginPath(); ctx.moveTo(a1.x, a1.y); ctx.lineTo(b1.x, b1.y); ctx.stroke();
      var a2 = proj(-W, -H, z), b2 = proj(W, -H, z);
      ctx.beginPath(); ctx.moveTo(a2.x, a2.y); ctx.lineTo(b2.x, b2.y); ctx.stroke();
    }
    [-W, -W / 3, 0, W / 3, W].forEach(function (x) {
      var a3 = proj(x, H, 0.55), b3 = proj(x, H, 30);
      ctx.beginPath(); ctx.moveTo(a3.x, a3.y); ctx.lineTo(b3.x, b3.y); ctx.stroke();
    });
  }

  function drawRing(z) {
    var a = proj(-W, -H, z), b = proj(W, H, z);
    var alpha = Math.max(0.05, Math.min(0.8, 1.5 - z / 14));
    ctx.strokeStyle = 'rgba(60, 255, 160, ' + alpha.toFixed(3) + ')';
    ctx.lineWidth = Math.max(1, 9 / z);
    ctx.strokeRect(a.x, a.y, b.x - a.x, b.y - a.y);
  }

  function drawPanel(r, z, hit) {
    var a = proj(r.x0, r.y0, z), b = proj(r.x1, r.y1, z);
    var x = a.x, y = a.y, w = b.x - a.x, h = b.y - a.y;

    ctx.save();
    ctx.beginPath(); ctx.rect(x, y, w, h); ctx.clip();

    ctx.fillStyle = hit ? '#5c0a1c' : '#8d0f2e';
    ctx.fillRect(x, y, w, h);

    // diagonal stripes
    ctx.strokeStyle = hit ? 'rgba(255, 90, 120, 0.25)' : 'rgba(255, 110, 150, 0.42)';
    ctx.lineWidth = Math.max(2, h / 26);
    var step = Math.max(8, h / 13);
    ctx.beginPath();
    for (var i = x - h; i < x + w + h; i += step) {
      ctx.moveTo(i, y + h); ctx.lineTo(i + h, y);
    }
    ctx.stroke();

    // top shine
    var g = ctx.createLinearGradient(x, y, x, y + h);
    g.addColorStop(0, 'rgba(255, 255, 255, 0.2)');
    g.addColorStop(0.4, 'rgba(255, 255, 255, 0)');
    ctx.fillStyle = g;
    ctx.fillRect(x, y, w, h);
    ctx.restore();

    ctx.strokeStyle = hit ? '#ff3d6e' : '#ff6f9c';
    ctx.lineWidth = Math.max(1.5, h / 55);
    ctx.strokeRect(x, y, w, h);
  }

  function drawWall(w) {
    if (w.z <= GONE_Z) return;
    var g = gapRect(w.gap);

    // red panels around the gap
    var panels = panelRects(g);
    for (var i = 0; i < panels.length; i++) drawPanel(panels[i], w.z, w.hit);

    // yellow frame around the opening
    var g0 = proj(g.x0, g.y0, w.z), g1 = proj(g.x1, g.y1, w.z);
    ctx.save();
    ctx.shadowColor = 'rgba(255, 210, 63, 0.9)';
    ctx.shadowBlur = Math.max(4, 26 / w.z);
    ctx.strokeStyle = '#ffd23f';
    ctx.lineWidth = Math.max(2, 22 / w.z);
    ctx.strokeRect(g0.x, g0.y, g1.x - g0.x, g1.y - g0.y);
    ctx.restore();

    // outer frame glow
    var o0 = proj(-W, -H, w.z), o1 = proj(W, H, w.z);
    ctx.strokeStyle = 'rgba(255, 120, 160, 0.55)';
    ctx.lineWidth = Math.max(1, 8 / w.z);
    ctx.strokeRect(o0.x, o0.y, o1.x - o0.x, o1.y - o0.y);
  }

  function draw() {
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.clearRect(0, 0, CW, CH);

    var ox = 0, oy = 0;
    if (shake > 0.01) {
      ox = (Math.random() - 0.5) * 22 * shake;
      oy = (Math.random() - 0.5) * 22 * shake;
    }
    ctx.save();
    ctx.translate(ox, oy);

    drawBackdrop();
    drawCorridor();

    // rings and walls together, far to near
    var items = [];
    for (var z = 0.7; z < 32; z += 1.4) items.push({ z: z, ring: true });
    for (var i = 0; i < walls.length; i++) items.push({ z: walls[i].z, wall: walls[i] });
    items.sort(function (a, b) { return b.z - a.z; });
    for (var k = 0; k < items.length; k++) {
      if (items[k].ring) drawRing(items[k].z); else drawWall(items[k].wall);
    }

    ctx.restore();
  }

  // ---- camera / head input ----------------------------------------------

  function readHead(lm) {
    var nose = lm[1];
    headX = nose.x;
    headY = nose.y;

    var dx = headX - baseX;     // + = image right = player's left
    var dy = headY - baseY;     // + = down
    var sideways = -dx;         // + = player leaning right

    if (overrideInput) {
      lean = overrideInput.lean;
      duck = overrideInput.duck;
    } else {
      lean = sideways > LEAN_TH ? 1 : (sideways < -LEAN_TH ? -1 : 0);
      duck = dy > DUCK_TH;
    }

    el.leanDot.style.left = (50 + Math.max(-1, Math.min(1, sideways / 0.14)) * 50).toFixed(1) + '%';
    el.duckDot.className = 'duck-dot' + (duck ? ' on' : '');
  }

  // ---- game flow ---------------------------------------------------------

  function startGame() {
    if (phase === 'loading' || phase === 'calibrating' || phase === 'countdown' || phase === 'playing') return;
    phase = 'loading';
    el.startBtn.disabled = true;
    el.resultScreen.hidden = true;
    el.startScreen.hidden = true;
    el.camWrap.hidden = false;
    el.loadNote.textContent = 'Loading face model (about 4 MB, first run only)…';

    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      fail(new Error('Camera access is not available here — open the page over https:// or http://localhost.'));
      return;
    }

    navigator.mediaDevices.getUserMedia({
      video: { facingMode: 'user', width: { ideal: 640 }, height: { ideal: 480 } },
      audio: false
    }).then(function (s) {
      stream = s;
      el.video.srcObject = s;
      return el.video.play();
    }).then(function () {
      return ensureModel();
    }).then(function () {
      beginCalibration();
    }).catch(fail);
  }

  function fail(err) {
    console.error('[twsens game]', err);
    phase = 'idle';
    el.startBtn.disabled = false;
    el.startScreen.hidden = false;
    el.loadNote.textContent = 'Error — ' + ((err && err.message) ? err.message : String(err));
  }

  function beginCalibration() {
    phase = 'calibrating';
    baseX = 0.5; baseY = 0.5;
    calib = { t0: 0, sx: 0, sy: 0, n: 0 };
    lean = 0; duck = false;
    el.msg.className = 'msg on';
    el.msg.innerHTML = '<span>Look straight at the camera…<br>centre set ho raha hai</span>';
  }

  var calib = { t0: 0, sx: 0, sy: 0, n: 0 };

  function feedCalibration(lm, now) {
    var nose = lm[1];
    if (!calib.t0) calib.t0 = now;
    calib.sx += nose.x;
    calib.sy += nose.y;
    calib.n++;
    var left = Math.ceil((CALIB_MS - (now - calib.t0)) / 1000);
    el.msg.innerHTML = '<span class="big">' + Math.max(1, left) + '</span><span>Look straight at the camera…</span>';
    if (now - calib.t0 >= CALIB_MS && calib.n >= 3) {
      baseX = calib.sx / calib.n;
      baseY = calib.sy / calib.n;
      phase = 'countdown';
      countdownAt = now;
    }
  }

  var countdownAt = 0;

  function feedCountdown(now) {
    var left = Math.ceil(COUNTDOWN_S - (now - countdownAt) / 1000);
    if (left > 0) {
      el.msg.innerHTML = '<span class="big">' + left + '</span>';
    } else {
      el.msg.className = 'msg';
      phase = 'playing';
      resetGame();
      showBanner(0);
    }
  }

  function endGame() {
    phase = 'over';
    el.hint.className = 'hint';
    el.resultTitle.textContent = hits === 0 ? 'PERFECT!' : 'GAME OVER';
    el.resultText.textContent = 'You dodged ' + dodged + ' of ' + TOTAL + ' walls — ' + hits + ' hit you.';
    el.resultScreen.hidden = false;
    el.msg.className = 'msg';
  }

  function restart() {
    el.resultScreen.hidden = true;
    phase = 'countdown';
    countdownAt = performance.now();
    el.msg.className = 'msg on';
  }

  // ---- main loop ---------------------------------------------------------

  var lastTs = 0;

  function loop(ts) {
    requestAnimationFrame(loop);

    var dt = lastTs ? Math.min(0.05, (ts - lastTs) / 1000) : 0;
    lastTs = ts;

    // camera frame → landmarks
    if (landmarker && el.video.readyState >= 2 && el.video.currentTime !== lastVideoTime) {
      lastVideoTime = el.video.currentTime;
      tsMono = Math.max(tsMono + 1, Math.floor(ts));
      var res;
      try { res = landmarker.detectForVideo(el.video, tsMono); } catch (e) { console.error(e); res = null; }
      var lm = res && res.faceLandmarks && res.faceLandmarks[0];
      if (lm) {
        if (phase === 'calibrating') feedCalibration(lm, ts);
        else readHead(lm);
      } else if (phase === 'calibrating') {
        el.msg.innerHTML = '<span>Chehra camera ke saamne lao…</span>';
      }
    }

    if (phase === 'countdown') feedCountdown(ts);
    if (phase === 'playing') update(dt);

    if (shake > 0) shake = Math.max(0, shake - dt * 3);
    if (bannerUntil && ts > bannerUntil) { el.banner.className = 'banner'; bannerUntil = 0; }
    if (msgUntil && ts > msgUntil) { el.msg.className = 'msg'; msgUntil = 0; }

    draw();
  }

  // ---- boot --------------------------------------------------------------

  el.startBtn.addEventListener('click', startGame);
  el.againBtn.addEventListener('click', restart);

  resize();
  renderDots();
  el.stamp.textContent = 'twsens game v' + VERSION + ' · ' + BUILD;
  requestAnimationFrame(loop);

  // debug / test hooks
  window.twsensGame = {
    get state() {
      return {
        phase: phase, hits: hits, dodged: dodged, lean: lean, duck: duck,
        walls: walls.length, nextWall: nextWall, headX: headX, headY: headY,
        baseX: baseX, baseY: baseY
      };
    },
    get walls() {
      return walls.map(function (w) { return { index: w.index, z: w.z, gap: w.gap, resolved: w.resolved }; });
    },
    set override(v) { overrideInput = v; },
    get override() { return overrideInput; },
    tick: function (dt) { if (phase === 'playing') update(dt); },
    start: startGame
  };
})();

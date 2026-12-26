/*
 * game.js — twsens "dodge the walls" game.
 * You run down a neon corridor: 100 red walls come at you. Lean left / right,
 * stay centre, or lift your head up to jump, to get through the gap.
 */
(function () {
  'use strict';

  var VERSION = '10.0.0';
  var BUILD = '2026-12-26 17:40 IST';

  var VISION_URL = 'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.5.0/vision_bundle.mjs';
  var WASM_URL = 'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.5.0/wasm';
  var MODEL_URL = 'https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task';

  // ---- tuning ------------------------------------------------------------

  var TOTAL = 100;           // walls in one run
  var W = 1.18, H = 1.62;    // corridor half width / half height (world units)
  var Z_FAR = 24;            // distance at which a new wall appears
  var SPACING = 6.0;         // distance between walls
  var HIT_Z = 1.1;           // a wall is judged when it is right at you
  var GONE_Z = 0.3;          // past this it has gone through you
  var RING_STEP = 1.3;       // corridor rings (the "speed" lines)
  var LEAN_TH = 0.035;       // normalised head shift to count as a lean
  var JUMP_TH = 0.035;       // normalised head lift to count as a jump
  var CALIB_MS = 3000;       // straight-ahead centre, measured after Start
  var COUNTDOWN_S = 3;
  var DETECT_MS = 45;        // head detection ~22 times a second: fast moves register at once
  var GAP_MOVE_Z = 5.6;      // level 3+: the gap jumps when the wall gets this close
  var GAP_MOVE_MS = 1200;    // how long the "gap moved" effect lasts
  var GAP_SLIDE_MS = 420;    // the hole slides from the old spot to the new one
  var GAP_BURST_MS = 750;    // shockwave rings

  // +1% speed for every 5% of the walls PASSED (a hit does not count, so the
  // speed stays where it was when you failed). Hard cap: +50% in total.
  var SPEED_BASE = 2.1, SPEED_MAX_GAIN = 0.5;
  function speedNow() {
    var step = Math.max(1, TOTAL * 0.05);
    var steps = Math.floor(dodged / step);
    var gain = Math.min(SPEED_MAX_GAIN, steps * 0.01);
    return SPEED_BASE * (1 + gain);
  }

  // the last 5 walls are "reverse" walls: the camera is inverted there
  var REVERSE_FROM = TOTAL - 4;      // walls 96..100
  function isReverse(index) { return index >= REVERSE_FROM; }

  // "SUPER FAST!" band: walls 81..95, each wall randomly 1.5x - 1.7x speed.
  // It stops before the reverse 5% (96..100), where the normal speed comes back.
  var SUPER_FAST_FROM = 81;
  var SUPER_FAST_TO = REVERSE_FROM - 1;   // 95
  var SUPER_FAST_MIN = 1.5, SUPER_FAST_MAX = 1.7;
  function isSuperFast(index) { return index >= SUPER_FAST_FROM && index <= SUPER_FAST_TO; }

  var LEVELS = [
    { name: 'LEVEL 1', sub: 'DODGE THE WALLS', gapMoves: false, from: 1 },
    { name: 'LEVEL 2', sub: 'FASTER!', gapMoves: false, from: 21 },
    { name: 'LEVEL 3', sub: 'THE GAP MOVES!', gapMoves: true, from: 51 },
    { name: 'FINAL 15', sub: 'SUPER FAST!', gapMoves: false, from: 81 }
  ];
  // the gap only moves inside level 3 (walls 51-80 of 100: 30 walls), so it is
  // gone for the last 20% and it is never on together with a reverse wall
  function gapMovesAt(index) {
    return LEVELS[levelOf(index)].gapMoves && !isReverse(index);
  }
  // the corridor neon colour changes with the level, like the video
  var THEMES = [
    { ring: '80, 255, 170', head: '#8ef7c4' },
    { ring: '80, 200, 255', head: '#3ec8ff' },
    { ring: '170, 120, 255', head: '#a78bfa' },
    { ring: '190, 150, 255', head: '#ffd23f' }
  ];
  function levelOf(index) {
    if (index >= LEVELS[3].from) return 3;
    if (index >= LEVELS[2].from) return 2;
    if (index >= LEVELS[1].from) return 1;
    return 0;
  }
  function levelRange(lv) {
    var from = LEVELS[lv].from;
    var to = lv < 3 ? LEVELS[lv + 1].from - 1 : TOTAL;
    return { from: from, to: to };
  }

  var HINTS = { left: 'LEAN LEFT', right: 'LEAN RIGHT', center: 'STAY CENTER', jump: 'JUMP' };
  var ARROWS = { left: '←', right: '→', center: '•', jump: '↑' };

  // ---- DOM ---------------------------------------------------------------

  var $ = function (id) { return document.getElementById(id); };
  var el = {
    stage: $('stage'), canvas: $('view'), video: $('video'),
    wallCount: $('wallCount'), hits: $('hits'), passed: $('passedCount'), progressFill: $('progressFill'),
    levelHead: $('levelHead'), lh1: $('lh1'), lh2: $('lh2'), dots: $('dots'),
    introTitle: $('introTitle'), youTarget: $('youTarget'), revTag: $('revTag'),
    cue: $('cue'), hint: $('hint'), hintArrow: $('hintArrow'), timeFill: $('timeFill'),
    msg: $('msg'),
    camWrap: $('camWrap'), leanDot: $('leanDot'), youDot: $('youDot'), youJump: $('youJump'),
    startScreen: $('startScreen'), startBtn: $('startBtn'), loadNote: $('loadNote'),
    resultScreen: $('resultScreen'), resultHits: $('resultHits'),
    tier0: $('tier0'), tier1: $('tier1'), tier2: $('tier2'),
    resultText: $('resultText'), againBtn: $('againBtn'), stamp: $('stamp')
  };
  var ctx = el.canvas.getContext('2d');

  // ---- state -------------------------------------------------------------

  var phase = 'idle';   // idle | loading | calibrating | countdown | playing | over
  var walls = [];
  var nextWall = 0;
  var hits = 0, dodged = 0;
  var lean = 0;         // -1 left, 0 centre, +1 right
  var up = false;       // head lifted = jump
  var headX = 0.5, headY = 0.5;        // raw nose position, 0..1
  var baseX = 0.5, baseY = 0.5;        // calibrated centre
  var sideways = 0;                     // smoothed, + = leaning right
  var camX = 0, camXTarget = 0, camY = 0, roll = 0;     // camera sway
  var camZ = 0;                         // how far down the corridor we are
  var shake = 0;
  var msgUntil = 0;
  var levelShown = -1;
  var hintShown = '';
  var moveFlashUntil = 0;
  var barShown = -1;
  var overrideInput = null;             // { lean, up } — test hook
  var nearestWall = null;                // only this wall shows the green outline
  var reverseNow = false;                // reverse walls: the camera is inverted
  var jumpAnim = 0, jumpVel = 0;        // spring for the jump camera
  var focalNow = 0;                     // FOCAL with the jump zoom
  var paused = false;                    // test hook: freeze the simulation

  var CW = 0, CH = 0, cx = 0, cy = 0, FOCAL = 0;
  var backdrop = document.createElement('canvas');

  // ---- sound -------------------------------------------------------------

  var audio = null;

  function initAudio() {
    if (audio) return;
    var AC = window.AudioContext || window.webkitAudioContext;
    if (!AC) return;
    try { audio = new AC(); } catch (e) { audio = null; }
  }

  function tone(freq, dur, type, vol, slideTo, delay) {
    if (!audio) return;
    try {
      if (audio.state === 'suspended') audio.resume();
      var t0 = audio.currentTime + (delay || 0);
      var o = audio.createOscillator();
      var g = audio.createGain();
      o.type = type || 'sine';
      o.frequency.setValueAtTime(freq, t0);
      if (slideTo) o.frequency.exponentialRampToValueAtTime(slideTo, t0 + dur);
      g.gain.setValueAtTime(0.0001, t0);
      g.gain.exponentialRampToValueAtTime(vol || 0.1, t0 + 0.012);
      g.gain.exponentialRampToValueAtTime(0.0001, t0 + dur);
      o.connect(g); g.connect(audio.destination);
      o.start(t0); o.stop(t0 + dur + 0.03);
    } catch (e) { /* audio is a nice-to-have */ }
  }

  function noiseBurst(dur, vol, from, to) {
    if (!audio) return;
    try {
      if (audio.state === 'suspended') audio.resume();
      var t0 = audio.currentTime;
      var len = Math.floor(audio.sampleRate * dur);
      var buf = audio.createBuffer(1, len, audio.sampleRate);
      var d = buf.getChannelData(0);
      for (var i = 0; i < len; i++) d[i] = (Math.random() * 2 - 1) * (1 - i / len);
      var src = audio.createBufferSource(); src.buffer = buf;
      var f = audio.createBiquadFilter(); f.type = 'bandpass'; f.Q.value = 1.1;
      f.frequency.setValueAtTime(from || 400, t0);
      f.frequency.exponentialRampToValueAtTime(to || 2400, t0 + dur);
      var g = audio.createGain(); g.gain.value = vol || 0.12;
      src.connect(f); f.connect(g); g.connect(audio.destination);
      src.start(t0);
    } catch (e) { /* ignore */ }
  }

  var sfx = {
    pass: function () { tone(760, 0.09, 'triangle', 0.09, 1200); },
    hit: function () { tone(190, 0.35, 'sawtooth', 0.14, 55); },
    jump: function () { tone(300, 0.2, 'sine', 0.11, 780); },
    move: function () { noiseBurst(0.32, 0.13, 320, 2800); },
    level: function () {
      tone(523, 0.12, 'triangle', 0.09, 0, 0);
      tone(659, 0.12, 'triangle', 0.09, 0, 0.11);
      tone(784, 0.2, 'triangle', 0.11, 0, 0.22);
    },
    tick: function () { tone(660, 0.08, 'square', 0.06); },
    go: function () { tone(880, 0.22, 'square', 0.09); },
    end: function () { tone(392, 0.25, 'triangle', 0.1, 0, 0); tone(523, 0.35, 'triangle', 0.1, 0, 0.22); }
  };

  // ---- mediapipe ---------------------------------------------------------

  var landmarker = null, stream = null, lastDetect = 0, modelReady = false;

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
    var dpr = Math.min(1.75, window.devicePixelRatio || 1);
    el.canvas.width = Math.max(1, Math.round(r.width * dpr));
    el.canvas.height = Math.max(1, Math.round(r.height * dpr));
    CW = el.canvas.width;
    CH = el.canvas.height;
    cx = CW / 2;
    cy = CH * 0.46;
    FOCAL = CH * 0.42;
    paintBackdrop();
  }
  window.addEventListener('resize', resize);

  function paintBackdrop() {
    backdrop.width = CW;
    backdrop.height = CH;
    var b = backdrop.getContext('2d');
    var g = b.createRadialGradient(cx, cy, CH * 0.05, cx, cy, CH * 0.75);
    g.addColorStop(0, '#0a3a26');
    g.addColorStop(0.45, '#04201a');
    g.addColorStop(1, '#010805');
    b.fillStyle = g;
    b.fillRect(0, 0, CW, CH);
  }

  // ---- walls -------------------------------------------------------------

  function pickGap(index, prevGap) {
    if (index === 1) return 'right';
    if (index === 2) return 'jump';
    if (index === 3) return 'left';
    var bag = isReverse(index)
      ? ['left', 'left', 'right', 'right', 'center']
      : ['left', 'left', 'right', 'right', 'center', 'jump'];
    var g = bag[Math.floor(Math.random() * bag.length)];
    var guard = 0;
    while (g === prevGap && guard++ < 5) g = bag[Math.floor(Math.random() * bag.length)];
    return g;
  }

  function spawnWall(index, dist) {
    var prev = walls.length ? walls[walls.length - 1].gap : null;
    walls.push({
      index: index,
      worldZ: camZ + (dist === undefined ? Z_FAR : dist),
      gap: pickGap(index, prev),
      moved: false,
      resolved: false,
      hit: false,
      mul: isSuperFast(index) ? SUPER_FAST_MIN + Math.random() * (SUPER_FAST_MAX - SUPER_FAST_MIN) : 1
    });
  }

  var introUntil = 0;

  function resetGame() {
    introUntil = performance.now() + 1600;
    el.introTitle.className = 'intro-title on';
    walls = [];
    nextWall = 1;
    hits = 0;
    dodged = 0;
    shake = 0;
    levelShown = -1;
    hintShown = '';
    barShown = -1;
    nearestWall = null;
    reverseNow = false;
    spawnWall(nextWall++, Z_FAR - 6);
    updateHud();
  }

  function currentSpeed() {
    for (var i = 0; i < walls.length; i++) {
      if (!walls[i].resolved) return speedNow() * (walls[i].mul || 1);
    }
    return speedNow();
  }

  // am I currently in the right spot for this gap?
  function inGap(gap, index) {
    var l = isReverse(index) ? -lean : lean;   // reverse walls swap left and right
    if (gap === 'left') return l === -1;
    if (gap === 'right') return l === 1;
    if (gap === 'jump') return up;
    return l === 0 && !up;
  }

  function judge(w) {
    var ok = inGap(w.gap, w.index);

    if (ok) {
      dodged++;
      sfx.pass();
    } else {
      hits++;
      w.hit = true;
      shake = 1;
      sfx.hit();
      if (navigator.vibrate) { try { navigator.vibrate(70); } catch (e) { /* ignore */ } }
      showMsg('HIT!', 450);
    }
    updateHud();
  }

  function update(dt) {
    if (overrideInput) { lean = overrideInput.lean; up = !!overrideInput.up; }

    var speed = currentSpeed();
    camZ += speed * dt;

    for (var i = 0; i < walls.length; i++) {
      var w = walls[i];
      var d = w.worldZ - camZ;

      // level 3+: the gap jumps to another spot when the wall is close
      if (!w.moved && gapMovesAt(w.index) && d <= GAP_MOVE_Z) {
        var options = ['left', 'right', 'center', 'jump'].filter(function (g) { return g !== w.gap; });
        var other = options[Math.floor(Math.random() * options.length)];
        w.prevGap = w.gap;
        w.gap = other;
        w.moved = true;
        w.movedAt = performance.now();
        moveFlashUntil = w.movedAt + GAP_MOVE_MS;
        shake = Math.max(shake, 0.35);
        sfx.move();
        hintShown = '';   // force the hint text to refresh
      }

      if (!w.resolved && d <= HIT_Z) {
        w.resolved = true;
        judge(w);
      }
    }

    // walls that went past the camera are gone
    walls = walls.filter(function (w) { return w.worldZ - camZ > GONE_Z; });

    // spawn the next wall once the last one has moved on
    if (nextWall <= TOTAL) {
      var lastDist = walls.length ? walls[walls.length - 1].worldZ - camZ : Z_FAR;
      if (walls.length === 0 || lastDist <= Z_FAR - SPACING) spawnWall(nextWall++);
    }

    // level banner + hint + timing bar for the wall we are about to reach
    var nearest = null;
    for (var j = 0; j < walls.length; j++) {
      if (!walls[j].resolved) { nearest = walls[j]; break; }
    }
    nearestWall = nearest;
    reverseNow = !!nearest && isReverse(nearest.index);

    if (nearest) {
      var nd = nearest.worldZ - camZ;
      var lv = levelOf(nearest.index);
      if (lv !== levelShown) { levelShown = lv; showBanner(lv); }
      setCue(nearest.gap, nd);
      setTarget(nearest.gap);
      setReverse(isReverse(nearest.index));
    } else {
      setCue(null, 0);
      setTarget(null);
    }

    // finished?
    if (nextWall > TOTAL && walls.length === 0) endGame();
  }

  // reverse walls: show a clear REVERSE tag
  var reverseShown = false;
  function setReverse(on) {
    if (on === reverseShown) return;
    reverseShown = on;
    el.revTag.className = 'rev-tag' + (on ? ' on' : '');
    if (on) { showMsg('REVERSE!', 900); sfx.level(); }
  }

  // green dot on the YOU track: where the gap is, so you know where to go
  var targetShown = '';
  function setTarget(gap) {
    if (gap === targetShown) return;
    targetShown = gap || '';
    var left = gap === 'left' ? 4 : gap === 'right' ? 96 : 50;
    el.youTarget.style.left = left + '%';
    el.youTarget.style.opacity = gap ? '1' : '0';
  }

  // ---- cue: hint text + timing bar ---------------------------------------

  function setCue(gap, dist) {
    if (!gap) {
      if (hintShown !== '') {
        el.cue.className = 'cue';
        hintShown = '';
        barShown = -1;
      }
      return;
    }
    var text = HINTS[gap];
    if (text !== hintShown) {
      hintShown = text;
      el.hint.textContent = text;
      el.hintArrow.textContent = ARROWS[gap];
    }
    // the bar fills up as the wall gets close: full = the moment of truth
    var p = Math.max(0, Math.min(1, (14 - dist) / (14 - HIT_Z)));
    var pct = Math.round(p * 100);
    if (pct !== barShown) {
      barShown = pct;
      el.timeFill.style.width = pct + '%';
    }
    var cls = 'cue on' + (gap === 'center' ? ' center' : gap === 'jump' ? ' jump' : '') + (p > 0.72 ? ' now' : '') + (performance.now() < moveFlashUntil ? ' moved' : '');
    if (el.cue.className !== cls) el.cue.className = cls;
  }

  // ---- HUD ---------------------------------------------------------------

  function updateHud() {
    var done = dodged + hits;
    el.hits.textContent = 'HITS ' + hits;
    el.wallCount.textContent = 'WALL ' + Math.min(done + 1, TOTAL) + ' OF ' + TOTAL;
    el.passed.textContent = 'PASSED ' + dodged;
    el.progressFill.style.width = (done / TOTAL * 100).toFixed(1) + '%';
    updateDots();
  }

  function showBanner(lv) {
    var L = LEVELS[lv];
    el.lh1.textContent = L.name;
    el.lh2.textContent = L.sub;
    el.lh2.style.color = THEMES[lv].head;
    el.lh2.style.textShadow = '0 0 26px ' + THEMES[lv].head + '88';
    el.levelHead.className = 'level-head pop';
    setTimeout(function () { el.levelHead.className = 'level-head'; }, 650);
    renderDots(lv);
    if (lv > 0) sfx.level();
  }

  // one dot per wall of the current level, like the video's row of dots
  function renderDots(lv) {
    var r = levelRange(lv);
    el.dots.innerHTML = '';
    for (var i = r.from; i <= r.to; i++) {
      var d = document.createElement('div');
      d.className = 'dot';
      d.dataset.i = i;
      el.dots.appendChild(d);
    }
  }

  function updateDots() {
    var done = dodged + hits;
    var kids = el.dots.children;
    for (var i = 0; i < kids.length; i++) {
      var n = Number(kids[i].dataset.i);
      kids[i].className = 'dot' + (n <= done ? ' done' : '') + (n === done + 1 ? ' now' : '');
    }
  }

  function showMsg(text, ms, boom) {
    el.msg.innerHTML = '<span class="big' + (boom ? ' boom' : '') + '">' + text + '</span>';
    el.msg.className = 'msg on';
    msgUntil = performance.now() + (ms || 900);
  }

  // ---- drawing -----------------------------------------------------------

  function proj(x, y, z) {
    var s = (focalNow || FOCAL) / Math.max(z, 0.05);
    return { x: cx + (x - camX) * s, y: cy + (y - camY) * s, s: s };
  }

  function easeOutBack(t) {
    var c1 = 1.70158, c3 = c1 + 1;
    return 1 + c3 * Math.pow(t - 1, 3) + c1 * Math.pow(t - 1, 2);
  }

  // The gap as it should be drawn right now: while the move animation runs it
  // slides from the old column to the new one.
  function gapRectNow(w) {
    var to = gapRect(w.gap);
    if (!w.movedAt || !w.prevGap) return to;
    var t = Math.min(1, (performance.now() - w.movedAt) / GAP_SLIDE_MS);
    if (t >= 1) return to;
    var from = gapRect(w.prevGap);
    var k = easeOutBack(t);
    function mix(a, b) { return a + (b - a) * k; }
    return {
      x0: Math.max(-W, mix(from.x0, to.x0)),
      x1: Math.min(W, mix(from.x1, to.x1)),
      y0: Math.max(-H, mix(from.y0, to.y0)),
      y1: Math.min(H, mix(from.y1, to.y1))
    };
  }

  // The wall is a 3 x 3 grid of tiles. The gap is:
  //   left / center / right -> that column (3 tiles)
  //   jump                  -> the top two rows (you lift your head and go over)
  var CW3 = (2 * W) / 3, CH3 = (2 * H) / 3;

  function cellRect(c, r) {
    return { x0: -W + c * CW3, x1: -W + (c + 1) * CW3, y0: -H + r * CH3, y1: -H + (r + 1) * CH3 };
  }

  function gapRect(gap) {
    if (gap === 'left') return { x0: -W, x1: -W + CW3, y0: -H, y1: H };
    if (gap === 'center') return { x0: -CW3 / 2, x1: CW3 / 2, y0: -H, y1: H };
    if (gap === 'right') return { x0: W - CW3, x1: W, y0: -H, y1: H };
    if (gap === 'jump') return { x0: -W, x1: W, y0: -H, y1: -H + 2 * CH3 };
    return { x0: -W, x1: -W + CW3, y0: -H, y1: H };   // fallback: left column
  }


  function drawCorridor() {
    var nz = 0.4, fz = 60;
    var th = curTheme();

    // floor
    var nl = proj(-W, H, nz), nr = proj(W, H, nz), fl = proj(-W, H, fz), fr = proj(W, H, fz);
    var fg = ctx.createLinearGradient(0, cy, 0, CH);
    fg.addColorStop(0, '#03211a');
    fg.addColorStop(1, '#073b2a');
    ctx.fillStyle = fg;
    ctx.beginPath();
    ctx.moveTo(nl.x, nl.y); ctx.lineTo(fl.x, fl.y); ctx.lineTo(fr.x, fr.y); ctx.lineTo(nr.x, nr.y);
    ctx.closePath(); ctx.fill();

    // ceiling
    var cl = proj(-W, -H, nz), cr = proj(W, -H, nz), cfl = proj(-W, -H, fz), cfr = proj(W, -H, fz);
    ctx.fillStyle = '#021610';
    ctx.beginPath();
    ctx.moveTo(cl.x, cl.y); ctx.lineTo(cfl.x, cfl.y); ctx.lineTo(cfr.x, cfr.y); ctx.lineTo(cr.x, cr.y);
    ctx.closePath(); ctx.fill();

    // side walls
    for (var s = -1; s <= 1; s += 2) {
      var a = proj(s * W, -H, nz), b = proj(s * W, H, nz);
      var c = proj(s * W, H, fz), d = proj(s * W, -H, fz);
      var wg = ctx.createLinearGradient(a.x, 0, c.x, 0);
      wg.addColorStop(0, '#073a27');
      wg.addColorStop(1, '#021a12');
      ctx.fillStyle = wg;
      ctx.beginPath();
      ctx.moveTo(a.x, a.y); ctx.lineTo(d.x, d.y); ctx.lineTo(c.x, c.y); ctx.lineTo(b.x, b.y);
      ctx.closePath(); ctx.fill();
    }

    // seams scrolling past with camZ: floor, ceiling and both side walls
    var first = Math.ceil(camZ / RING_STEP) * RING_STEP;
    ctx.strokeStyle = 'rgba(' + th.ring + ', 0.20)';
    ctx.lineWidth = Math.max(1, CW / 560);
    ctx.beginPath();
    for (var wz = first; wz < camZ + 30; wz += RING_STEP) {
      var z = wz - camZ;
      if (z < 0.4) continue;
      var f1 = proj(-W, H, z), f2 = proj(W, H, z);
      ctx.moveTo(f1.x, f1.y); ctx.lineTo(f2.x, f2.y);           // floor
      var c1 = proj(-W, -H, z), c2 = proj(W, -H, z);
      ctx.moveTo(c1.x, c1.y); ctx.lineTo(c2.x, c2.y);           // ceiling
      var l1 = proj(-W, -H, z), l2 = proj(-W, H, z);
      ctx.moveTo(l1.x, l1.y); ctx.lineTo(l2.x, l2.y);           // left wall
      var r1 = proj(W, -H, z), r2 = proj(W, H, z);
      ctx.moveTo(r1.x, r1.y); ctx.lineTo(r2.x, r2.y);           // right wall
    }
    ctx.stroke();

    // floor rails + ceiling rails (three columns, like the video's tiles)
    ctx.beginPath();
    for (var i = 0; i < 5; i++) {
      var x = -W + (2 * W) * i / 4;
      var a1 = proj(x, H, 0.4), a2 = proj(x, H, 30);
      ctx.moveTo(a1.x, a1.y); ctx.lineTo(a2.x, a2.y);
      var b1 = proj(x, -H, 0.4), b2 = proj(x, -H, 30);
      ctx.moveTo(b1.x, b1.y); ctx.lineTo(b2.x, b2.y);
    }
    // side wall mid seam
    var m1 = proj(-W, 0, 0.4), m2 = proj(-W, 0, 30);
    ctx.moveTo(m1.x, m1.y); ctx.lineTo(m2.x, m2.y);
    var m3 = proj(W, 0, 0.4), m4 = proj(W, 0, 30);
    ctx.moveTo(m3.x, m3.y); ctx.lineTo(m4.x, m4.y);
    ctx.stroke();

    // bright corner lines (the neon edges of the corridor)
    ctx.strokeStyle = 'rgba(' + th.ring + ', 0.75)';
    ctx.lineWidth = Math.max(1.5, CW / 300);
    ctx.beginPath();
    var corners = [[-W, H], [W, H], [-W, -H], [W, -H]];
    for (var k = 0; k < corners.length; k++) {
      var p1 = proj(corners[k][0], corners[k][1], 0.4);
      var p2 = proj(corners[k][0], corners[k][1], 40);
      ctx.moveTo(p1.x, p1.y); ctx.lineTo(p2.x, p2.y);
    }
    ctx.stroke();
  }


  function curTheme() { return THEMES[levelShown >= 0 ? levelShown : 0]; }

  function drawRing(d) {
    var a = proj(-W, -H, d), b = proj(W, H, d);
    var alpha = Math.max(0.06, Math.min(0.75, 1.35 - d / 16));
    ctx.strokeStyle = 'rgba(' + curTheme().ring + ', ' + alpha.toFixed(3) + ')';
    ctx.lineWidth = Math.max(1.2, 9 / d);
    ctx.strokeRect(a.x, a.y, b.x - a.x, b.y - a.y);
  }

  function drawTile(r, d, hit, good) {
    var a = proj(r.x0, r.y0, d), b = proj(r.x1, r.y1, d);
    var x = a.x, y = a.y, w = b.x - a.x, h = b.y - a.y;
    if (w < 0.5 || h < 0.5) return;

    // small inset so the tiles read as separate blocks
    var inset = Math.min(w, h) * 0.03;
    x += inset; y += inset; w -= inset * 2; h -= inset * 2;

    ctx.save();
    ctx.beginPath(); ctx.rect(x, y, w, h); ctx.clip();

    ctx.fillStyle = hit ? '#5c0a1c' : '#8d0f2e';
    ctx.fillRect(x, y, w, h);

    ctx.strokeStyle = hit ? 'rgba(255, 90, 120, 0.25)' : 'rgba(255, 110, 150, 0.42)';
    ctx.lineWidth = Math.max(2, h / 22);
    var step = Math.max(8, h / 11);
    ctx.beginPath();
    for (var i = x - h; i < x + w + h; i += step) {
      ctx.moveTo(i, y + h); ctx.lineTo(i + h, y);
    }
    ctx.stroke();

    // top shine
    var g = ctx.createLinearGradient(x, y, x, y + h);
    g.addColorStop(0, 'rgba(255, 255, 255, 0.22)');
    g.addColorStop(0.45, 'rgba(255, 255, 255, 0)');
    ctx.fillStyle = g;
    ctx.fillRect(x, y, w, h);

    ctx.restore();

    // white rounded outline, like the video's tiles
    var rad = Math.min(w, h) * 0.1;
    ctx.strokeStyle = hit ? '#ff3d6e' : (good ? '#38ff9a' : 'rgba(255, 235, 245, 0.85)');
    ctx.lineWidth = Math.max(1.2, Math.min(w, h) / 40) * (good ? 1.5 : 1);
    roundRect(x, y, w, h, rad);
    ctx.stroke();
  }

  function roundRect(x, y, w, h, r) {
    r = Math.min(r, w / 2, h / 2);
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.lineTo(x + w - r, y); ctx.quadraticCurveTo(x + w, y, x + w, y + r);
    ctx.lineTo(x + w, y + h - r); ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
    ctx.lineTo(x + r, y + h); ctx.quadraticCurveTo(x, y + h, x, y + h - r);
    ctx.lineTo(x, y + r); ctx.quadraticCurveTo(x, y, x + r, y);
    ctx.closePath();
  }

  function drawWall(w, d) {
    var g = gapRectNow(w);
    var good = (w === nearestWall) && !w.resolved && inGap(w.gap, w.index);

    // 3 x 3 tiles; a tile whose centre is inside the gap is left out
    for (var rr = 0; rr < 3; rr++) {
      for (var cc = 0; cc < 3; cc++) {
        var t = cellRect(cc, rr);
        var tcx = (t.x0 + t.x1) / 2, tcy = (t.y0 + t.y1) / 2;
        if (tcx > g.x0 && tcx < g.x1 && tcy > g.y0 && tcy < g.y1) continue;
        drawTile(t, d, w.hit, good);
      }
    }

    // yellow frame around the opening
    var g0 = proj(g.x0, g.y0, d), g1 = proj(g.x1, g.y1, d);
    var lw = Math.max(2, 22 / d);
    var movedFor = w.movedAt ? performance.now() - w.movedAt : 1e9;
    var movedHot = movedFor < GAP_MOVE_MS;

    if (movedHot) {
      // the gap just jumped: pulsing cyan/white ring so you cannot miss it
      var pulse = 0.5 + 0.5 * Math.sin(movedFor / 70);
      ctx.strokeStyle = 'rgba(160, 245, 255, ' + (0.35 + 0.45 * pulse).toFixed(2) + ')';
      ctx.lineWidth = lw * (2.2 + 2.2 * pulse);
      ctx.strokeRect(g0.x, g0.y, g1.x - g0.x, g1.y - g0.y);
      ctx.strokeStyle = '#eaffff';
      ctx.lineWidth = lw * 0.8;
      ctx.strokeRect(g0.x, g0.y, g1.x - g0.x, g1.y - g0.y);

      // shockwave rings flying out of the new opening
      if (movedFor < GAP_BURST_MS) {
        var bcx = (g0.x + g1.x) / 2, bcy = (g0.y + g1.y) / 2;
        var bw = (g1.x - g0.x) / 2, bh = (g1.y - g0.y) / 2;
        for (var k = 0; k < 3; k++) {
          var u = (movedFor / GAP_BURST_MS) - k * 0.16;
          if (u <= 0 || u >= 1) continue;
          var f = 1 + u * 0.85;
          ctx.strokeStyle = 'rgba(190, 250, 255, ' + ((1 - u) * 0.75).toFixed(3) + ')';
          ctx.lineWidth = lw * (1.6 - u);
          ctx.strokeRect(bcx - bw * f, bcy - bh * f, bw * 2 * f, bh * 2 * f);
        }

        // sparks shooting out of the opening
        var seed = w.index * 97;
        for (var sp = 0; sp < 10; sp++) {
          var ang = (seed + sp * 37) % 360 * Math.PI / 180;
          var dist = movedFor / GAP_BURST_MS;
          var sx = bcx + Math.cos(ang) * bw * (1 + dist * 1.6);
          var sy = bcy + Math.sin(ang) * bh * (1 + dist * 1.6);
          ctx.fillStyle = 'rgba(220, 255, 255, ' + ((1 - dist) * 0.85).toFixed(3) + ')';
          ctx.beginPath();
          ctx.arc(sx, sy, Math.max(1.5, lw * (1.3 - dist)), 0, Math.PI * 2);
          ctx.fill();
        }
      }
    } else {
      var frame = good ? '#38ff9a' : '#ffd23f';
      ctx.strokeStyle = good ? 'rgba(56, 255, 154, 0.4)' : 'rgba(255, 210, 63, 0.35)';
      ctx.lineWidth = lw * 2.4;
      ctx.strokeRect(g0.x, g0.y, g1.x - g0.x, g1.y - g0.y);
      ctx.strokeStyle = frame;
      ctx.lineWidth = lw;
      ctx.strokeRect(g0.x, g0.y, g1.x - g0.x, g1.y - g0.y);
    }

    // outer frame
    var o0 = proj(-W, -H, d), o1 = proj(W, H, d);
    ctx.strokeStyle = 'rgba(255, 120, 160, 0.55)';
    ctx.lineWidth = Math.max(1, 8 / d);
    ctx.strokeRect(o0.x, o0.y, o1.x - o0.x, o1.y - o0.y);
  }

  function draw(ts) {
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.drawImage(backdrop, 0, 0);

    ctx.save();
    var ox = 0, oy = 0;
    if (shake > 0.01) {
      ox = (Math.random() - 0.5) * 22 * shake;
      oy = (Math.random() - 0.5) * 22 * shake;
    }
    ctx.translate(cx + ox, cy + oy);
    ctx.rotate(roll);
    ctx.translate(-cx, -cy);

    drawCorridor();

    // rings and walls together, far to near
    var items = [];
    var first = Math.ceil((camZ + 0.45) / RING_STEP) * RING_STEP;
    for (var wz = first; wz < camZ + 34; wz += RING_STEP) items.push({ d: wz - camZ, ring: true });
    for (var i = 0; i < walls.length; i++) {
      var wd = walls[i].worldZ - camZ;
      if (wd > 0.35) items.push({ d: wd, wall: walls[i] });
    }
    items.sort(function (a, b) { return b.d - a.d; });
    for (var k = 0; k < items.length; k++) {
      if (items[k].ring) drawRing(items[k].d); else drawWall(items[k].wall, items[k].d);
    }

    ctx.restore();
  }

  // ---- camera / head input ----------------------------------------------

  // a stable point on the face: average of nose tip, between the eyes and chin
  function facePointY(lm) {
    return (lm[1].y + lm[168].y + lm[152].y) / 3;
  }

  var liftSm = 0;

  function readHead(lm, dt) {
    var nose = lm[1];
    headX = nose.x;
    headY = facePointY(lm);

    var dx = headX - baseX;     // + = image right = player's left
    var dy = headY - baseY;     // + = down
    var raw = -dx;              // + = player leaning right

    var lift = baseY - headY;   // + = head raised
    liftSm += (lift - liftSm) * Math.min(1, dt * 18);

    if (overrideInput) {
      lean = overrideInput.lean;
      up = !!overrideInput.up;
      sideways = overrideInput.lean * 0.1;
    } else {
      lean = raw > LEAN_TH ? 1 : (raw < -LEAN_TH ? -1 : 0);
      var wasUp = up;
      if (up) up = liftSm > JUMP_TH * 0.4; else up = liftSm > JUMP_TH;   // hysteresis, no chatter
      if (up && !wasUp) sfx.jump();
      sideways = raw;   // no smoothing: a fast lean is seen on the very next sample
    }

    // camera follows the head: lean right -> camera slides right and rolls
    var dir = reverseNow ? -sideways : sideways;   // reverse walls invert the camera
    camXTarget = Math.max(-0.82, Math.min(0.82, dir * 11));
    roll = Math.max(-0.22, Math.min(0.22, dir * 1.9));

    el.leanDot.style.left = (50 + Math.max(-1, Math.min(1, sideways / 0.12)) * 50).toFixed(1) + '%';
    el.youDot.style.left = (50 + Math.max(-1, Math.min(1, (reverseNow ? -sideways : sideways) / LEAN_TH)) * 50).toFixed(1) + '%';
    el.youJump.className = 'you-jump' + (up ? ' on' : '');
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

  var calib = { t0: 0, sx: 0, sy: 0, n: 0 };
  var countdownAt = 0;

  function beginCalibration() {
    phase = 'calibrating';
    calib = { t0: 0, sx: 0, sy: 0, n: 0 };
    lean = 0; sideways = 0; camX = 0; roll = 0;
    el.msg.className = 'msg on';
    el.msg.innerHTML = '<span>Look straight at the camera…<br>centre set ho raha hai</span>';
  }

  function feedCalibration(lm, now) {
    var nose = lm[1];
    if (!calib.t0) calib.t0 = now;
    calib.sx += nose.x;
    calib.sy += facePointY(lm);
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

  var lastBeep = -1;

  function feedCountdown(now) {
    var left = Math.ceil(COUNTDOWN_S - (now - countdownAt) / 1000);
    if (left > 0) {
      el.msg.innerHTML = '<span class="big">' + left + '</span>';
      if (left !== lastBeep) { lastBeep = left; sfx.tick(); }
    } else {
      el.msg.className = 'msg';
      lastBeep = -1;
      sfx.go();
      phase = 'playing';
      resetGame();
      showBanner(0);
    }
  }

  function endGame() {
    phase = 'over';
    setCue(null, 0);
    el.resultHits.textContent = hits;
    el.tier0.className = 'tier' + (hits === 0 ? ' on' : '');
    el.tier1.className = 'tier' + (hits >= 1 && hits <= 9 ? ' on' : '');
    el.tier2.className = 'tier' + (hits >= 10 ? ' on' : '');
    el.resultText.textContent = 'You dodged ' + dodged + ' of ' + TOTAL + ' walls.';
    el.resultScreen.hidden = false;
    el.msg.className = 'msg';
    sfx.end();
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

    // head detection ~12 times a second (the model is heavy, drawing must stay smooth)
    if (landmarker && el.video.readyState >= 2 && ts - lastDetect >= DETECT_MS) {
      lastDetect = ts;
      var res;
      try { res = landmarker.detectForVideo(el.video, Math.floor(ts)); } catch (e) { console.error(e); res = null; }
      var lm = res && res.faceLandmarks && res.faceLandmarks[0];
      if (lm) {
        if (phase === 'calibrating') feedCalibration(lm, ts);
        else readHead(lm, DETECT_MS / 1000);
      } else if (phase === 'calibrating') {
        el.msg.innerHTML = '<span>Chehra camera ke saamne lao…</span>';
      }
    }

    if (phase === 'countdown') feedCountdown(ts);
    if (phase === 'playing' && !paused) update(dt);

    // camera slides into the gap you are leaning towards
    camX += (camXTarget - camX) * Math.min(1, dt * 12);

    // camera bob while running + a lift when you jump
    var t = ts / 1000;
    // jump camera: a spring so it shoots up, overshoots a little and settles
    var jt = up ? 1 : 0;
    jumpVel += ((jt - jumpAnim) * 210 - jumpVel * 20) * dt;
    jumpAnim += jumpVel * dt;
    if (jumpAnim < -0.15) { jumpAnim = -0.15; jumpVel = 0; }
    focalNow = FOCAL * (1 + 0.05 * jumpAnim);
    camY = Math.sin(t * 9) * 0.012 - jumpAnim * 0.5;

    if (introUntil && ts > introUntil) { el.introTitle.className = 'intro-title'; introUntil = 0; }
    if (shake > 0) shake = Math.max(0, shake - dt * 3);
    if (msgUntil && ts > msgUntil) { el.msg.className = 'msg'; msgUntil = 0; }

    draw(ts);
  }

  // ---- boot --------------------------------------------------------------

  el.startBtn.addEventListener('click', function () { initAudio(); startGame(); });
  el.againBtn.addEventListener('click', function () { initAudio(); restart(); });

  resize();
  el.stamp.textContent = 'twsens game v' + VERSION + ' · ' + BUILD;
  requestAnimationFrame(loop);

  // debug / test hooks
  window.twsensGame = {
    get state() {
      return {
        phase: phase, hits: hits, dodged: dodged, lean: lean, up: up,
        walls: walls.length, nextWall: nextWall, headX: headX, headY: headY,
        baseX: baseX, baseY: baseY, camZ: camZ
      };
    },
    get walls() {
      return walls.map(function (w) {
        return { index: w.index, z: w.worldZ - camZ, gap: w.gap, resolved: w.resolved };
      });
    },
    set override(v) { overrideInput = v; },
    get override() { return overrideInput; },
    tick: function (dt) { if (phase === 'playing') update(dt); },
    set paused(v) { paused = !!v; },
    get paused() { return paused; },
    start: startGame
  };
})();

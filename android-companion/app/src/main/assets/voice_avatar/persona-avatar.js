"use strict";
var PersonaAvatar = (() => {
  var __defProp = Object.defineProperty;
  var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
  var __getOwnPropNames = Object.getOwnPropertyNames;
  var __hasOwnProp = Object.prototype.hasOwnProperty;
  var __export = (target, all) => {
    for (var name in all)
      __defProp(target, name, { get: all[name], enumerable: true });
  };
  var __copyProps = (to, from, except, desc) => {
    if (from && typeof from === "object" || typeof from === "function") {
      for (let key of __getOwnPropNames(from))
        if (!__hasOwnProp.call(to, key) && key !== except)
          __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
    }
    return to;
  };
  var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);

  // src/index.ts
  var index_exports = {};
  __export(index_exports, {
    AVATAR_STATES: () => AVATAR_STATES,
    Avatar: () => Avatar,
    ChannelRegistry: () => ChannelRegistry,
    DEFAULT_EMOTIONS: () => DEFAULT_EMOTIONS,
    EmotionRegistry: () => EmotionRegistry,
    GestureRegistry: () => GestureRegistry,
    ManualClock: () => ManualClock,
    PEBBLE_ART: () => PEBBLE_ART,
    PEBBLE_MANIFEST: () => PEBBLE_MANIFEST,
    REQUIRED_ROLES: () => REQUIRED_ROLES,
    RIG_ROLES: () => RIG_ROLES,
    RafClock: () => RafClock,
    SAKURA_ART: () => SAKURA_ART,
    SAKURA_MANIFEST: () => SAKURA_MANIFEST,
    SIMULATED_VISEMES: () => SIMULATED_VISEMES,
    STANDARD_GESTURES: () => STANDARD_GESTURES,
    VISEMES: () => VISEMES,
    analyserForNode: () => analyserForNode,
    analyserForStream: () => analyserForStream,
    analyzePhonetics: () => analyzePhonetics,
    autoSelector: () => autoSelector,
    blinkChannel: () => blinkChannel,
    bowGesture: () => bowGesture,
    breathingChannel: () => breathingChannel,
    createAvatar: () => createAvatar,
    createDefaultChannels: () => createDefaultChannels,
    createDomInput: () => createDomInput,
    createDomMotion: () => createDomMotion,
    createDomVisibility: () => createDomVisibility,
    createPhoneticState: () => createPhoneticState,
    defaultClock: () => defaultClock,
    defineGesture: () => defineGesture,
    ease: () => ease,
    emotionChannel: () => emotionChannel,
    gazeChannel: () => gazeChannel,
    getAvatarTools: () => getAvatarTools,
    isRigRole: () => isRigRole,
    lipSyncChannel: () => lipSyncChannel,
    lookupViseme: () => lookupViseme,
    mergeFrames: () => mergeFrames,
    nearestViseme: () => nearestViseme,
    nodGesture: () => nodGesture,
    pebble: () => pebble,
    sakura: () => sakura,
    sanitizeCss: () => sanitizeCss,
    sanitizeSvg: () => sanitizeSvg,
    selectorFor: () => selectorFor,
    simulatedSpeechFrame: () => simulatedSpeechFrame,
    smoothstep: () => smoothstep,
    svgRig: () => svgRig,
    thinkGesture: () => thinkGesture,
    thumbsUpGesture: () => thumbsUpGesture,
    validateGestureDef: () => validateGestureDef,
    validateManifestShape: () => validateManifestShape,
    validateRig: () => validateRig,
    waveGesture: () => waveGesture
  });

  // src/audio/visemes.ts
  var VISEMES = {
    A: { openY: 0.85, form: 0.05, lipPress: 0, fricative: 0, label: "/ a \xB7 ah /" },
    I: { openY: 0.35, form: 0.8, lipPress: 0, fricative: 0.2, label: "/ i \xB7 ee /" },
    U: { openY: 0.35, form: -0.8, lipPress: 0, fricative: 0, label: "/ u \xB7 oo /" },
    E: { openY: 0.55, form: 0.55, lipPress: 0, fricative: 0.1, label: "/ e \xB7 eh /" },
    O: { openY: 0.7, form: -0.65, lipPress: 0, fricative: 0, label: "/ o \xB7 oh /" },
    M: { openY: 0, form: 0.05, lipPress: 1, fricative: 0, label: "/ m \xB7 b \xB7 p /" },
    S: { openY: 0.22, form: 0.55, lipPress: 0, fricative: 1, label: "/ f \xB7 s \xB7 z /" },
    F: { openY: 0.2, form: 0.45, lipPress: 0, fricative: 0.9, label: "/ f \xB7 s \xB7 z /" },
    rest: { openY: 0, form: 0.2, lipPress: 0, fricative: 0, label: "/ rest /" },
    neutral: { openY: 0, form: 0.2, lipPress: 0, fricative: 0, label: "/ rest /" }
  };
  var REST_LABEL = "/ rest /";
  function isVisemeId(value) {
    return Object.prototype.hasOwnProperty.call(VISEMES, value);
  }
  function lookupViseme(name) {
    if (isVisemeId(name.toUpperCase())) return VISEMES[name.toUpperCase()];
    if (isVisemeId(name.toLowerCase())) return VISEMES[name.toLowerCase()];
    return void 0;
  }
  var NAMED = ["A", "I", "U", "E", "O", "M", "S", "rest"];
  function nearestViseme(open, form, lipPress, fricative) {
    let best = "rest";
    let bestDist = Infinity;
    for (const id of NAMED) {
      const v = VISEMES[id];
      const d = (open - v.openY) ** 2 + (form - v.form) ** 2 + (lipPress - v.lipPress) ** 2 + (fricative - v.fricative) ** 2;
      if (d < bestDist) {
        bestDist = d;
        best = id;
      }
    }
    return best;
  }

  // src/audio/phonetics.ts
  var FFT_SIZE = 1024;
  function createPhoneticState() {
    return { prevRms: 0, syllableDipUntil: 0, transcriptBiasForm: null, transcriptBiasUntil: 0 };
  }
  var rest = () => ({
    openY: 0,
    form: 0.2,
    lipPress: 0,
    fricative: 0,
    label: REST_LABEL
  });
  function analyzePhonetics(snap, st, now) {
    const { timeData, freqData } = snap;
    let sumSq = 0;
    let zeroCrossings = 0;
    const N = timeData.length;
    for (let i = 0; i < N; i++) {
      const v = timeData[i];
      sumSq += v * v;
      if (i > 0) {
        const prev = timeData[i - 1];
        if (prev >= 0 && v < 0 || prev < 0 && v >= 0) zeroCrossings++;
      }
    }
    const rms = Math.sqrt(sumSq / N);
    const zcr = zeroCrossings / N;
    if (st.prevRms > 0.045 && rms < st.prevRms * 0.58 && rms > 8e-3) {
      st.syllableDipUntil = now + 55;
    }
    st.prevRms = rms;
    if (rms < 7e-3) return { target: rest(), rms, zcr };
    const sampleRate = snap.sampleRate || 24e3;
    const binWidth = sampleRate / FFT_SIZE;
    const maxBin = Math.min(511, freqData.length - 1);
    const getBin = (freq) => Math.max(0, Math.min(maxBin, Math.round(freq / binWidth)));
    const bandEnergy = (fStart, fEnd, sensitivity) => {
      const b1 = getBin(fStart);
      const b2 = getBin(fEnd);
      let sum = 0;
      let count = 0;
      for (let k = b1; k <= b2; k++) {
        const db = freqData[k];
        sum += Math.max(0, Math.min(1, sensitivity + (db + 25) / 85));
        count++;
      }
      return count > 0 ? sum / count : 0;
    };
    const E1 = bandEnergy(140, 490, 0.45);
    const E2 = bandEnergy(515, 1010, 0.48);
    const E3 = bandEnergy(1030, 2790, 0.52);
    const E4 = bandEnergy(2810, 6500, 0.58);
    const inSyllableDip = now < st.syllableDipUntil;
    const isBilabial = inSyllableDip || rms < 0.028 && E1 > E2 * 1.15 && E3 < 0.22;
    const isFricative = zcr > 0.22 || E4 > E2 * 0.85 && E4 > 0.22 && rms < 0.14;
    if (isBilabial) {
      return {
        target: { openY: 0, form: 0.05, lipPress: 1, fricative: 0, label: "/ m \xB7 b \xB7 p /" },
        rms,
        zcr
      };
    }
    if (isFricative) {
      return {
        target: {
          openY: Math.min(0.32, 0.16 + rms * 1.2),
          form: 0.55,
          lipPress: 0,
          fricative: 1,
          label: "/ f \xB7 s \xB7 z /"
        },
        rms,
        zcr
      };
    }
    const rmsGain = Math.min(1, Math.pow(rms * 5.2, 0.82));
    const rawOpen = Math.min(1, (0.58 * E2 + 0.32 * E1 + 0.25 * E3) * 1.15 * rmsGain);
    let rawForm = E3 * 1.55 - E1 * 1.05;
    if (E2 > E1 * 1.02 && E2 > E3 * 1.05) rawForm *= 0.35;
    if (now < st.transcriptBiasUntil && st.transcriptBiasForm !== null) {
      rawForm = rawForm * 0.65 + st.transcriptBiasForm * 0.35;
    }
    rawForm = Math.max(-1, Math.min(1, rawForm));
    let label;
    if (rawOpen > 0.58 && Math.abs(rawForm) < 0.38) label = "/ a \xB7 ah /";
    else if (rawForm >= 0.32) label = rawOpen > 0.45 ? "/ e \xB7 eh /" : "/ i \xB7 ee /";
    else if (rawForm <= -0.25) label = rawOpen > 0.45 ? "/ o \xB7 oh /" : "/ u \xB7 oo /";
    else label = "/ e \xB7 ah /";
    return {
      target: { openY: rawOpen, form: rawForm, lipPress: 0, fricative: 0, label },
      rms,
      zcr
    };
  }
  function transcriptBias(chunk) {
    const clean = chunk.toLowerCase().trim();
    if (!clean) return null;
    const last = clean[clean.length - 1];
    if (last === "i" || last === "e" || last === "y") return { form: 0.75 };
    if (last === "o" || last === "u" || last === "w") return { form: -0.8 };
    if (last === "a") return { form: 0.05 };
    return null;
  }

  // src/audio/analyser.ts
  var WebAudioAnalyser = class {
    constructor(source, ctx, ownsContext = false) {
      this.source = source;
      this.ctx = ctx;
      this.ownsContext = ownsContext;
      this.analyser = ctx.createAnalyser();
      this.analyser.fftSize = FFT_SIZE;
      this.analyser.smoothingTimeConstant = 0.32;
      this.timeData = new Float32Array(this.analyser.fftSize);
      this.freqData = new Float32Array(this.analyser.frequencyBinCount);
      source.connect(this.analyser);
    }
    source;
    ctx;
    analyser;
    timeData;
    freqData;
    ownsContext;
    read() {
      this.analyser.getFloatTimeDomainData(this.timeData);
      this.analyser.getFloatFrequencyData(this.freqData);
      return { timeData: this.timeData, freqData: this.freqData, sampleRate: this.ctx.sampleRate };
    }
    dispose() {
      try {
        this.source.disconnect(this.analyser);
      } catch {
      }
      if (this.ownsContext) void this.ctx.close?.();
    }
  };
  function analyserForNode(node, context) {
    return new WebAudioAnalyser(node, context ?? node.context);
  }
  function analyserForStream(stream) {
    const g = globalThis;
    const Ctor = g.AudioContext ?? g.webkitAudioContext;
    if (!Ctor) throw new Error("[persona-avatar] AudioContext is not available in this environment.");
    const ctx = new Ctor();
    return new WebAudioAnalyser(ctx.createMediaStreamSource(stream), ctx, true);
  }

  // src/core/clock.ts
  var ManualClock = class {
    subs = /* @__PURE__ */ new Set();
    current;
    constructor(start = 0) {
      this.current = start;
    }
    now() {
      return this.current;
    }
    subscribe(cb) {
      this.subs.add(cb);
      return () => this.subs.delete(cb);
    }
    /** Move to an absolute time and run every subscriber once. */
    tick(now) {
      this.current = now;
      for (const cb of [...this.subs]) cb(now);
    }
    /** Run `frames` frames of `step` ms each, starting after the current time. */
    run(frames, step = 1e3 / 60) {
      for (let i = 0; i < frames; i++) this.tick(this.current + step);
    }
    get subscribers() {
      return this.subs.size;
    }
  };
  var RafClock = class {
    subs = /* @__PURE__ */ new Set();
    raf = null;
    now() {
      return typeof performance !== "undefined" ? performance.now() : Date.now();
    }
    subscribe(cb) {
      this.subs.add(cb);
      this.ensureRunning();
      return () => {
        this.subs.delete(cb);
        if (this.subs.size === 0) this.stop();
      };
    }
    get subscribers() {
      return this.subs.size;
    }
    ensureRunning() {
      if (this.raf !== null || typeof requestAnimationFrame === "undefined") return;
      const loop = (t) => {
        this.raf = requestAnimationFrame(loop);
        for (const cb of [...this.subs]) cb(t);
      };
      this.raf = requestAnimationFrame(loop);
    }
    stop() {
      if (this.raf !== null && typeof cancelAnimationFrame !== "undefined") {
        cancelAnimationFrame(this.raf);
      }
      this.raf = null;
    }
  };
  var shared = null;
  function defaultClock() {
    shared ??= new RafClock();
    return shared;
  }

  // src/channels/blink.ts
  var BLINK_MS = 145;
  function blinkChannel(opts) {
    let blinking = false;
    let blinkStart = 0;
    let lastBlink = null;
    let nextDelay = 3e3;
    let host = null;
    const begin = (at) => {
      blinking = true;
      blinkStart = at;
      host?.emit("blink", { timestamp: at });
    };
    return {
      id: "blink",
      order: 30,
      install(h) {
        host = h;
        return h.on("input:blink", (() => {
          if (!blinking) begin(h.now());
        }));
      },
      update(ctx) {
        const { now } = ctx;
        lastBlink ??= now;
        const delay = ctx.reducedMotion ? nextDelay * 2 : nextDelay;
        if (opts.auto && !blinking && now - lastBlink > delay) begin(now);
        if (blinking) {
          const elapsed = now - blinkStart;
          if (elapsed < BLINK_MS) {
            const half = BLINK_MS / 2;
            const closedness = elapsed < half ? elapsed / half : 1 - (elapsed - half) / half;
            return { eyelid: { open: closedness > 0.55 ? 0 : 1 } };
          }
          blinking = false;
          lastBlink = now;
          nextDelay = 2600 + opts.random() * 2800;
        }
        return { eyelid: { open: 1 } };
      }
    };
  }

  // src/channels/breathing.ts
  function breathingChannel(opts) {
    return {
      id: "breathing",
      order: 50,
      update(ctx) {
        if (!opts.enabled) return { root: { y: 0 } };
        const thinking = ctx.state === "thinking";
        const speed = thinking ? 14e-4 : 2e-3;
        const amp = (thinking ? 0.6 : 0.9) * (ctx.reducedMotion ? 0.35 : 1);
        return { root: { y: Math.sin(ctx.now * speed) * amp } };
      }
    };
  }

  // src/channels/util.ts
  var FRAME_MS = 1e3 / 60;
  function smooth(cur, target, alpha, dt) {
    const a = 1 - Math.pow(1 - alpha, dt / FRAME_MS);
    return cur + (target - cur) * a;
  }
  var clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));
  var lerp = (a, b, t) => a + (b - a) * t;

  // src/channels/emotion.ts
  function emotionChannel(emotions) {
    let prev = "neutral";
    let t = 1;
    const fallback = () => {
      const first = Object.values(emotions)[0];
      return emotions["neutral"] ?? first ?? { blushOpacity: 0.4, blushScale: 1, mouthFormBias: 0 };
    };
    const pose = (id) => emotions[id] ?? fallback();
    const mixBrow = (a, b, k, lift) => ({
      start: lerp(a.start, b.start, k) + lift,
      ctrl: lerp(a.ctrl, b.ctrl, k) + lift,
      end: lerp(a.end, b.end, k) + lift
    });
    return {
      id: "emotion",
      order: 10,
      install(host) {
        return host.on("input:emotion", ((e) => {
          prev = e.from;
          t = 0;
        }));
      },
      update(ctx) {
        if (t < 1) t = Math.min(1, t + 0.08 * (ctx.dt / FRAME_MS));
        const cur = pose(ctx.emotion);
        const old = pose(prev);
        ctx.signals["emotion.mouthFormBias"] = lerp(old.mouthFormBias, cur.mouthFormBias, t);
        const frame = {
          eyeScaleY: lerp(old.eyeScaleY ?? 1, cur.eyeScaleY ?? 1, t),
          blush: {
            opacity: lerp(old.blushOpacity, cur.blushOpacity, t),
            scale: lerp(old.blushScale, cur.blushScale, t)
          }
        };
        if (cur.brow && old.brow) {
          const lift = ctx.state === "speaking" ? -((ctx.signals["mouth.open"] ?? 0) * 2.1) : 0;
          frame.brow = {
            left: mixBrow(old.brow.left, cur.brow.left, t, lift),
            right: mixBrow(old.brow.right, cur.brow.right, t, lift)
          };
        }
        return frame;
      }
    };
  }

  // src/channels/gaze.ts
  function gazeChannel(opts) {
    let lookX = 0;
    let lookY = 0;
    let targetX = 0;
    let targetY = 0;
    let autoTimer = null;
    let nextAutoDelay = 2500;
    let state = "idle";
    return {
      id: "gaze",
      order: 40,
      install(host) {
        state = host.getState();
        const offs = [
          host.on("input:gaze", ((e) => {
            targetX = clamp(e.x * 3.6, -3.6, 3.6);
            targetY = clamp(e.y * 2.4, -2.4, 2.4);
          })),
          host.on("input:pointer", ((e) => {
            if (state === "thinking") return;
            targetX = clamp(e.dx * 3, -3.6, 3.6);
            targetY = clamp(e.dy * 2.2, -2.4, 2.4);
          })),
          host.on("stateChange", ((e) => {
            state = e.to;
            if (e.to === "listening") {
              targetX = 0;
              targetY = 0;
            } else if (e.to === "thinking") {
              targetX = 2.4;
              targetY = -1.9;
            }
          }))
        ];
        return () => offs.forEach((off) => off());
      },
      update(ctx) {
        const { now, dt } = ctx;
        autoTimer ??= now;
        if (ctx.state === "idle" && !opts.pointerTracking && !ctx.gestureGaze) {
          if (now - autoTimer > nextAutoDelay) {
            targetX = (opts.random() - 0.5) * 3.2;
            targetY = (opts.random() - 0.5) * 1.8;
            autoTimer = now;
            nextAutoDelay = 2e3 + opts.random() * 3e3;
          }
        }
        const goalX = ctx.gestureGaze ? ctx.gestureGaze.x : targetX;
        const goalY = ctx.gestureGaze ? ctx.gestureGaze.y : targetY;
        lookX = smooth(lookX, goalX, 0.14, dt);
        lookY = smooth(lookY, goalY, 0.14, dt);
        ctx.signals["gaze.x"] = lookX;
        ctx.signals["gaze.y"] = lookY;
        return { gaze: { x: lookX, y: lookY } };
      }
    };
  }

  // src/channels/lip-sync.ts
  var REST = { openY: 0, form: 0.2, lipPress: 0, fricative: 0 };
  var EXTERNAL_FEED_MS = 120;
  function lipSyncChannel() {
    let target = { ...REST, label: REST_LABEL };
    let curOpen = 0;
    let curForm = 0.2;
    let curLipPress = 0;
    let curFricative = 0;
    let lastExternalFeed = -Infinity;
    let holdPhoneme = false;
    let analyser = null;
    const phonetic = createPhoneticState();
    let emitFn = () => {
    };
    let nowFn = () => 0;
    const setTarget = (t) => {
      target = t;
    };
    return {
      id: "lip-sync",
      order: 20,
      install(host) {
        emitFn = (e, p) => host.emit(e, p);
        nowFn = () => host.now();
        const offs = [
          host.on("input:volume", ((e) => {
            const v = clamp(e.volume, 0, 1);
            holdPhoneme = false;
            lastExternalFeed = nowFn();
            const opts = e.options ?? {};
            if (v > 0.04) {
              const vis = opts.viseme ? VISEMES[opts.viseme] : void 0;
              if (vis) {
                setTarget({
                  openY: vis.openY * Math.min(1, v * 1.6),
                  form: vis.form,
                  lipPress: vis.lipPress,
                  fricative: vis.fricative,
                  label: vis.label
                });
              } else {
                const openY = Math.min(1, Math.pow(v * 1.45, 0.88));
                setTarget({
                  openY,
                  // natural vowel drift while speaking
                  form: opts.form !== void 0 ? opts.form : Math.sin(nowFn() * 6e-3) * 0.5 + 0.1,
                  lipPress: 0,
                  fricative: 0,
                  label: openY > 0.5 ? "/ a \xB7 ah /" : "/ e \xB7 eh /"
                });
              }
            } else {
              setTarget({ ...REST, label: REST_LABEL });
            }
          })),
          host.on("input:phoneme", ((e) => {
            const v = e.viseme;
            if (typeof v === "string") {
              const shape = lookupViseme(v) ?? VISEMES.rest;
              setTarget({ ...shape });
              holdPhoneme = shape !== VISEMES.rest && shape !== VISEMES.neutral;
            } else if (v && typeof v === "object") {
              holdPhoneme = true;
              setTarget({
                openY: v.openY !== void 0 ? clamp(v.openY, 0, 1) : target.openY,
                form: v.form !== void 0 ? clamp(v.form, -1, 1) : target.form,
                lipPress: v.lipPress !== void 0 ? clamp(v.lipPress, 0, 1) : target.lipPress,
                fricative: v.fricative !== void 0 ? clamp(v.fricative, 0, 1) : target.fricative,
                label: v.label ?? target.label
              });
            }
            emitFn("phoneme", { label: target.label, openY: target.openY, form: target.form });
          })),
          host.on("input:transcript", ((e) => {
            const bias = transcriptBias(e.text ?? "");
            if (bias) {
              phonetic.transcriptBiasForm = bias.form;
              phonetic.transcriptBiasUntil = nowFn() + 180;
            }
          })),
          host.on("input:analyser", ((e) => {
            analyser = e.analyser;
            holdPhoneme = false;
          }))
        ];
        return () => offs.forEach((off) => off());
      },
      update(ctx) {
        const { now, dt } = ctx;
        if (!holdPhoneme && now - lastExternalFeed >= EXTERNAL_FEED_MS) {
          if (!analyser) {
            setTarget({ ...REST, label: REST_LABEL });
            phonetic.prevRms = 0;
          } else {
            const snap = analyser.read();
            if (snap) {
              const res = analyzePhonetics(snap, phonetic, now);
              setTarget(res.target);
              emitFn("audioLevel", { rms: res.rms, zcr: res.zcr });
            }
          }
        }
        curOpen = smooth(curOpen, target.openY, target.openY > curOpen ? 0.44 : 0.24, dt);
        curForm = smooth(curForm, target.form, 0.3, dt);
        curLipPress = smooth(curLipPress, target.lipPress, 0.45, dt);
        curFricative = smooth(curFricative, target.fricative, 0.38, dt);
        const bias = ctx.signals["emotion.mouthFormBias"] ?? 0;
        const effectiveForm = clamp(curForm + bias * 0.35, -1, 1);
        ctx.signals["mouth.open"] = curOpen;
        ctx.signals["mouth.form"] = effectiveForm;
        return {
          mouth: {
            open: curOpen,
            form: effectiveForm,
            lipPress: curLipPress,
            fricative: curFricative,
            viseme: nearestViseme(curOpen, effectiveForm, curLipPress, curFricative)
          },
          // speech micro-nod
          head: { y: ctx.state === "speaking" ? curOpen * 0.85 : 0 }
        };
      }
    };
  }

  // src/channels/index.ts
  function createDefaultChannels(o) {
    return [
      emotionChannel(o.emotions),
      lipSyncChannel(),
      blinkChannel({ auto: o.autoBlink, random: o.random }),
      gazeChannel({ pointerTracking: o.pointerTracking, random: o.random }),
      breathingChannel({ enabled: o.breathing })
    ];
  }

  // src/core/emitter.ts
  var Emitter = class {
    handlers = /* @__PURE__ */ new Map();
    on(event, handler) {
      const list = this.handlers.get(event) ?? [];
      list.push(handler);
      this.handlers.set(event, list);
      return () => this.off(event, handler);
    }
    off(event, handler) {
      if (!handler) {
        this.handlers.delete(event);
        return;
      }
      const list = this.handlers.get(event);
      if (!list) return;
      const next = list.filter((h) => h !== handler);
      if (next.length) this.handlers.set(event, next);
      else this.handlers.delete(event);
    }
    has(event) {
      return (this.handlers.get(event)?.length ?? 0) > 0;
    }
    emit(event, payload) {
      const list = this.handlers.get(event);
      if (!list) return;
      for (const handler of [...list]) {
        try {
          handler(payload);
        } catch (err) {
          console.error(`[persona-avatar] error in '${event}' handler:`, err);
        }
      }
    }
    clear() {
      this.handlers.clear();
    }
  };

  // src/core/merge.ts
  function mergeFrames(frames) {
    const out = {};
    for (const f of frames) {
      if (!f) continue;
      if (f.root) {
        out.root = { y: (out.root?.y ?? 0) + (f.root.y ?? 0) };
      }
      if (f.head) {
        out.head = {
          x: (out.head?.x ?? 0) + (f.head.x ?? 0),
          y: (out.head?.y ?? 0) + (f.head.y ?? 0),
          rotate: (out.head?.rotate ?? 0) + (f.head.rotate ?? 0)
        };
      }
      if (f.gaze) out.gaze = f.gaze;
      if (f.eyeScaleY !== void 0) out.eyeScaleY = f.eyeScaleY;
      if (f.eyelid) {
        out.eyelid = { open: Math.min(out.eyelid?.open ?? 1, f.eyelid.open) };
      }
      if (f.brow) out.brow = { ...out.brow, ...f.brow };
      if (f.blush) out.blush = f.blush;
      if (f.mouth) out.mouth = f.mouth;
      if (f.extras) out.extras = { ...out.extras, ...f.extras };
    }
    return out;
  }

  // src/rig/roles.ts
  var RIG_ROLES = [
    // required
    "root",
    // whole character (breathing / bow)
    "head",
    // head group (nod, tilt)
    "mouth",
    // mouth group (lip-sync)
    // face
    "eyes.open",
    "eyes.closed",
    // shown while blinking
    "pupil.left",
    // translated by gaze
    "pupil.right",
    "brow.left",
    "brow.right",
    "blush.left",
    "blush.right",
    // gesture props
    "arm.right",
    "forearm.right",
    "hand.open",
    "hand.fist",
    "thumb",
    "thoughtBubble",
    "thoughtDot.1",
    "thoughtDot.2",
    "thoughtDot.3"
  ];
  var REQUIRED_ROLES = ["root", "head", "mouth"];
  function isRigRole(value) {
    return RIG_ROLES.includes(value);
  }

  // src/gestures/data.ts
  var HEAD_PROPS = ["x", "y", "rotate"];
  var ROOT_PROPS = ["y"];
  var EASE_NAMES = ["linear", "easeIn", "easeOut", "easeInOut", "smoothstep"];
  function spring(stiffness, damping, seconds) {
    const w0 = Math.sqrt(stiffness);
    const zeta = damping / (2 * w0);
    const t = seconds;
    if (zeta < 0.9999) {
      const wd = w0 * Math.sqrt(1 - zeta * zeta);
      return 1 - Math.exp(-zeta * w0 * t) * (Math.cos(wd * t) + zeta * w0 / wd * Math.sin(wd * t));
    }
    if (zeta <= 1.0001) return 1 - Math.exp(-w0 * t) * (1 + w0 * t);
    const root = Math.sqrt(zeta * zeta - 1);
    const r1 = -w0 * (zeta - root);
    const r2 = -w0 * (zeta + root);
    return 1 - (r2 * Math.exp(r1 * t) - r1 * Math.exp(r2 * t)) / (r2 - r1);
  }
  function ease(e, s, segmentMs = 1e3) {
    if (s <= 0) return 0;
    if (s >= 1) return 1;
    if (typeof e === "object") {
      return spring(e.spring.stiffness, e.spring.damping, s * segmentMs / 1e3);
    }
    switch (e) {
      case "easeIn":
        return s * s;
      case "easeOut":
        return 1 - (1 - s) * (1 - s);
      case "easeInOut":
        return s < 0.5 ? 2 * s * s : 1 - Math.pow(-2 * s + 2, 2) / 2;
      case "smoothstep":
        return s * s * (3 - 2 * s);
      default:
        return s;
    }
  }
  function sample(keys, p, duration) {
    const first = keys[0];
    const last = keys[keys.length - 1];
    if (p <= first[0]) return first[1];
    if (p >= last[0]) return last[1];
    for (let i = 0; i < keys.length - 1; i++) {
      const a = keys[i];
      const b = keys[i + 1];
      if (p >= a[0] && p < b[0]) {
        const span = b[0] - a[0];
        const s = (p - a[0]) / span;
        const k = ease(b[2] ?? "linear", s, span * duration);
        return a[1] + (b[1] - a[1]) * k;
      }
    }
    return last[1];
  }
  function validateGestureDef(def) {
    const errors = [];
    const at = `Gesture '${def?.id ?? "?"}'`;
    if (!def || typeof def !== "object") return ["Gesture definition must be an object."];
    if (typeof def.id !== "string" || !def.id)
      errors.push("Gesture `id` must be a non-empty string.");
    if (!(def.duration > 0) || !Number.isFinite(def.duration)) {
      errors.push(`${at}: \`duration\` must be a positive number of milliseconds.`);
    }
    if (!Array.isArray(def.tracks) || def.tracks.length === 0) {
      errors.push(`${at}: needs at least one track.`);
      return errors;
    }
    for (const r of def.requires ?? []) {
      if (!isRigRole(r)) errors.push(`${at}: unknown role '${r}' in \`requires\`.`);
    }
    def.tracks.forEach((track, i) => {
      const where = `${at}, track ${i}`;
      const { target, prop, keys } = track;
      if (target === "head") {
        if (!HEAD_PROPS.includes(prop))
          errors.push(`${where}: 'head' supports ${HEAD_PROPS.join(", ")} (got '${prop}').`);
      } else if (target === "root") {
        if (!ROOT_PROPS.includes(prop))
          errors.push(`${where}: 'root' supports ${ROOT_PROPS.join(", ")} (got '${prop}').`);
      } else if (!isRigRole(target)) {
        errors.push(`${where}: unknown target '${String(target)}'.`);
      }
      if (!["x", "y", "rotate", "scale", "opacity"].includes(prop)) {
        errors.push(`${where}: unknown prop '${String(prop)}'.`);
      }
      if (!Array.isArray(keys) || keys.length === 0) {
        errors.push(`${where}: needs at least one keyframe.`);
        return;
      }
      let prev = -Infinity;
      for (const key of keys) {
        const [t, v, e] = key;
        if (!Number.isFinite(t) || t < 0 || t > 1)
          errors.push(`${where}: keyframe time ${t} must be within 0..1.`);
        if (t < prev) errors.push(`${where}: keyframes must be in ascending time order.`);
        prev = t;
        if (!Number.isFinite(v)) errors.push(`${where}: keyframe value must be a finite number.`);
        if (e !== void 0) {
          const okName = typeof e === "string" && EASE_NAMES.includes(e);
          const okSpring = typeof e === "object" && e !== null && e.spring.stiffness > 0 && e.spring.damping > 0;
          if (!okName && !okSpring) errors.push(`${where}: invalid ease ${JSON.stringify(e)}.`);
        }
      }
    });
    if (def.loop) {
      const { from, to, period } = def.loop;
      if (!(from >= 0 && to <= 1 && from < to)) errors.push(`${at}: loop needs 0 <= from < to <= 1.`);
      if (!(period > 0)) errors.push(`${at}: loop \`period\` must be positive (ms).`);
    }
    return errors;
  }
  function defineGesture(def) {
    const errors = validateGestureDef(def);
    if (errors.length)
      throw new Error(`[persona-avatar] Invalid gesture:
  - ${errors.join("\n  - ")}`);
    const roleTargets = def.tracks.map((t) => t.target).filter((t) => t !== "head" && t !== "root");
    const requires = [.../* @__PURE__ */ new Set([...def.requires ?? [], ...roleTargets])];
    const loop = def.loop;
    return {
      id: def.id,
      description: def.description,
      duration: def.duration,
      requires,
      kind: "data",
      step: ({ p, elapsed }) => {
        let q = p;
        if (loop && p >= loop.from && p < loop.to) {
          const into = Math.max(0, elapsed - loop.from * def.duration);
          q = loop.from + into % loop.period / loop.period * (loop.to - loop.from);
        }
        const frame = {};
        const head = {};
        const root = {};
        const extras = {};
        for (const track of def.tracks) {
          const v = sample(track.keys, q, def.duration);
          if (track.target === "head") {
            head[track.prop] = v;
          } else if (track.target === "root") {
            root.y = v;
          } else {
            const t = extras[track.target] ??= {};
            t[track.prop] = v;
            if (track.pivot) t.pivot = track.pivot;
          }
        }
        if (Object.keys(head).length) frame.head = head;
        if (Object.keys(root).length) frame.root = root;
        if (Object.keys(extras).length) frame.extras = extras;
        return frame;
      }
    };
  }

  // src/core/registries.ts
  var isDef = (x) => typeof x === "object" && x !== null && Array.isArray(x.tracks);
  var isGesture = (x) => typeof x === "object" && x !== null && typeof x.step === "function" && x.duration > 0;
  var GestureRegistry = class {
    constructor(store, env) {
      this.store = store;
      this.env = env;
    }
    store;
    env;
    register(a, b) {
      const name = typeof a === "string" ? a : void 0;
      const impl = typeof a === "string" ? b : a;
      let gesture;
      if (isDef(impl)) {
        gesture = defineGesture(name ? { ...impl, id: name } : impl);
      } else if (isGesture(impl)) {
        gesture = name && impl.id !== name ? { ...impl, id: name } : impl;
      } else {
        throw new Error(
          "[persona-avatar] A gesture needs `id`, a positive `duration` and a `step` function (or `tracks` for a data gesture)."
        );
      }
      if (!gesture.id) throw new Error("[persona-avatar] A gesture needs an id.");
      this.store[gesture.id] = gesture;
      this.env.emit("gesturesChange", { id: gesture.id, change: "register" });
      return this;
    }
    has(name) {
      return Object.prototype.hasOwnProperty.call(this.store, name);
    }
    get(name) {
      return this.has(name) ? this.store[name] : void 0;
    }
    remove(name) {
      if (!this.has(name)) return false;
      delete this.store[name];
      this.env.emit("gesturesChange", { id: name, change: "remove" });
      return true;
    }
    names() {
      return Object.keys(this.store);
    }
    /** Every registered gesture, with whether the mounted rig can play it. */
    list() {
      return Object.values(this.store).map((g) => ({
        id: g.id,
        description: g.description ?? g.id,
        duration: g.duration,
        requires: [...g.requires ?? []],
        supported: this.env.supported(g),
        kind: g.kind ?? "code"
      }));
    }
  };
  var isPose = (p) => typeof p === "object" && p !== null && Number.isFinite(p.blushOpacity) && Number.isFinite(p.blushScale) && Number.isFinite(p.mouthFormBias);
  var EmotionRegistry = class {
    constructor(store, env) {
      this.store = store;
      this.env = env;
    }
    store;
    env;
    register(id, pose) {
      if (!id) throw new Error("[persona-avatar] An emotion needs an id.");
      if (!isPose(pose)) {
        throw new Error(
          `[persona-avatar] Emotion '${id}' needs numeric blushOpacity, blushScale and mouthFormBias.`
        );
      }
      this.store[id] = pose;
      this.env.emit("emotionsChange", { id, change: "register" });
      return this;
    }
    has(id) {
      return Object.prototype.hasOwnProperty.call(this.store, id);
    }
    get(id) {
      return this.has(id) ? this.store[id] : void 0;
    }
    /** Removing the emotion currently shown is refused. */
    remove(id) {
      if (!this.has(id)) return false;
      if (this.env.current() === id) {
        throw new Error(`[persona-avatar] Cannot remove '${id}' while it is the current emotion.`);
      }
      delete this.store[id];
      this.env.emit("emotionsChange", { id, change: "remove" });
      return true;
    }
    names() {
      return Object.keys(this.store);
    }
    list() {
      return Object.entries(this.store).map(([id, pose]) => ({ id, description: pose.description }));
    }
  };
  var ChannelRegistry = class {
    constructor(env) {
      this.env = env;
    }
    env;
    /** Installs a channel now; a channel with the same id is replaced. */
    add(channel) {
      if (!channel?.id || typeof channel.update !== "function") {
        throw new Error("[persona-avatar] A channel needs an `id` and an `update` function.");
      }
      this.env.add(channel);
      return this;
    }
    remove(id) {
      return this.env.remove(id);
    }
    has(id) {
      return this.env.list().includes(id);
    }
    /** Channel ids in run order. */
    list() {
      return this.env.list();
    }
  };

  // src/core/types.ts
  var AVATAR_STATES = ["idle", "listening", "thinking", "speaking"];

  // src/core/engine.ts
  var DT_MIN = 1;
  var DT_MAX = 50;
  var Avatar = class {
    /** Registered gestures: `register`, `has`, `list`, `remove`. */
    gestures;
    /** Registered emotions. */
    emotions;
    /** Running channels: `add`, `remove`, `list`. */
    channels;
    bus = new Emitter();
    rig;
    clock;
    gestureStore;
    emotionStore;
    channelList = [];
    cleanups = /* @__PURE__ */ new Map();
    channelHost;
    input;
    visibility;
    motion;
    analyserFactory;
    analyser = null;
    options;
    state;
    emotion;
    signals = {};
    active = null;
    unsubscribeClock = null;
    unsubscribeVisibility = null;
    unsubscribeMotion = null;
    lastTick = null;
    host = null;
    mounted = false;
    destroyed = false;
    userPaused = false;
    hidden = false;
    motionReduced = false;
    warned = /* @__PURE__ */ new Set();
    constructor(config) {
      const { pack } = config;
      const rig = config.rig ?? pack?.createRig();
      if (!rig) throw new Error("[persona-avatar] createAvatar needs a `pack` or a `rig`.");
      this.rig = typeof rig === "function" ? rig() : rig;
      this.options = {
        autoBlink: true,
        mouseTracking: true,
        breathing: true,
        clickToBlink: true,
        background: "transparent",
        random: Math.random,
        reducedMotion: "auto",
        ...config.options
      };
      this.clock = config.clock;
      this.emotionStore = { ...pack?.emotions, ...config.emotions };
      this.gestureStore = { ...pack?.gestures, ...config.gestures };
      const initialEmotion = this.options.emotion ?? pack?.defaultEmotion ?? "neutral";
      this.emotion = initialEmotion in this.emotionStore ? initialEmotion : Object.keys(this.emotionStore)[0] ?? initialEmotion;
      this.state = this.options.state ?? "idle";
      this.analyserFactory = config.analyserFor ?? {};
      this.input = config.input || null;
      this.visibility = config.visibility ?? null;
      this.motion = config.motion ?? null;
      const emit = (event, payload) => this.bus.emit(event, payload);
      this.gestures = new GestureRegistry(this.gestureStore, {
        supported: (g) => this.supports(g),
        emit
      });
      this.emotions = new EmotionRegistry(this.emotionStore, { current: () => this.emotion, emit });
      this.channels = new ChannelRegistry({
        add: (c) => this.addChannel(c),
        remove: (id) => this.removeChannel(id),
        list: () => this.channelList.map((c) => c.id)
      });
      this.channelHost = {
        on: (event, handler) => this.bus.on(event, handler),
        emit,
        now: () => this.clock.now(),
        getState: () => this.state,
        getEmotion: () => this.emotion
      };
      const defaults = config.channels ?? createDefaultChannels({
        // the same object the registry mutates, so a registered emotion is picked up live
        emotions: this.emotionStore,
        autoBlink: this.options.autoBlink !== false,
        breathing: this.options.breathing !== false,
        pointerTracking: this.options.mouseTracking !== false,
        random: this.options.random ?? Math.random
      });
      for (const channel of defaults) this.addChannel(channel);
      if (config.host) this.mount(config.host);
    }
    // ------------------------------------------------------------ lifecycle
    /** Put the avatar into `host` and start animating. */
    mount(host) {
      if (this.destroyed) throw new Error("[persona-avatar] avatar was destroyed.");
      if (this.mounted) return this;
      this.rig.mount(host, {
        background: this.options.background,
        width: this.options.width,
        height: this.options.height
      });
      this.host = host;
      this.mounted = true;
      this.input?.attach(host, {
        pointer: (dx, dy) => this.bus.emit("input:pointer", { dx, dy }),
        click: () => this.blink()
      });
      this.unsubscribeVisibility = this.visibility?.subscribe(host, (visible) => {
        this.hidden = !visible;
        this.sync();
      }) ?? null;
      if (this.motion) {
        this.motionReduced = this.motion.get();
        this.unsubscribeMotion = this.motion.subscribe((reduced) => {
          this.motionReduced = reduced;
        });
      }
      this.bus.emit("mount", { roles: [...this.rig.roles] });
      this.sync();
      return this;
    }
    /** Begin (or resume) the animation loop. */
    start() {
      this.userPaused = false;
      this.sync();
    }
    /** Stop the loop (state is kept). */
    pause() {
      this.userPaused = true;
      this.sync();
    }
    get running() {
      return this.unsubscribeClock !== null;
    }
    /** Runs while mounted, not paused by the caller, and on screen. */
    sync() {
      const shouldRun = this.mounted && !this.destroyed && !this.userPaused && !this.hidden;
      if (shouldRun && !this.unsubscribeClock) {
        this.lastTick = null;
        this.unsubscribeClock = this.clock.subscribe(this.tick);
      } else if (!shouldRun && this.unsubscribeClock) {
        this.unsubscribeClock();
        this.unsubscribeClock = null;
      }
    }
    /** Release everything. Safe to call more than once. */
    destroy() {
      if (this.destroyed) return;
      this.destroyed = true;
      this.unsubscribeClock?.();
      this.unsubscribeClock = null;
      this.unsubscribeVisibility?.();
      this.unsubscribeVisibility = null;
      this.unsubscribeMotion?.();
      this.unsubscribeMotion = null;
      this.input?.detach();
      this.analyser?.dispose();
      this.analyser = null;
      for (const cleanup of this.cleanups.values()) cleanup();
      this.cleanups.clear();
      const base = this.active?.restoreEmotion;
      if (base && this.emotions.has(base)) this.emotion = base;
      this.active?.resolve();
      this.active = null;
      if (this.mounted) this.rig.unmount();
      this.mounted = false;
      this.host = null;
      this.bus.clear();
    }
    // ------------------------------------------------------------ channels
    addChannel(channel) {
      this.removeChannel(channel.id);
      this.channelList.push(channel);
      this.channelList.sort((a, b) => (a.order ?? 100) - (b.order ?? 100));
      const cleanup = channel.install?.(this.channelHost);
      if (cleanup) this.cleanups.set(channel.id, cleanup);
    }
    removeChannel(id) {
      const i = this.channelList.findIndex((c) => c.id === id);
      if (i === -1) return false;
      this.channelList.splice(i, 1);
      this.cleanups.get(id)?.();
      this.cleanups.delete(id);
      return true;
    }
    // ------------------------------------------------------------ state
    setState(state) {
      if (!AVATAR_STATES.includes(state)) {
        console.warn(`[persona-avatar] Unknown state '${state}', ignored.`);
        return;
      }
      if (this.state === state) return;
      const from = this.state;
      this.state = state;
      this.bus.emit("stateChange", { from, to: state });
    }
    getState() {
      return this.state;
    }
    setEmotion(emotion) {
      if (!this.emotionStore[emotion]) {
        console.warn(`[persona-avatar] Unknown emotion '${emotion}', ignored.`);
        return;
      }
      if (this.active) this.active.restoreEmotion = void 0;
      this.applyEmotion(emotion);
    }
    applyEmotion(emotion) {
      if (this.emotion === emotion) return;
      const from = this.emotion;
      this.emotion = emotion;
      this.bus.emit("input:emotion", { from, to: emotion });
      this.bus.emit("emotionChange", { from, to: emotion });
    }
    getEmotion() {
      return this.emotion;
    }
    // ------------------------------------------------------------ inputs
    /** Gaze in normalised coordinates, -1..1 on each axis. */
    setGaze(x, y) {
      this.bus.emit("input:gaze", { x, y });
    }
    blink() {
      this.bus.emit("input:blink");
    }
    /** @deprecated Alias of blink(), kept for the original AnimeAvatar API. */
    triggerBlink() {
      this.blink();
    }
    /** Direct volume (0..1), optionally with a vowel form (-1..1) or a viseme name. */
    feedVolume(volume, options = {}) {
      this.bus.emit("input:volume", { volume, options });
    }
    /** A named viseme ('A','I','U','E','O','M','S','rest') or explicit parameters. */
    feedPhoneme(viseme) {
      this.bus.emit("input:phoneme", { viseme });
    }
    /** Text that is being spoken; nudges the vowel shape. */
    feedTranscriptHint(text) {
      if (text) this.bus.emit("input:transcript", { text });
    }
    attachAudioNode(node, context) {
      const make = this.analyserFactory.node;
      if (!make) throw new Error("[persona-avatar] No audio analyser available (not in a browser?).");
      this.setAnalyser(make(node, context));
    }
    attachMediaStream(stream) {
      const make = this.analyserFactory.stream;
      if (!make) throw new Error("[persona-avatar] No audio analyser available (not in a browser?).");
      this.setAnalyser(make(stream));
    }
    detachAudio() {
      this.setAnalyser(null);
    }
    setAnalyser(next) {
      this.analyser?.dispose();
      this.analyser = next;
      this.bus.emit("input:analyser", { analyser: next });
    }
    // ------------------------------------------------------------ gestures
    /** True when the rig can play `gesture` (or when the rig is not mounted yet, so unknown). */
    supports(gesture) {
      if (!this.mounted || this.rig.roles.size === 0) return true;
      return (gesture.requires ?? []).every((role) => this.rig.roles.has(role));
    }
    /** The user (or the options) asked for reduced motion. */
    get reducedMotion() {
      const mode = this.options.reducedMotion ?? "auto";
      if (mode === "always") return true;
      if (mode === "never") return false;
      return this.motionReduced;
    }
    /** Play a registered gesture. Resolves when it has finished (or was replaced/unsupported/skipped). */
    play(name, options = {}) {
      const gesture = this.gestures.get(name);
      if (!gesture) return Promise.reject(new Error(`[persona-avatar] Unknown gesture '${name}'.`));
      if (this.reducedMotion) return Promise.resolve();
      if (!this.supports(gesture)) {
        if (!this.warned.has(name)) {
          this.warned.add(name);
          this.bus.emit("warning", { code: "gesture-unsupported", gesture: name });
        }
        return Promise.resolve();
      }
      const previous = this.active?.restoreEmotion;
      const base = previous && this.emotions.has(previous) ? previous : this.emotion;
      const override = options.emotion && this.emotions.has(options.emotion) ? options.emotion : void 0;
      this.active?.resolve();
      return new Promise((resolve) => {
        this.active = {
          restoreEmotion: override ? base : void 0,
          gesture,
          t0: this.clock.now(),
          duration: options.duration ?? gesture.duration,
          resolve
        };
        this.applyEmotion(override ?? base);
        this.bus.emit("gestureStart", { gesture: name });
      });
    }
    /** Names of the registered gestures. */
    gestureNames() {
      return this.gestures.names();
    }
    emotionNames() {
      return this.emotions.names();
    }
    /** The roles the mounted rig really has. */
    get roles() {
      return this.rig.roles;
    }
    // ------------------------------------------------------------ events
    on(event, handler) {
      this.bus.on(event, handler);
      return this;
    }
    off(event, handler) {
      this.bus.off(event, handler);
      return this;
    }
    // ------------------------------------------------------------ frame
    tick = (now) => {
      if (this.destroyed || !this.mounted) return;
      const dt = this.lastTick === null ? FRAME_MS : clamp(now - this.lastTick, DT_MIN, DT_MAX);
      this.lastTick = now;
      let gestureFrame;
      let gestureGaze = null;
      const active = this.active;
      if (active) {
        const elapsed = now - active.t0;
        const p = elapsed / active.duration;
        if (p >= 1) {
          this.active = null;
          if (active.restoreEmotion && this.emotions.has(active.restoreEmotion))
            this.applyEmotion(active.restoreEmotion);
          active.resolve();
          this.bus.emit("gestureEnd", { gesture: active.gesture.id });
        } else {
          const g = active.gesture.step({ p, elapsed, now });
          gestureGaze = g.gaze ?? null;
          gestureFrame = { head: g.head, root: g.root, extras: g.extras };
        }
      }
      const ctx = {
        now,
        dt,
        state: this.state,
        emotion: this.emotion,
        signals: this.signals,
        gestureGaze,
        reducedMotion: this.reducedMotion
      };
      const frames = this.channelList.map((c) => c.update(ctx));
      frames.push(gestureFrame);
      const frame = mergeFrames(frames);
      this.rig.apply(frame, { dt, now });
      if (this.bus.has("render")) {
        this.bus.emit("render", {
          frameTime: now,
          state: this.state,
          emotion: this.emotion,
          openY: this.signals["mouth.open"] ?? 0,
          form: this.signals["mouth.form"] ?? 0,
          lookX: this.signals["gaze.x"] ?? 0,
          lookY: this.signals["gaze.y"] ?? 0
        });
      }
    };
  };

  // src/dom/input.ts
  function createDomInput(opts) {
    let move = null;
    let click = null;
    let target = null;
    return {
      attach(host, sink) {
        target = host;
        if (opts.pointerTracking && typeof window !== "undefined") {
          move = (e) => {
            const rect = host.getBoundingClientRect();
            if (!rect.width || !rect.height) return;
            const cx = rect.left + rect.width / 2;
            const cy = rect.top + rect.height * 0.45;
            sink.pointer(
              (e.clientX - cx) / (rect.width * 0.6),
              (e.clientY - cy) / (rect.height * 0.6)
            );
          };
          window.addEventListener("mousemove", move);
        }
        if (opts.clickToBlink) {
          click = () => sink.click();
          host.addEventListener("click", click);
        }
      },
      detach() {
        if (move && typeof window !== "undefined") window.removeEventListener("mousemove", move);
        if (click && target) target.removeEventListener("click", click);
        move = null;
        click = null;
        target = null;
      }
    };
  }

  // src/dom/motion.ts
  var QUERY = "(prefers-reduced-motion: reduce)";
  function createDomMotion() {
    const media = () => typeof window !== "undefined" && typeof window.matchMedia === "function" ? window.matchMedia(QUERY) : null;
    return {
      get: () => media()?.matches ?? false,
      subscribe(onChange) {
        const mq = media();
        if (!mq) return () => {
        };
        const handler = (e) => onChange(e.matches);
        mq.addEventListener("change", handler);
        return () => mq.removeEventListener("change", handler);
      }
    };
  }

  // src/dom/visibility.ts
  function createDomVisibility() {
    return {
      subscribe(host, onChange) {
        if (typeof document === "undefined") return () => {
        };
        let pageVisible = !document.hidden;
        let inView = true;
        let last = null;
        const emit = () => {
          const visible = pageVisible && inView;
          if (visible === last) return;
          last = visible;
          onChange(visible);
        };
        const onVisibility = () => {
          pageVisible = !document.hidden;
          emit();
        };
        document.addEventListener("visibilitychange", onVisibility);
        let observer = null;
        const IO = globalThis.IntersectionObserver;
        if (IO) {
          observer = new IO((entries) => {
            const entry = entries[entries.length - 1];
            if (entry) {
              inView = entry.isIntersecting;
              emit();
            }
          });
          observer.observe(host);
        }
        emit();
        return () => {
          document.removeEventListener("visibilitychange", onVisibility);
          observer?.disconnect();
        };
      }
    };
  }

  // src/create.ts
  function createAvatar(config) {
    const options = config.options ?? {};
    const input = config.input === false ? void 0 : config.input ?? (typeof window !== "undefined" ? createDomInput({
      pointerTracking: options.mouseTracking !== false,
      clickToBlink: options.clickToBlink !== false
    }) : void 0);
    const inBrowser = typeof window !== "undefined";
    return new Avatar({
      ...config,
      clock: config.clock ?? defaultClock(),
      input,
      visibility: config.visibility === false ? void 0 : config.visibility ?? (inBrowser ? createDomVisibility() : void 0),
      motion: config.motion === false ? void 0 : config.motion ?? (inBrowser ? createDomMotion() : void 0),
      analyserFor: config.analyserFor ?? { node: analyserForNode, stream: analyserForStream }
    });
  }

  // src/audio/simulated-speech.ts
  var SIMULATED_VISEMES = ["A", "I", "U", "E", "O", "M", "S"];
  function simulatedSpeechFrame(elapsedSeconds) {
    const syllableCarrier = Math.sin(elapsedSeconds * 9.5) * 0.5 + 0.5;
    const phraseEnvelope = Math.sin(elapsedSeconds * 2.2) * 0.35 + 0.65;
    const volume = Math.max(0.08, syllableCarrier * phraseEnvelope * 0.85);
    const index = Math.floor(elapsedSeconds * 5.5) % SIMULATED_VISEMES.length;
    return { volume, viseme: SIMULATED_VISEMES[index] };
  }

  // src/rig/manifest.ts
  function autoSelector(role) {
    return `[data-role="${role}"], [id="persona:${role}"]`;
  }
  function selectorFor(role, manifest) {
    return manifest.roles?.[role] ?? autoSelector(role);
  }
  function validateManifestShape(manifest) {
    const errors = [];
    if (!manifest || typeof manifest !== "object") return ["Manifest must be an object."];
    const m = manifest;
    if (m.version !== 1) errors.push("Manifest `version` must be 1.");
    if (typeof m.name !== "string" || !m.name)
      errors.push("Manifest `name` must be a non-empty string.");
    if (m.roles !== void 0) {
      if (typeof m.roles !== "object" || m.roles === null) errors.push("`roles` must be an object.");
      else {
        for (const [role, sel] of Object.entries(m.roles)) {
          if (!isRigRole(role)) {
            errors.push(`Unknown role '${role}'. Known roles: ${RIG_ROLES.join(", ")}.`);
          } else if (typeof sel !== "string" || !sel) {
            errors.push(`Selector for role '${role}' must be a non-empty string.`);
          }
        }
      }
    }
    const mouth = m.mouth;
    if (!mouth || typeof mouth !== "object") {
      errors.push('`mouth` is required: { strategy: "swap" | "parametric" }.');
    } else if (mouth.strategy === "swap") {
      const shapes = mouth.shapes;
      if (!shapes || typeof shapes !== "object")
        errors.push("`mouth.shapes` is required for the swap strategy.");
      else if (typeof shapes.rest !== "string")
        errors.push("`mouth.shapes.rest` (selector) is required.");
    } else if (mouth.strategy !== "parametric") {
      errors.push('`mouth.strategy` must be "swap" or "parametric".');
    }
    if (m.pivots !== void 0 && typeof m.pivots === "object" && m.pivots !== null) {
      for (const [role, pivot] of Object.entries(m.pivots)) {
        const ok = Array.isArray(pivot) && pivot.length === 2 && pivot.every((n) => typeof n === "number" && Number.isFinite(n));
        if (!ok) errors.push(`Pivot for '${role}' must be [x, y] numbers.`);
      }
    }
    return errors;
  }

  // src/rig/sanitize.ts
  var SVG_NS = "http://www.w3.org/2000/svg";
  var ALLOWED_ELEMENTS = /* @__PURE__ */ new Set([
    "svg",
    "g",
    "defs",
    "symbol",
    "use",
    "path",
    "rect",
    "circle",
    "ellipse",
    "line",
    "polyline",
    "polygon",
    "text",
    "tspan",
    "title",
    "desc",
    "style",
    "clipPath",
    "mask",
    "linearGradient",
    "radialGradient",
    "stop",
    "pattern",
    "marker",
    "image",
    "filter",
    "feGaussianBlur",
    "feOffset",
    "feColorMatrix",
    "feBlend",
    "feMerge",
    "feMergeNode",
    "feFlood",
    "feComposite",
    "feDropShadow"
  ]);
  var TEXT_ELEMENTS = /* @__PURE__ */ new Set(["style", "title", "desc", "text", "tspan"]);
  var SAFE_DATA_IMAGE = /^data:image\/(png|jpe?g|gif|webp);base64,[a-z0-9+/=\s]+$/i;
  var DANGEROUS_VALUE = /(?:javascript|vbscript)\s*:|data\s*:\s*text\/html/i;
  function stripExternalUrls(css, removed, context) {
    return css.replace(/url\(\s*(['"]?)([^)'"]*)\1\s*\)/gi, (match, _q, target) => {
      if (target.trim().startsWith("#")) return match;
      removed.push(`external url() in ${context}`);
      return "none";
    });
  }
  function sanitizeCss(css, removed = [], context = "css") {
    let out = css;
    if (/@import/i.test(out)) {
      removed.push(`@import in ${context}`);
      out = out.replace(/@import[^;]*;?/gi, "");
    }
    if (/expression\s*\(|behavior\s*:|-moz-binding/i.test(out)) {
      removed.push(`script-capable css in ${context}`);
      out = out.replace(/expression\s*\([^)]*\)|behavior\s*:[^;}]*|-moz-binding\s*:[^;}]*/gi, "");
    }
    return stripExternalUrls(out, removed, context);
  }
  function localName(el) {
    return (el.localName || el.tagName).replace(/^.*:/, "");
  }
  function copyAttributes(src, dst, name, removed) {
    for (const attr of Array.from(src.attributes)) {
      const attrName = attr.name;
      const lower = attrName.toLowerCase();
      const value = attr.value;
      if (lower.startsWith("on")) {
        removed.push(`${attrName} attribute on <${name}>`);
        continue;
      }
      if (lower === "xmlns" || lower.startsWith("xmlns:")) continue;
      if (lower === "href" || lower === "xlink:href") {
        const v = value.trim();
        const internal = v.startsWith("#");
        const safeImage = name === "image" && SAFE_DATA_IMAGE.test(v);
        if (!internal && !safeImage) {
          removed.push(`external ${attrName} on <${name}>`);
          continue;
        }
        dst.setAttribute("href", v);
        continue;
      }
      if (DANGEROUS_VALUE.test(value)) {
        removed.push(`dangerous value in ${attrName} on <${name}>`);
        continue;
      }
      if (lower === "style") {
        dst.setAttribute(attrName, sanitizeCss(value, removed, `style on <${name}>`));
        continue;
      }
      if (/url\(/i.test(value)) {
        const cleaned = stripExternalUrls(value, removed, `${attrName} on <${name}>`);
        dst.setAttribute(attrName, cleaned);
        continue;
      }
      try {
        dst.setAttribute(attrName, value);
      } catch {
        removed.push(`invalid attribute ${attrName} on <${name}>`);
      }
    }
    return true;
  }
  function copyNode(src, doc, removed) {
    const name = localName(src);
    if (!ALLOWED_ELEMENTS.has(name) || src.namespaceURI && src.namespaceURI !== SVG_NS) {
      removed.push(`<${name}> element`);
      return null;
    }
    const dst = doc.createElementNS(SVG_NS, name);
    copyAttributes(src, dst, name, removed);
    if (name === "use" && !dst.getAttribute("href")) {
      removed.push("<use> without a local target");
      return null;
    }
    if (name === "image" && !dst.getAttribute("href")) {
      removed.push("<image> without safe data");
      return null;
    }
    for (const child of Array.from(src.childNodes)) {
      if (child.nodeType === 1) {
        const copy = copyNode(child, doc, removed);
        if (copy) dst.appendChild(copy);
      } else if ((child.nodeType === 3 || child.nodeType === 4) && TEXT_ELEMENTS.has(name)) {
        const text = child.nodeValue ?? "";
        dst.appendChild(
          doc.createTextNode(name === "style" ? sanitizeCss(text, removed, "<style>") : text)
        );
      }
    }
    return dst;
  }
  function sanitizeSvg(markup, doc = globalThis.document, parser) {
    if (!doc) throw new Error("[persona-avatar] sanitizeSvg needs a DOM (a Document).");
    const Parser = parser ?? globalThis.DOMParser;
    if (!Parser) throw new Error("[persona-avatar] sanitizeSvg needs DOMParser.");
    const parsed = new Parser().parseFromString(markup, "image/svg+xml");
    const parserError = parsed.getElementsByTagName("parsererror")[0];
    const root = parsed.documentElement;
    if (parserError || !root || localName(root) !== "svg") {
      throw new Error("[persona-avatar] The artwork is not valid SVG.");
    }
    const removed = [];
    const clean = copyNode(root, doc, removed);
    if (!clean) throw new Error("[persona-avatar] The artwork has no usable <svg> root.");
    return { root: clean, removed };
  }

  // src/rig/svg-rig.ts
  var counter = 0;
  var fmt = (n) => n.toFixed(2);
  function transformString(t, pivot) {
    const parts = [];
    if (t.x !== void 0 || t.y !== void 0)
      parts.push(`translate(${fmt(t.x ?? 0)}, ${fmt(t.y ?? 0)})`);
    if (t.rotate !== void 0 || t.scale !== void 0) {
      const [px, py] = t.pivot ?? pivot;
      const inner = [];
      if (t.rotate !== void 0) inner.push(`rotate(${fmt(t.rotate)})`);
      if (t.scale !== void 0) inner.push(`scale(${fmt(t.scale)})`);
      parts.push(`translate(${px}, ${py}) ${inner.join(" ")} translate(${-px}, ${-py})`);
    }
    return parts.join(" ");
  }
  function svgRig(art, manifest, hooks = {}) {
    const resolved = /* @__PURE__ */ new Set();
    const els = /* @__PURE__ */ new Map();
    const initial = /* @__PURE__ */ new Map();
    const parts = {};
    const swapGroups = /* @__PURE__ */ new Map();
    const blushBase = /* @__PURE__ */ new Map();
    const lastWritten = /* @__PURE__ */ new WeakMap();
    const touched = /* @__PURE__ */ new Set();
    let svg = null;
    let wrapper = null;
    let host = null;
    let hostPrev = null;
    let viewBoxCenter = [250, 250];
    let eyeCenterY = 0;
    let eyesScaled = false;
    const write = (el, kind, name, value) => {
      let cache = lastWritten.get(el);
      if (!cache) {
        cache = /* @__PURE__ */ new Map();
        lastWritten.set(el, cache);
      }
      const key = `${kind}:${name}`;
      if (cache.get(key) === value) return;
      cache.set(key, value);
      if (kind === "attr") el.setAttribute(name, value);
      else el.style.setProperty(name, value);
    };
    const pivotFor = (role) => manifest.pivots?.[role] ?? (role === "head" ? viewBoxCenter : [0, 0]);
    const apply = (frame, ctx) => {
      if (!svg) return;
      const root = els.get("root");
      if (root) write(root, "attr", "transform", `translate(0, ${fmt(frame.root?.y ?? 0)})`);
      const head = els.get("head");
      if (head && frame.head) {
        const [px, py] = pivotFor("head");
        write(
          head,
          "attr",
          "transform",
          `translate(${fmt(frame.head.x ?? 0)}, ${fmt(frame.head.y ?? 0)}) rotate(${fmt(frame.head.rotate ?? 0)} ${px} ${py})`
        );
      }
      if (frame.gaze) {
        const t = `translate(${fmt(frame.gaze.x)}, ${fmt(frame.gaze.y)})`;
        for (const role of ["pupil.left", "pupil.right"]) {
          const el = els.get(role);
          if (el) write(el, "attr", "transform", t);
        }
      }
      if (frame.eyelid) {
        const open = frame.eyelid.open >= 0.5;
        const openEl = els.get("eyes.open");
        const closedEl = els.get("eyes.closed");
        if (openEl) write(openEl, "style", "display", open ? "block" : "none");
        if (closedEl) write(closedEl, "style", "display", open ? "none" : "block");
      }
      if (frame.brow) {
        for (const side of ["left", "right"]) {
          const pose = frame.brow[side];
          const template = manifest.brows?.[side];
          const el = els.get(`brow.${side}`);
          if (pose && template && el) {
            write(
              el,
              "attr",
              "d",
              template.replace(/\{s\}/g, fmt(pose.start)).replace(/\{c\}/g, fmt(pose.ctrl)).replace(/\{e\}/g, fmt(pose.end))
            );
          }
        }
      }
      if (frame.blush) {
        for (const role of ["blush.left", "blush.right"]) {
          const el = els.get(role);
          const base = blushBase.get(role);
          if (!el) continue;
          write(el, "style", "opacity", fmt(frame.blush.opacity));
          if (base) {
            write(el, "attr", "rx", (base.rx * frame.blush.scale).toFixed(1));
            write(el, "attr", "ry", (base.ry * frame.blush.scale).toFixed(1));
          }
        }
      }
      if (frame.mouth) {
        if (manifest.mouth.strategy === "swap") {
          const viseme = frame.mouth.viseme ?? "rest";
          const active = swapGroups.get(viseme) ?? swapGroups.get("rest");
          const unique = new Set(swapGroups.values());
          for (const group of unique)
            write(group, "style", "display", group === active ? "" : "none");
        } else {
          hooks.renderMouth?.({ parts, mouth: frame.mouth, dt: ctx.dt, now: ctx.now, svg });
        }
      }
      const extras = frame.extras ?? {};
      const present = new Set(Object.keys(extras));
      for (const role of touched) if (!present.has(role)) restore(role);
      touched.clear();
      for (const role of present) {
        const el = els.get(role);
        const t = extras[role];
        const init = initial.get(role);
        if (!el || !t || !init) continue;
        touched.add(role);
        const tf = transformString(t, pivotFor(role));
        if (tf) write(el, "attr", "transform", tf);
        else restoreTransform(el, init);
        write(el, "style", "opacity", t.opacity !== void 0 ? String(t.opacity) : init.opacity);
        write(
          el,
          "style",
          "display",
          t.display === void 0 ? init.display : t.display ? "" : "none"
        );
      }
      const eyes = els.get("eyes.open");
      const scale = frame.eyeScaleY ?? 1;
      if (eyes && (scale !== 1 || eyesScaled)) {
        const pose = extras["eyes.open"];
        const base = pose && transformString(pose, pivotFor("eyes.open")) || initial.get("eyes.open")?.transform || "";
        const stretch = `translate(0 ${eyeCenterY}) scale(1 ${fmt(scale)}) translate(0 ${-eyeCenterY})`;
        write(eyes, "attr", "transform", scale === 1 ? base : `${base} ${stretch}`.trim());
        eyesScaled = scale !== 1;
      }
    };
    function restoreTransform(el, init) {
      write(el, "attr", "transform", init.transform ?? "");
    }
    function restore(role) {
      const el = els.get(role);
      const init = initial.get(role);
      if (!el || !init) return;
      restoreTransform(el, init);
      write(el, "style", "opacity", init.opacity);
      write(el, "style", "display", init.display);
    }
    return {
      name: manifest.name,
      roles: resolved,
      mount(target, options = {}) {
        if (svg) return;
        const doc = target.ownerDocument;
        const uid = `pa${++counter}${Math.random().toString(36).slice(2, 7)}`;
        const sub = (s) => s.split("{{uid}}").join(uid);
        const { root: svgEl } = sanitizeSvg(sub(art), doc);
        svgEl.setAttribute("width", "100%");
        svgEl.setAttribute("height", "100%");
        svgEl.style.display = "block";
        host = target;
        const view = doc.defaultView;
        const computedPos = view?.getComputedStyle(target).position;
        hostPrev = {
          position: target.style.position,
          overflow: target.style.overflow,
          userSelect: target.style.userSelect
        };
        if (computedPos === "static") target.style.position = "relative";
        target.style.overflow = "hidden";
        target.style.userSelect = "none";
        const stage = doc.createElement("div");
        stage.className = "persona-avatar-stage";
        const dim = (v) => typeof v === "number" ? `${v}px` : v ?? "100%";
        stage.style.width = dim(options.width);
        stage.style.height = dim(options.height);
        stage.style.position = "relative";
        stage.style.display = "flex";
        stage.style.alignItems = "center";
        stage.style.justifyContent = "center";
        stage.style.setProperty("--persona-avatar-bg", options.background ?? "transparent");
        stage.appendChild(svgEl);
        target.appendChild(stage);
        wrapper = stage;
        svg = svgEl;
        const vb = svgEl.getAttribute("viewBox")?.split(/[\s,]+/).map(Number);
        if (vb && vb.length === 4 && vb.every(Number.isFinite)) {
          viewBoxCenter = [
            vb[0] + vb[2] / 2,
            vb[1] + vb[3] / 2
          ];
        }
        const missingRequired = [];
        for (const role of RIG_ROLES) {
          const el = svgEl.querySelector(sub(selectorFor(role, manifest)));
          if (el) {
            els.set(role, el);
            resolved.add(role);
            const style = el.style;
            initial.set(role, {
              transform: el.getAttribute("transform"),
              opacity: style?.opacity ?? "",
              display: style?.display ?? ""
            });
            if (role === "blush.left" || role === "blush.right") {
              blushBase.set(role, {
                rx: Number(el.getAttribute("rx")) || 0,
                ry: Number(el.getAttribute("ry")) || 0
              });
            }
          } else if (REQUIRED_ROLES.includes(role)) {
            missingRequired.push(role);
          }
        }
        if (missingRequired.length) {
          this.unmount();
          throw new Error(
            `[persona-avatar] Rig "${manifest.name}" is missing required role(s): ${missingRequired.join(", ")}.`
          );
        }
        const eyeGroup = els.get("eyes.open");
        const eyePivot = manifest.pivots?.["eyes.open"];
        eyeCenterY = eyePivot?.[1] ?? viewBoxCenter[1];
        if (!eyePivot && eyeGroup?.getBBox) {
          try {
            const box = eyeGroup.getBBox();
            if (box.height > 0) eyeCenterY = box.y + box.height / 2;
          } catch {
          }
        }
        eyesScaled = false;
        for (const [name, selector] of Object.entries(manifest.parts ?? {})) {
          parts[name] = svgEl.querySelector(sub(selector));
        }
        if (manifest.mouth.strategy === "swap") {
          for (const [viseme, selector] of Object.entries(manifest.mouth.shapes)) {
            const el = svgEl.querySelector(sub(selector));
            if (el) swapGroups.set(viseme, el);
          }
        }
      },
      apply,
      unmount() {
        wrapper?.remove();
        if (host && hostPrev) {
          host.style.position = hostPrev.position;
          host.style.overflow = hostPrev.overflow;
          host.style.userSelect = hostPrev.userSelect;
        }
        svg = null;
        wrapper = null;
        host = null;
        hostPrev = null;
        resolved.clear();
        els.clear();
        initial.clear();
        swapGroups.clear();
        blushBase.clear();
        touched.clear();
        for (const k of Object.keys(parts)) delete parts[k];
      }
    };
  }

  // src/rig/validate.ts
  function validateRig(svg, manifest, doc = globalThis.document, parser) {
    const errors = [...validateManifestShape(manifest)];
    const warnings = [];
    const missingRequired = [];
    const supportedRoles = [];
    let removed = [];
    if (errors.length === 0) {
      try {
        const sub = (s) => s.split("{{uid}}").join("validate");
        const result = sanitizeSvg(sub(svg), doc, parser);
        removed = result.removed;
        for (const r of removed) warnings.push(`Removed unsafe content: ${r}.`);
        const root = result.root;
        const unsupported = /* @__PURE__ */ new Set();
        const find = (selector) => {
          try {
            return root.querySelector(sub(selector));
          } catch (err) {
            if (err instanceof Error && err.name === "UnsupportedSelectorError") {
              if (!unsupported.has(selector)) {
                unsupported.add(selector);
                warnings.push(
                  `Selector '${selector}' is not supported by this checker; verify it in a browser.`
                );
              }
              return "skip";
            }
            return null;
          }
        };
        for (const role of RIG_ROLES) {
          const explicit = manifest.roles?.[role];
          const el = find(selectorFor(role, manifest));
          if (el === "skip") {
            continue;
          } else if (el) {
            supportedRoles.push(role);
          } else if (explicit) {
            errors.push(`Role '${role}': selector '${explicit}' matched nothing in the SVG.`);
          } else if (REQUIRED_ROLES.includes(role)) {
            missingRequired.push(role);
            errors.push(
              `Required role '${role}' is missing (add data-role="${role}" to a layer or map it in the manifest).`
            );
          } else {
            warnings.push(`Optional role '${role}' not found; its animation will be skipped.`);
          }
        }
        for (const [name, selector] of Object.entries(manifest.parts ?? {})) {
          if (!find(selector)) errors.push(`Part '${name}': selector '${selector}' matched nothing.`);
        }
        if (manifest.mouth.strategy === "swap") {
          for (const [viseme, selector] of Object.entries(manifest.mouth.shapes)) {
            if (selector && !find(selector)) {
              errors.push(`Mouth shape '${viseme}': selector '${selector}' matched nothing.`);
            }
          }
        }
      } catch (err) {
        errors.push(err instanceof Error ? err.message : String(err));
      }
    }
    return { ok: errors.length === 0, errors, warnings, missingRequired, supportedRoles, removed };
  }

  // src/emotions/default.ts
  var DEFAULT_EMOTIONS = {
    neutral: {
      brow: {
        left: { start: 192, ctrl: 184, end: 193 },
        right: { start: 193, ctrl: 184, end: 192 }
      },
      blushOpacity: 0.4,
      blushScale: 1,
      mouthFormBias: 0,
      eyeScaleY: 1
    },
    happy: {
      brow: {
        left: { start: 187, ctrl: 176, end: 188 },
        right: { start: 188, ctrl: 176, end: 187 }
      },
      blushOpacity: 0.75,
      blushScale: 1.15,
      mouthFormBias: 0.25,
      eyeScaleY: 0.92
    },
    thinking: {
      brow: {
        left: { start: 185, ctrl: 175, end: 187 },
        // raised left brow
        right: { start: 196, ctrl: 188, end: 194 }
        // furrowed right brow
      },
      blushOpacity: 0.35,
      blushScale: 0.95,
      mouthFormBias: -0.1,
      eyeScaleY: 0.96
    },
    surprised: {
      brow: {
        left: { start: 180, ctrl: 168, end: 181 },
        right: { start: 181, ctrl: 168, end: 180 }
      },
      blushOpacity: 0.3,
      blushScale: 0.85,
      mouthFormBias: -0.2,
      eyeScaleY: 1.08
    },
    shy: {
      brow: {
        left: { start: 194, ctrl: 187, end: 189 },
        right: { start: 189, ctrl: 187, end: 194 }
      },
      blushOpacity: 0.95,
      blushScale: 1.35,
      mouthFormBias: 0.15,
      eyeScaleY: 0.94
    },
    sad: {
      brow: {
        left: { start: 197, ctrl: 190, end: 191 },
        right: { start: 191, ctrl: 190, end: 197 }
      },
      blushOpacity: 0.2,
      blushScale: 0.85,
      mouthFormBias: -0.25,
      eyeScaleY: 0.9
    }
  };

  // src/gestures/basic.ts
  var smoothstep = (x) => {
    const t = Math.min(1, Math.max(0, x));
    return t * t * (3 - 2 * t);
  };

  // src/gestures/standard.ts
  var NOD_SAMPLES = 32;
  var nodKeys = Array.from({ length: NOD_SAMPLES + 1 }, (_, i) => {
    const p = i / NOD_SAMPLES;
    return [p, Math.sin(p * Math.PI * 4) * 5 * (1 - p)];
  });
  var nodGesture = defineGesture({
    id: "nod",
    description: "A quick two-beat nod (yes, agreement, got it).",
    duration: 700,
    tracks: [{ target: "head", prop: "y", keys: nodKeys }]
  });
  var bowEnvelope = (peak) => [
    [0, 0],
    [0.35, peak, "smoothstep"],
    [0.6, peak],
    [1, 0, "smoothstep"]
  ];
  var bowGesture = defineGesture({
    id: "bow",
    description: "A polite bow (thanks, apology, or a formal goodbye).",
    duration: 1500,
    tracks: [
      { target: "head", prop: "y", keys: bowEnvelope(26) },
      { target: "head", prop: "rotate", keys: bowEnvelope(2) },
      { target: "root", prop: "y", keys: bowEnvelope(12) }
    ]
  });
  var rise = (p) => smoothstep(p / 0.2) * (1 - smoothstep((p - 0.8) / 0.2));
  var ARM_DOWN = 90;
  var waveGesture = {
    id: "wave",
    description: "A friendly wave (hello or goodbye).",
    duration: 1900,
    kind: "code",
    requires: ["arm.right", "forearm.right", "hand.open"],
    step: ({ p, elapsed }) => {
      const r = rise(p);
      return {
        head: { y: -1.5 * r, rotate: -3 * r },
        extras: {
          "arm.right": { x: 0, y: (1 - r) * ARM_DOWN, opacity: r > 0.02 ? 1 : 0 },
          "forearm.right": { rotate: Math.sin(elapsed * 8e-3) * 4 * r },
          "hand.open": { rotate: Math.sin(elapsed * 0.016) * 24 * r, display: true },
          "hand.fist": { display: false }
        }
      };
    }
  };
  var thumbsUpGesture = {
    id: "thumbs_up",
    description: "A thumbs-up (good news, agreement, well done).",
    duration: 2e3,
    kind: "code",
    requires: ["arm.right", "forearm.right", "hand.fist", "thumb"],
    step: ({ p, elapsed }) => {
      const r = rise(p);
      const beat = Math.sin(elapsed * 0.011);
      const pump = Math.max(0, beat) * -6 * r;
      return {
        head: { y: Math.max(0, beat) * 2 * r, rotate: -2 * r },
        extras: {
          "arm.right": {
            x: -24 * r,
            y: (1 - r) * ARM_DOWN + pump - 26 * r,
            opacity: r > 0.02 ? 1 : 0
          },
          "forearm.right": { rotate: beat * 2 * r },
          "hand.open": { display: false },
          "hand.fist": { display: true },
          thumb: { display: true }
        }
      };
    }
  };
  var thinkGesture = {
    id: "think",
    description: "Looks up with a cartoon thought bubble while working something out.",
    duration: 2600,
    kind: "code",
    requires: ["thoughtBubble"],
    step: ({ p, elapsed }) => {
      const k = smoothstep(p / 0.16) * (1 - smoothstep((p - 0.86) / 0.14));
      const pop = 0.15 + 0.85 * k + Math.sin(Math.min(1, p / 0.16) * Math.PI) * 0.12;
      const dot = (i) => ({
        y: Math.max(0, Math.sin(elapsed * 8e-3 - i * 0.9)) * -5 * k
      });
      return {
        gaze: { x: 2.6 * k, y: -2.4 * k },
        head: { y: 1 * k, rotate: 4 * k },
        extras: {
          thoughtBubble: { x: -8, y: 12, scale: pop * 1.12, opacity: k > 0.02 ? 1 : 0 },
          "thoughtDot.1": dot(0),
          "thoughtDot.2": dot(1),
          "thoughtDot.3": dot(2)
        }
      };
    }
  };
  var STANDARD_GESTURES = {
    wave: waveGesture,
    thumbs_up: thumbsUpGesture,
    think: thinkGesture,
    bow: bowGesture,
    nod: nodGesture
  };

  // src/packs/sakura/art.ts
  var SAKURA_ART = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 500 500" data-persona-avatar="{{uid}}">        <defs>
          <style>
            svg[data-persona-avatar="{{uid}}"] .bg { fill: var(--persona-avatar-bg, transparent); }
            svg[data-persona-avatar="{{uid}}"] .hair-back { fill: #B3927B; stroke: #3D2B22; stroke-width: 2.4; stroke-linecap: round; stroke-linejoin: round; }
            svg[data-persona-avatar="{{uid}}"] .hair-front { fill: #C8A992; stroke: #3D2B22; stroke-width: 2.4; stroke-linecap: round; stroke-linejoin: round; }
            svg[data-persona-avatar="{{uid}}"] .skin { fill: #FFF6EE; stroke: #3D2B22; stroke-width: 2.4; stroke-linecap: round; stroke-linejoin: round; }
            svg[data-persona-avatar="{{uid}}"] .skin-no-stroke { fill: #FFF6EE; stroke: none; }
            svg[data-persona-avatar="{{uid}}"] .skin-shadow { fill: #F0D8C8; stroke: none; }
            svg[data-persona-avatar="{{uid}}"] .shirt { fill: #FFFFFF; stroke: #3D2B22; stroke-width: 2.4; stroke-linecap: round; stroke-linejoin: round; }
            svg[data-persona-avatar="{{uid}}"] .line { fill: none; stroke: #3D2B22; stroke-width: 2.4; stroke-linecap: round; stroke-linejoin: round; }
            svg[data-persona-avatar="{{uid}}"] .line-thin { fill: none; stroke: #3D2B22; stroke-width: 1.5; stroke-linecap: round; stroke-linejoin: round; }
            svg[data-persona-avatar="{{uid}}"] .lash-fill { fill: #332018; stroke: none; }
            svg[data-persona-avatar="{{uid}}"] .blush { fill: #E89E96; opacity: 0.5; transition: opacity 0.2s ease; }
            svg[data-persona-avatar="{{uid}}"] .blush-slash { stroke: #D98279; stroke-width: 1.3; stroke-linecap: round; }
            svg[data-persona-avatar="{{uid}}"] .hair-shine { fill: #FFF8F2; opacity: 0.65; }
            svg[data-persona-avatar="{{uid}}"] .mouth-teeth { fill: #FFFDFB; stroke: none; }
            svg[data-persona-avatar="{{uid}}"] .mouth-tongue { fill: #E07A72; stroke: none; }
            svg[data-persona-avatar="{{uid}}"] .mouth-tongue-tip { fill: #EE968E; stroke: none; }
          </style>

          <clipPath id="bust-clip-{{uid}}">
            <rect width="500" height="438" />
          </clipPath>
          <clipPath id="face-clip-{{uid}}">
            <path data-part="faceClip" d="M 175 185 C 175 220, 177 248, 188 266 C 200 284, 234 302, 250 302 C 266 302, 300 284, 312 266 C 323 248, 325 220, 325 185 C 325 110, 175 110, 175 185 Z" />
          </clipPath>

          <clipPath id="eye-clip-L-{{uid}}">
            <path d="M 184 224 C 192 208, 219 208, 228 224 C 224 242, 192 243, 184 224 Z" />
          </clipPath>
          <clipPath id="eye-clip-R-{{uid}}">
            <path d="M 316 224 C 308 208, 281 208, 272 224 C 276 242, 308 243, 316 224 Z" />
          </clipPath>

          <clipPath id="mouth-clip-{{uid}}">
            <path data-part="mouthClip" d="M 239 275 Q 250 273 261 275 Q 263 288 250 289 Q 237 288 239 275 Z" />
          </clipPath>
        </defs>

        <!-- Plain Background -->
        <rect width="500" height="500" class="bg" />

        <!-- Upper-Body Breathing Group -->
        <g data-role="root">
          <!-- Hair Back -->
          <g id="hair-back-group-{{uid}}">
            <path class="hair-back" d="
              M 250 74
              C 168 74, 142 135, 136 215
              C 130 295, 114 355, 126 425
              C 133 408, 139 396, 144 385
              C 142 408, 148 426, 158 438
              L 342 438
              C 352 426, 358 408, 356 385
              C 361 396, 367 408, 374 425
              C 386 355, 370 295, 364 215
              C 358 135, 332 74, 250 74 Z" />
          </g>

          <g clip-path="url(#bust-clip-{{uid}})">
            <!-- Raised arm, shared by the open-palm and thumbs-up poses. -->
            <g data-role="arm.right" style="opacity: 0;" transform="translate(0, 90)">
              <g data-role="forearm.right">
                <g data-role="hand.open">
                  <path class="skin" d="
                    M 378 349 Q 378 326 374 314
                    C 372 309 362 303 358 291
                    Q 355 281 347 270 C 343 264 347 261 352 264
                    C 360 268 363 278 367 280 Q 370 281 370 274
                    L 372 246 C 373 235 379 234 379 244 L 379 267
                    Q 379 272 381 267 L 389 237 C 392 227 398 227 396 238
                    L 390 268 Q 389 274 392 269 L 404 243
                    C 409 233 414 235 411 245 L 401 274 Q 399 280 403 275
                    L 416 259 C 423 251 427 254 422 262 L 409 284
                    C 405 291 403 305 396 314 Q 392 321 398 345 Z" />
                  <path class="skin-shadow" d="
                    M 361 291 Q 368 305 380 308 Q 389 312 397 303
                    Q 395 311 392 316 Q 388 320 391 330
                    L 381 333 Q 380 319 376 313 Q 364 303 361 291 Z" />
                  <path class="line-thin" d="M 374 284 Q 381 284 388 289" />
                </g>
                <g data-role="hand.fist" style="display: none;">
                  <path class="skin" d="M 377 355 L 379 332 Q 387 326 397 332 L 399 353 Z" />
                  <g data-role="thumb">
                    <path class="skin" d="M 378 298 C 374 288, 375 276, 381 270 C 387 264, 396 267, 396 276 C 396 284, 395 292, 394 298 Z" />
                    <path class="line-thin" d="M 382 277 C 385 273, 391 274, 392 279" />
                  </g>
                  <path class="skin" d="M 372 304 C 372 296, 378 292, 386 292 L 404 292 C 411 292, 415 297, 415 304 L 415 324 C 415 334, 407 339, 397 339 L 386 339 C 377 339, 372 334, 372 324 Z" />
                  <path class="line-thin" d="M 375 303 C 384 308, 402 308, 412 303 M 374 313 C 384 318, 403 318, 413 313 M 375 323 C 385 327, 402 327, 412 323" />
                </g>
                <!-- The cuff overlaps the wrist throughout its arc. -->
                <path class="shirt" d="
                  M 372 338 Q 387 341 401 333
                  C 403 353 408 390 400 414 Q 396 430 384 432
                  C 368 432 347 421 334 411 Q 329 398 337 383
                  Q 352 390 360 401 Q 368 375 372 338 Z" />
                <path fill="#EDE4DE" d="M 337 405 Q 355 415 361 399
                  Q 360 414 382 426 Q 359 421 337 405 Z" />
                <path class="line-thin" d="M 371 348 Q 386 351 402 343 M 360 401 Q 361 409 367 414" />
              </g>
            </g>
          </g>

          <!-- Torso / Neck / Shoulders -->
          <g id="torso-group-{{uid}}">
            <path class="skin-no-stroke" d="M 231 288 L 269 288 C 268 318, 272 344, 298 360 L 250 405 L 202 360 C 228 344, 232 318, 231 288 Z" />
            <path data-part="chinShadow" class="skin-shadow" d="M 231 292 L 269 292 L 269 314 C 256 325, 244 325, 231 314 Z" />
            <path class="line" d="M 231 292 C 232 318, 228 344, 202 360" />
            <path class="line" d="M 269 292 C 268 318, 272 344, 298 360" />
            <path class="line-thin" d="M 208 363 C 222 368, 234 371, 244 373" />
            <path class="line-thin" d="M 292 363 C 278 368, 266 371, 256 373" />
            <path class="shirt" d="M 134 438 C 142 396, 166 374, 202 360 C 226 392, 274 392, 298 360 C 334 374, 358 396, 366 438 Z" />
            <path class="line-thin" d="M 194 364 C 222 400, 278 400, 306 364" />
          </g>

          <!-- Head Group (Speech Micro-Nod) -->
          <g data-role="head">
            <!-- Ears -->
            <path class="skin" d="M 177 218 C 160 214, 158 248, 179 255 Z" />
            <path class="line-thin" d="M 167 227 C 171 230, 171 240, 168 244" />
            <path class="skin" d="M 323 218 C 340 214, 342 248, 321 255 Z" />
            <path class="line-thin" d="M 333 227 C 329 230, 329 240, 332 244" />

            <!-- Face Base -->
            <path data-part="faceBase" class="skin-no-stroke" d="M 175 185 C 175 220, 177 248, 188 266 C 200 284, 234 302, 250 302 C 266 302, 300 284, 312 266 C 323 248, 325 220, 325 185 C 325 110, 175 110, 175 185 Z" />

            <!-- Bangs Shadow (Clipped) -->
            <g clip-path="url(#face-clip-{{uid}})">
              <path class="skin-shadow" d="
                M 154 202
                L 176 222 L 188 172 L 202 213 L 222 165 L 244 221
                L 254 162 L 262 219 L 288 168 L 298 213 L 312 172
                L 324 222 L 346 202 L 346 120 L 154 120 Z" />
            </g>

            <!-- Jawline Stroke -->
            <path data-part="jawline" class="line" d="M 175 195 C 175 222, 177 248, 188 266 C 200 284, 234 302, 250 302 C 266 302, 300 284, 312 266 C 323 248, 325 222, 325 195" />

            <!-- Anime Blush -->
            <g id="blush-group-{{uid}}">
              <ellipse data-role="blush.left" cx="194" cy="249" rx="14" ry="6.5" class="blush" />
              <ellipse data-role="blush.right" cx="306" cy="249" rx="14" ry="6.5" class="blush" />
              <line x1="189" y1="247" x2="186" y2="252" class="blush-slash" />
              <line x1="195" y1="247" x2="192" y2="252" class="blush-slash" />
              <line x1="201" y1="247" x2="198" y2="252" class="blush-slash" />
              <line x1="299" y1="247" x2="296" y2="252" class="blush-slash" />
              <line x1="305" y1="247" x2="302" y2="252" class="blush-slash" />
              <line x1="311" y1="247" x2="308" y2="252" class="blush-slash" />
            </g>

            <!-- Eyes Group -->
            <g id="eyes-group-{{uid}}">
              <g data-role="eyes.open">
                <!-- Left Eye -->
                <g clip-path="url(#eye-clip-L-{{uid}})">
                  <rect x="180" y="205" width="52" height="40" fill="#FFFDFB" />
                  <path d="M 180 205 L 232 205 L 232 218 Q 206 212 180 220 Z" fill="#E8DCD3" />
                  <g data-role="pupil.left">
                    <ellipse cx="208" cy="226" rx="13.5" ry="16" fill="#8C654D" />
                    <path d="M 194 210 L 222 210 L 222 226 Q 208 230 194 226 Z" fill="#4A3224" />
                    <ellipse cx="208" cy="227" rx="5.5" ry="7" fill="#2B1A10" />
                    <path d="M 199 234 Q 208 240 217 234" fill="none" stroke="#DEB89C" stroke-width="2.5" stroke-linecap="round" />
                    <ellipse cx="198" cy="219" rx="4.5" ry="5.2" transform="rotate(-15 198 219)" fill="#FFFFFF" />
                    <circle cx="215" cy="233" r="2.2" fill="#FFFFFF" />
                    <circle cx="215" cy="217" r="1.2" fill="#FFFFFF" />
                  </g>
                </g>
                <path class="line-thin" d="M 190 207 C 200 200, 216 200, 225 209" />
                <path class="lash-fill" d="
                  M 229 224
                  C 221 208, 197 207, 186 220
                  Q 181 220, 177 215
                  Q 180 223, 185 225
                  C 196 213, 219 213, 227 225 Z" />
                <path class="line" d="M 189 216 L 183 210" />
                <path class="line-thin" d="M 197 241 Q 208 244 218 240" />

                <!-- Right Eye -->
                <g clip-path="url(#eye-clip-R-{{uid}})">
                  <rect x="268" y="205" width="52" height="40" fill="#FFFDFB" />
                  <path d="M 268 205 L 320 205 L 320 220 Q 294 212 268 218 Z" fill="#E8DCD3" />
                  <g data-role="pupil.right">
                    <ellipse cx="292" cy="226" rx="13.5" ry="16" fill="#8C654D" />
                    <path d="M 278 210 L 306 210 L 306 226 Q 292 230 278 226 Z" fill="#4A3224" />
                    <ellipse cx="292" cy="227" rx="5.5" ry="7" fill="#2B1A10" />
                    <path d="M 283 234 Q 292 240 301 234" fill="none" stroke="#DEB89C" stroke-width="2.5" stroke-linecap="round" />
                    <ellipse cx="284" cy="219" rx="4.5" ry="5.2" transform="rotate(-15 284 219)" fill="#FFFFFF" />
                    <circle cx="301" cy="233" r="2.2" fill="#FFFFFF" />
                    <circle cx="301" cy="217" r="1.2" fill="#FFFFFF" />
                  </g>
                </g>
                <path class="line-thin" d="M 275 209 C 284 200, 300 200, 310 207" />
                <path class="lash-fill" d="
                  M 271 224
                  C 279 208, 303 207, 314 220
                  Q 319 220, 323 215
                  Q 320 223, 315 225
                  C 304 213, 281 213, 273 225 Z" />
                <path class="line" d="M 311 216 L 317 210" />
                <path class="line-thin" d="M 282 240 Q 292 244 303 241" />
              </g>

              <!-- Closed Blinking Eyelids -->
              <g data-role="eyes.closed" style="display: none;">
                <path class="line-thin" d="M 190 214 C 200 209, 216 209, 225 215" />
                <path class="line" d="M 181 230 Q 205 241 228 231" />
                <path class="line-thin" d="M 185 232 L 179 236" />
                <path class="line-thin" d="M 196 236 L 193 241" />
                <path class="line-thin" d="M 275 215 C 284 209, 300 209, 310 214" />
                <path class="line" d="M 272 231 Q 295 241 319 230" />
                <path class="line-thin" d="M 315 232 L 321 236" />
                <path class="line-thin" d="M 304 236 L 307 241" />
              </g>
            </g>

            <!-- Nose -->
            <path d="M 250 252 L 254 257 L 250 259 Z" fill="#E6C7B2" />
            <path class="line-thin" d="M 249 252 L 248 257 L 250 259" />

            <!-- 2D Continuous Parameterized Mouth Rig -->
            <g data-role="mouth">
              <ellipse data-part="mouthBlush" cx="250" cy="280" rx="5.5" ry="2.2" class="blush" />
              <g data-part="mouthInterior" clip-path="url(#mouth-clip-{{uid}})" style="display: none;">
                <rect x="230" y="266" width="40" height="32" fill="#782E2E" />
                <ellipse data-part="mouthTongue" cx="250" cy="287" rx="9" ry="6.5" class="mouth-tongue" />
                <ellipse data-part="mouthTongueTip" cx="250" cy="288.5" rx="6" ry="3.8" class="mouth-tongue-tip" />
                <path data-part="mouthTeeth" d="M 238 273 L 262 273 L 261 277.5 Q 250 278.5 239 277.5 Z" class="mouth-teeth" />
                <path data-part="mouthLowerTeeth" d="M 241 286 Q 250 285 259 286 L 258 289 L 242 289 Z" class="mouth-teeth" style="opacity: 0;" />
              </g>
              <path data-part="mouthOutline" class="line-thin" d="M 241 276 Q 250 282 259 276" />
            </g>

            <!-- Side Hair Locks -->
            <g id="side-lock-L-{{uid}}">
              <path class="hair-front" d="
                M 174 160
                C 152 210, 146 280, 154 350
                C 158 388, 168 416, 180 434
                C 176 410, 175 388, 178 365
                C 182 384, 188 400, 196 412
                C 196 372, 192 325, 187 272
                C 182 232, 178 198, 184 165 Z" />
              <path class="line-thin" d="M 168 250 C 164 295, 166 340, 174 380" />
            </g>
            <g id="side-lock-R-{{uid}}">
              <path class="hair-front" d="
                M 326 160
                C 348 210, 354 280, 346 350
                C 342 388, 332 416, 320 434
                C 324 410, 325 388, 322 365
                C 318 384, 312 400, 304 412
                C 304 372, 308 325, 313 272
                C 318 232, 322 198, 316 165 Z" />
              <path class="line-thin" d="M 332 250 C 336 295, 334 340, 326 380" />
            </g>

            <!-- Bangs + Shine Highlights -->
            <g id="bangs-group-{{uid}}">
              <path class="hair-front" d="
                M 248 74
                C 236 52, 260 44, 272 56
                C 260 54, 252 60, 254 74
                C 328 74, 352 128, 346 196
                Q 335 208, 324 216
                Q 319 190, 312 165
                Q 306 188, 298 206
                Q 293 182, 288 160
                Q 276 190, 262 212
                Q 258 182, 254 154
                Q 250 186, 244 214
                Q 232 186, 222 158
                Q 212 185, 202 206
                Q 195 184, 188 165
                Q 181 190, 176 216
                Q 165 208, 154 196
                C 148 128, 172 74, 248 74 Z" />
              <path class="hair-shine" d="M 192 142 Q 204 148 212 140 L 208 154 Q 198 160 188 154 Z" />
              <path class="hair-shine" d="M 232 136 Q 246 142 252 135 L 250 150 Q 240 155 230 148 Z" />
              <path class="hair-shine" d="M 262 136 Q 272 142 282 136 L 285 150 Q 273 155 264 148 Z" />
              <path class="hair-shine" d="M 294 142 Q 302 148 310 142 L 314 154 Q 304 160 296 154 Z" />
              <path class="line-thin" d="M 250 76 C 232 95, 224 125, 222 158" />
              <path class="line-thin" d="M 250 76 C 268 95, 282 125, 288 160" />
            </g>

            <!-- Eyebrows -->
            <g id="eyebrows-group-{{uid}}">
              <path data-role="brow.left" class="line-thin" d="M 188 192 Q 206 184 222 193" />
              <path data-role="brow.right" class="line-thin" d="M 278 193 Q 294 184 312 192" />
            </g>
          </g>


          <!-- Cartoon thought bubble (shown by think()) -->
          <g data-role="thoughtBubble" style="opacity: 0;">
            <g stroke="#3D2B22" stroke-width="2.4" fill="#3D2B22">
              <circle cx="300" cy="92" r="19" /><circle cx="322" cy="76" r="23" /><circle cx="350" cy="82" r="21" />
              <circle cx="364" cy="102" r="17" /><circle cx="336" cy="112" r="19" /><circle cx="308" cy="112" r="15" />
              <circle cx="296" cy="136" r="8" /><circle cx="288" cy="152" r="5" />
            </g>
            <g fill="#FFFFFF">
              <circle cx="300" cy="92" r="19" /><circle cx="322" cy="76" r="23" /><circle cx="350" cy="82" r="21" />
              <circle cx="364" cy="102" r="17" /><circle cx="336" cy="112" r="19" /><circle cx="308" cy="112" r="15" />
              <circle cx="296" cy="136" r="8" /><circle cx="288" cy="152" r="5" />
              <rect x="300" y="78" width="60" height="34" />
            </g>
            <g fill="#3D2B22">
              <circle data-role="thoughtDot.1" cx="318" cy="96" r="4.2" />
              <circle data-role="thoughtDot.2" cx="334" cy="96" r="4.2" />
              <circle data-role="thoughtDot.3" cx="350" cy="96" r="4.2" />
            </g>
          </g>

          <!-- Bottom Chest Cut Mask -->
          <rect x="100" y="435" width="300" height="25" class="bg" />
        </g>
</svg>`;

  // src/packs/sakura/emotions.ts
  var SAKURA_EMOTIONS = DEFAULT_EMOTIONS;

  // src/packs/sakura/gestures.ts
  var SAKURA_GESTURES = {
    ...STANDARD_GESTURES,
    wave: {
      ...waveGesture,
      step({ p }) {
        const raised = smoothstep(p / 0.23) * smoothstep((1 - p) / 0.25);
        const swing = smoothstep((p - 0.14) / 0.12) * smoothstep((0.87 - p) / 0.14);
        const phase = (p - 0.2) / 0.62 * 4 * Math.PI;
        return {
          head: { rotate: -2.5 * raised, y: -raised },
          extras: {
            // Unfold from the shoulder under the side lock before waving at cheek height.
            "arm.right": {
              x: -55 * (1 - raised),
              rotate: 160 * (1 - raised),
              scale: 0.78 + 0.22 * raised,
              opacity: smoothstep(raised / 0.18)
            },
            "forearm.right": { rotate: 5 * swing * Math.sin(phase) },
            "hand.open": { rotate: 10 * swing * Math.sin(phase - 0.55), display: true },
            "hand.fist": { display: false }
          }
        };
      }
    }
  };

  // src/packs/sakura/manifest.ts
  var SAKURA_MANIFEST = {
    version: 1,
    name: "sakura",
    parts: {
      faceBase: '[data-part="faceBase"]',
      faceClip: '[data-part="faceClip"]',
      jawline: '[data-part="jawline"]',
      chinShadow: '[data-part="chinShadow"]',
      mouthBlush: '[data-part="mouthBlush"]',
      mouthInterior: '[data-part="mouthInterior"]',
      mouthClip: '[data-part="mouthClip"]',
      mouthOutline: '[data-part="mouthOutline"]',
      mouthTongue: '[data-part="mouthTongue"]',
      mouthTongueTip: '[data-part="mouthTongueTip"]',
      mouthTeeth: '[data-part="mouthTeeth"]',
      mouthLowerTeeth: '[data-part="mouthLowerTeeth"]'
    },
    mouth: { strategy: "parametric" },
    pivots: {
      head: [250, 290],
      "eyes.open": [250, 225],
      "arm.right": [337, 398],
      "forearm.right": [357, 411],
      "hand.open": [386, 339],
      thoughtBubble: [292, 140]
    },
    brows: {
      left: "M 188 {s} Q 206 {c} 222 {e}",
      right: "M 278 {s} Q 294 {c} 312 {e}"
    }
  };

  // src/packs/sakura/renderer.ts
  function createSakuraMouthRenderer() {
    let curJaw = 0;
    return ({ parts, mouth, dt }) => {
      const p = parts;
      const {
        mouthInterior,
        mouthOutline,
        mouthBlush,
        mouthClip,
        mouthTeeth,
        mouthLowerTeeth,
        mouthTongue,
        mouthTongueTip,
        faceBase,
        faceClip,
        jawline,
        chinShadow
      } = p;
      if (!mouthInterior || !mouthOutline || !mouthBlush || !mouthClip || !mouthTeeth || !mouthLowerTeeth || !mouthTongue || !mouthTongueTip || !faceBase || !faceClip || !jawline || !chinShadow) {
        return;
      }
      const curOpenY = mouth.open;
      const curLipPress = mouth.lipPress;
      const curFricative = mouth.fricative;
      const effectiveForm = mouth.form;
      const baseHalfW = 9.2 + effectiveForm * 2.4 + curLipPress * 0.9 - (effectiveForm < 0 ? Math.abs(effectiveForm) * 1.4 : 0);
      const halfW = Math.max(5, Math.min(11.6, baseHalfW));
      const leftX = (250 - halfW).toFixed(2);
      const rightX = (250 + halfW).toFixed(2);
      const cornerY = 276.4 - effectiveForm * 0.9 + curLipPress * 0.8;
      if (curOpenY < 0.06 || curLipPress > 0.65) {
        mouthInterior.style.display = "none";
        const midDip = curLipPress > 0.3 ? 0.8 * (1 - curLipPress) : 5.4;
        const midY = (cornerY + midDip).toFixed(2);
        const cY = cornerY.toFixed(2);
        mouthOutline.setAttribute("d", `M ${leftX} ${cY} Q 250 ${midY} ${rightX} ${cY}`);
        mouthOutline.setAttribute("fill", "none");
        mouthBlush.setAttribute("cy", (parseFloat(midY) + 0.8).toFixed(2));
        mouthBlush.setAttribute("rx", (5.5 - curLipPress * 1.2).toFixed(1));
      } else {
        mouthInterior.style.display = "block";
        const openPx = curOpenY * 14.5;
        const topY = 276.2 - Math.min(3.2, openPx * 0.24);
        const botY = 276.8 + openPx * 0.86;
        const roundFactor = effectiveForm < 0 ? Math.abs(effectiveForm) : 0;
        const sideCtrlSpread = halfW * (1.02 - roundFactor * 0.15);
        const ctrlLX = (250 - sideCtrlSpread).toFixed(2);
        const ctrlRX = (250 + sideCtrlSpread).toFixed(2);
        const cY = cornerY.toFixed(2);
        const tY = topY.toFixed(2);
        const bY = botY.toFixed(2);
        const openPath = `M ${leftX} ${cY} Q 250 ${tY} ${rightX} ${cY} C ${ctrlRX} ${bY}, ${ctrlLX} ${bY}, ${leftX} ${cY} Z`;
        mouthClip.setAttribute("d", openPath);
        mouthOutline.setAttribute("d", openPath);
        mouthOutline.setAttribute("fill", "none");
        const teethDrop = 2.2 + curFricative * 1.2 + Math.max(0, effectiveForm) * 0.6;
        const teethBot = (topY + teethDrop).toFixed(2);
        mouthTeeth.setAttribute(
          "d",
          `M 237 ${tY} L 263 ${tY} L 262 ${teethBot} Q 250 ${(parseFloat(teethBot) + 0.7).toFixed(2)} 238 ${teethBot} Z`
        );
        mouthLowerTeeth.style.opacity = curFricative > 0.35 || effectiveForm > 0.45 && curOpenY < 0.42 ? "0.85" : "0";
        const lowTeethTop = (botY - 2.2).toFixed(2);
        mouthLowerTeeth.setAttribute(
          "d",
          `M 241 ${lowTeethTop} Q 250 ${(parseFloat(lowTeethTop) - 0.5).toFixed(2)} 259 ${lowTeethTop} L 258 ${(botY + 1).toFixed(2)} L 242 ${(botY + 1).toFixed(2)} Z`
        );
        const tongueCy = (botY - 1.2).toFixed(2);
        const tongueRx = (8.5 + effectiveForm * 1.2).toFixed(1);
        mouthTongue.setAttribute("cy", tongueCy);
        mouthTongue.setAttribute("rx", tongueRx);
        mouthTongueTip.setAttribute("cy", (parseFloat(tongueCy) + 1.3).toFixed(2));
        mouthBlush.setAttribute("cy", (botY + 2.2).toFixed(2));
      }
      const targetJaw = curOpenY * 2.8 - curLipPress * 0.3;
      curJaw = smooth(curJaw, targetJaw, 0.35, dt);
      const jawY = (302 + curJaw).toFixed(2);
      const jawCtrlY = (284 + curJaw * 0.68).toFixed(2);
      const cheekY = (266 + curJaw * 0.32).toFixed(2);
      const faceD = `M 175 185 C 175 220, 177 248, 188 ${cheekY} C 200 ${jawCtrlY}, 234 ${jawY}, 250 ${jawY} C 266 ${jawY}, 300 ${jawCtrlY}, 312 ${cheekY} C 323 248, 325 220, 325 185 C 325 110, 175 110, 175 185 Z`;
      faceBase.setAttribute("d", faceD);
      faceClip.setAttribute("d", faceD);
      jawline.setAttribute(
        "d",
        `M 175 195 C 175 222, 177 248, 188 ${cheekY} C 200 ${jawCtrlY}, 234 ${jawY}, 250 ${jawY} C 266 ${jawY}, 300 ${jawCtrlY}, 312 ${cheekY} C 323 248, 325 222, 325 195`
      );
      const shadowDrop = (325 + curJaw * 1.15).toFixed(2);
      chinShadow.setAttribute(
        "d",
        `M 231 292 L 269 292 L 269 314 C 256 ${shadowDrop}, 244 ${shadowDrop}, 231 314 Z`
      );
    };
  }

  // src/packs/sakura/index.ts
  var sakura = {
    id: "sakura",
    name: "Sakura",
    createRig: () => svgRig(SAKURA_ART, SAKURA_MANIFEST, { renderMouth: createSakuraMouthRenderer() }),
    emotions: SAKURA_EMOTIONS,
    gestures: SAKURA_GESTURES,
    defaultEmotion: "neutral"
  };

  // src/packs/pebble/art.ts
  var PEBBLE_ART = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 500 500" data-persona-avatar="{{uid}}">
  <defs>
    <style>
      svg[data-persona-avatar="{{uid}}"] .body { fill: #E7E2D9; stroke: #2B2B2B; stroke-width: 4; }
      svg[data-persona-avatar="{{uid}}"] .shade { fill: #D6CFC2; }
      svg[data-persona-avatar="{{uid}}"] .ink { fill: #2B2B2B; }
      svg[data-persona-avatar="{{uid}}"] .eye { fill: #FFFFFF; stroke: #2B2B2B; stroke-width: 3; }
      svg[data-persona-avatar="{{uid}}"] .white { fill: #FFFFFF; }
      svg[data-persona-avatar="{{uid}}"] .line { fill: none; stroke: #2B2B2B; stroke-width: 6; stroke-linecap: round; stroke-linejoin: round; }
      svg[data-persona-avatar="{{uid}}"] .blush { fill: #E8A29A; opacity: 0.4; transition: opacity 0.2s ease; }
      svg[data-persona-avatar="{{uid}}"] .tongue { fill: #D9776F; }
    </style>
  </defs>

  <g data-role="root">
    <g data-role="head">
      <ellipse class="body" cx="250" cy="275" rx="170" ry="150" />
      <path class="shade" d="M 130 330 Q 250 420 372 330 Q 350 405 250 420 Q 150 405 130 330 Z" />

      <g data-role="eyes.open">
        <ellipse class="eye" cx="190" cy="240" rx="30" ry="34" />
        <ellipse class="eye" cx="310" cy="240" rx="30" ry="34" />
        <g data-role="pupil.left">
          <circle class="ink" cx="190" cy="244" r="14" />
          <circle class="white" cx="195" cy="238" r="4.5" />
        </g>
        <g data-role="pupil.right">
          <circle class="ink" cx="310" cy="244" r="14" />
          <circle class="white" cx="315" cy="238" r="4.5" />
        </g>
      </g>
      <g data-role="eyes.closed" style="display: none;">
        <path class="line" d="M 160 246 Q 190 266 220 246" />
        <path class="line" d="M 280 246 Q 310 266 340 246" />
      </g>

      <ellipse data-role="blush.left" class="blush" cx="140" cy="295" rx="24" ry="13" />
      <ellipse data-role="blush.right" class="blush" cx="360" cy="295" rx="24" ry="13" />

      <g data-role="mouth">
        <g data-mouth="rest">
          <path class="line" d="M 220 322 Q 250 342 280 322" />
        </g>
        <g data-mouth="open" style="display: none;">
          <path class="ink" d="M 220 316 Q 250 308 280 316 Q 276 366 250 368 Q 224 366 220 316 Z" />
          <ellipse class="tongue" cx="250" cy="354" rx="15" ry="9" />
        </g>
        <g data-mouth="wide" style="display: none;">
          <path class="ink" d="M 210 320 Q 250 312 290 320 Q 282 348 250 350 Q 218 348 210 320 Z" />
          <rect class="white" x="224" y="320" width="52" height="9" rx="2" />
        </g>
        <g data-mouth="round" style="display: none;">
          <ellipse class="ink" cx="250" cy="338" rx="17" ry="22" />
        </g>
        <g data-mouth="closed" style="display: none;">
          <path class="line" d="M 226 332 L 274 332" />
        </g>
        <g data-mouth="teeth" style="display: none;">
          <path class="ink" d="M 214 322 Q 250 314 286 322 Q 278 344 250 346 Q 222 344 214 322 Z" />
          <rect class="white" x="226" y="323" width="48" height="12" rx="2" />
        </g>
      </g>
    </g>
  </g>
</svg>`;

  // src/packs/pebble/index.ts
  var PEBBLE_MANIFEST = {
    version: 1,
    name: "pebble",
    mouth: {
      strategy: "swap",
      shapes: {
        rest: '[data-mouth="rest"]',
        A: '[data-mouth="open"]',
        E: '[data-mouth="wide"]',
        I: '[data-mouth="wide"]',
        O: '[data-mouth="round"]',
        U: '[data-mouth="round"]',
        M: '[data-mouth="closed"]',
        S: '[data-mouth="teeth"]'
      }
    },
    pivots: { head: [250, 300] }
  };
  var PEBBLE_EMOTIONS = {
    neutral: { blushOpacity: 0.4, blushScale: 1, mouthFormBias: 0 },
    happy: { blushOpacity: 0.75, blushScale: 1.15, mouthFormBias: 0.25 },
    thinking: { blushOpacity: 0.35, blushScale: 0.95, mouthFormBias: -0.1 },
    surprised: { blushOpacity: 0.3, blushScale: 0.85, mouthFormBias: -0.2 },
    shy: { blushOpacity: 0.95, blushScale: 1.35, mouthFormBias: 0.15 },
    sad: { blushOpacity: 0.2, blushScale: 0.85, mouthFormBias: -0.25 }
  };
  var pebble = {
    id: "pebble",
    name: "Pebble",
    createRig: () => svgRig(PEBBLE_ART, PEBBLE_MANIFEST),
    emotions: PEBBLE_EMOTIONS,
    // the same standard set as every pack; the arm/bubble ones report as unsupported for this rig
    gestures: STANDARD_GESTURES,
    defaultEmotion: "neutral"
  };

  // src/tools/avatar-tools.ts
  function filter(items, rule) {
    return items.filter(
      (i) => (!rule?.allow || rule.allow.includes(i.id)) && !(rule?.deny ?? []).includes(i.id)
    );
  }
  function getAvatarTools(avatar, opts = {}) {
    const emotionName = opts.names?.emotion ?? "set_avatar_emotion";
    const reactionName = opts.names?.reaction ?? "trigger_avatar_reaction";
    const emotions = filter(avatar.emotions.list(), opts.emotions);
    const gestures = filter(
      avatar.gestures.list().filter((g) => g.supported),
      opts.gestures
    );
    const emotionIds = emotions.map((e) => e.id);
    const reactionIds = ["blink", ...gestures.map((g) => g.id)];
    const clean = (text) => text.trim().replace(/[.\s]+$/, "");
    const emotionLines = emotions.map(
      (e) => e.description ? `${e.id}: ${clean(e.description)}` : e.id
    );
    const reactionLines = [
      "blink: a quick blink",
      ...gestures.map((g) => `${g.id}: ${clean(g.description)}`)
    ];
    const tools = [];
    if (emotionIds.length > 0) {
      tools.push({
        name: emotionName,
        description: `Change the avatar's facial emotion. Call it whenever you want the avatar to look happy, thoughtful, surprised, shy, sad or neutral. Available: ${emotionLines.join(", ")}.`,
        parameters: {
          type: "object",
          properties: {
            emotion: {
              type: "string",
              enum: emotionIds,
              description: "The emotion to show on the avatar\u2019s face."
            }
          },
          required: ["emotion"],
          additionalProperties: false
        },
        run(args) {
          const emotion = args?.emotion;
          if (typeof emotion !== "string" || !emotionIds.includes(emotion)) {
            throw new Error(
              `Unknown emotion "${String(emotion)}". Use one of: ${emotionIds.join(", ")}.`
            );
          }
          avatar.setEmotion(emotion);
          return { emotion };
        }
      });
    }
    tools.push({
      name: reactionName,
      description: `Trigger a short physical reaction on the avatar (a gesture). Available: ${reactionLines.join("; ")}.`,
      parameters: {
        type: "object",
        properties: {
          reaction: {
            type: "string",
            enum: reactionIds,
            description: "The reaction to perform."
          }
        },
        required: ["reaction"],
        additionalProperties: false
      },
      run(args) {
        const reaction = args?.reaction;
        if (typeof reaction !== "string" || !reactionIds.includes(reaction)) {
          throw new Error(
            `Unknown reaction "${String(reaction)}". Use one of: ${reactionIds.join(", ")}.`
          );
        }
        if (reaction === "blink") avatar.blink();
        else void avatar.play(reaction);
        return { triggered: reaction };
      }
    });
    return tools;
  }
  return __toCommonJS(index_exports);
})();

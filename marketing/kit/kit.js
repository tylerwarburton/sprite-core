// Watches, phones and a finger for three.js. How to use them: README.md. The shapes come from kit.py through export.py.
import * as THREE from 'three';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { clone } from 'three/examples/jsm/utils/SkeletonUtils.js';

const METAL = { silver: '#C9CCD1', graphite: '#4A4D52', black: '#17181A', gold: '#D8BE9A' };
export const WATCHES = ['classic', 'slim', 'pebble'];
export const PHONES = ['slab', 'flip'];
const loaded = {};

export async function loadKit(base = './models/') {
  const l = new GLTFLoader();
  await Promise.all([hand(base), ...[...WATCHES, ...PHONES, 'finger'].map(async n => { loaded[n] ??= (await l.loadAsync(base + n + '.glb')).scene; })]);
}

async function hand(base) {
  const pic = async (n, color) => { const t = await new THREE.TextureLoader().loadAsync(base + n); t.flipY = false; t.anisotropy = 8; if (color) t.colorSpace = THREE.SRGBColorSpace; return t; };
  loaded.hand ??= { ...await (await fetch(base + 'hand.json')).json(), map: await pic('hand-skin.jpg', true), bumpMap: await pic('hand-bump.jpg') };
}

function copy(name) {
  if (!loaded[name]) throw new Error(`No model "${name}". Call loadKit() first. There are: ${Object.keys(loaded).join(', ')}`);
  const g = clone(loaded[name]), mats = {};
  g.traverse(o => {
    if (!o.isMesh) return;
    o.castShadow = true;
    const n = o.material.name.replace(/\.\d+$/, '');
    o.material = mats[n] ??= o.material.clone();
  });
  const out = new THREE.Group();
  out.add(g);
  out.mats = mats;
  return out;
}

const paint = (d, names, c) => { if (c) for (const n of names) d.mats[n]?.color.set(METAL[c] ?? c); };

function device(name, w, h) {
  const d = copy(name);
  const faces = []; // two on a folding phone
  let top;
  d.traverse(o => { if (o.name.startsWith('display')) faces.push(o); if (o.name === 'top') top = o; });
  const box = new THREE.Box3();
  for (const f of faces) box.union(new THREE.Box3().setFromBufferAttribute(f.geometry.attributes.position));
  d.face = { w: box.max.x - box.min.x, h: box.max.y - box.min.y, z: box.max.z };
  const canvas = document.createElement('canvas');
  canvas.width = w; canvas.height = h;
  const ctx = canvas.getContext('2d'), map = new THREE.CanvasTexture(canvas);
  map.flipY = false; map.colorSpace = THREE.SRGBColorSpace; map.anisotropy = 16;
  const lit = new THREE.MeshBasicMaterial({ map, toneMapped: false });
  // Only what the glass mirrors, added on top of the app.
  const shine = new THREE.MeshPhysicalMaterial({ color: 0, roughness: .04, metalness: 0, specularIntensity: .7, transparent: true, blending: THREE.AdditiveBlending, depthWrite: false });
  for (const f of faces) {
    f.material = lit;
    f.castShadow = f.receiveShadow = false;
    const glass = new THREE.Mesh(f.geometry, shine);
    glass.position.z = .002;
    glass.renderOrder = 1;
    f.add(glass);
  }
  d.canvas = canvas; d.ctx = ctx; d.after = () => {};
  /** what: ctx => { draw }, or a picture or canvas that fills the screen. Gives back what the function gave. */
  d.setScreen = what => {
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.fillStyle = '#000'; ctx.fillRect(0, 0, w, h);
    const r = typeof what === 'function' ? what(ctx) : void ctx.drawImage(what, 0, 0, w, h);
    ctx.restore();
    d.after();
    map.needsUpdate = true;
    return r;
  };
  /** The piece that carries the screen at height v. */
  d.part = v => top && v < .5 ? top : d;
  /** Folding phones: 0 is open and flat, 1.5 is a right angle. */
  d.setFold = a => { if (top) top.rotation.x = a; };
  /** Where a point of the screen is in the scene, lift centimetres above the glass. */
  d.point = (u, v, lift = 0) => { const p = d.part(v); p.updateWorldMatrix(true, false); return p.localToWorld(new THREE.Vector3((u - .5) * d.face.w, (.5 - v) * d.face.h, d.face.z + lift)); };
  d.setScreen(() => {});
  return d;
}

/** metal: silver, graphite, black, gold or a color. band: a color. */
export function makeWatch({ model = 'classic', metal, band } = {}) {
  const d = device(model, 900, 900), buttons = [];
  let ring, crown;
  d.traverse(o => { if (o.name === 'ring') ring = o; if (o.name === 'crown') crown = o; if (/^button/.test(o.name)) buttons.push(o); });
  buttons.sort((a, b) => b.position.y - a.position.y);
  const home = buttons.map(b => b.position.clone());
  paint(d, ['steel', 'satin'], metal);
  paint(d, ['band'], band);
  d.mats.band.envMapIntensity = .6; // or light colors wash out
  d.dialKind = ring ? 'ring' : crown ? 'crown' : null;
  d.crown = crown;
  /** Turns the ring around the screen, or rolls the crown at the side. */
  d.setDial = a => { d.dial = a; if (ring) ring.rotation.z = -a; if (crown) crown.rotation.x = -a; };
  d.pressButton = (i, k = 1) => { const b = buttons[i]; if (b) b.position.copy(home[i]).add(new THREE.Vector3(-.09 * k, 0, 0).applyQuaternion(b.quaternion)); };
  /** A point on a button, for a finger. */
  d.buttonPoint = (i, lift = 0) => { d.updateWorldMatrix(true, true); return buttons[i].localToWorld(new THREE.Vector3(.15 + lift, 0, 0)); };
  d.setDial(0);
  return d;
}

/** clock: the time in the status bar, or null for none. */
export function makePhone({ model = 'slab', frame, back, clock = '9:41' } = {}) {
  const d = device(model, 1080, 2340);
  paint(d, ['frame'], frame);
  paint(d, ['back'], back);
  d.clock = clock;
  d.after = () => { if (d.clock) statusBar(d.ctx, d.clock); };
  d.after();
  return d;
}

function statusBar(g, clock) {
  const u = 3, y = 20 * u, [r, gr, b] = g.getImageData(540, 100, 1, 1).data;
  g.save();
  g.fillStyle = g.strokeStyle = r * .3 + gr * .6 + b * .1 > 140 ? '#111418' : '#E9ECF1';
  g.font = `600 ${14 * u}px Inter, Roboto, sans-serif`; g.textBaseline = 'middle'; g.textAlign = 'left'; g.letterSpacing = '0px';
  g.fillText(clock, 26 * u, y + u);
  let x = 1080 - 26 * u;
  const pill = (a, c, w, h, q) => { g.beginPath(); g.roundRect(a, c, w, h, q); g.fill(); };
  pill(x - 21 * u, y - 5 * u, 19 * u, 10 * u, 3 * u); pill(x - 1.2 * u, y - 2 * u, 1.6 * u, 4 * u, u);
  x -= 29 * u;
  for (let i = 0; i < 4; i++) pill(x - (3 - i) * 4 * u - 2.6 * u, y + 5 * u - (i + 1) * 2.5 * u, 2.6 * u, (i + 1) * 2.5 * u, .6 * u);
  x -= 28 * u;
  g.lineWidth = 1.9 * u;
  for (const q of [7.6, 4.6]) { g.beginPath(); g.arc(x, y + 4.6 * u, q * u, -Math.PI * .75, -Math.PI * .25); g.stroke(); }
  g.beginPath(); g.moveTo(x, y + 5 * u); g.arc(x, y + 5 * u, 2.8 * u, -Math.PI * .75, -Math.PI * .25); g.fill();
  g.restore();
}

/** A right hand that points. Its tip is where the group is; it leans towards the camera. */
export function makeFinger({ skin = '#BF8A6E', sleeve, size = .78 } = {}) {
  const f = copy('finger'), info = loaded.hand, bones = {}, rest = {};
  const tint = new THREE.Color(skin).multiplyScalar(1.2);
  f.traverse(o => {
    if (o.isBone) { bones[o.name] = o; rest[o.name] = o.quaternion.clone(); }
    if (o.isMesh) { o.frustumCulled = false; o.receiveShadow = true; }
  });
  const old = f.mats.skin;
  f.mats.skin = new THREE.MeshPhysicalMaterial({ map: info.map, bumpMap: info.bumpMap, bumpScale: 2.2, color: tint, roughness: .5, envMapIntensity: .5, sheen: .3, sheenColor: new THREE.Color('#E88A70'), sheenRoughness: .5 });
  f.traverse(o => { if (o.material === old) o.material = f.mats.skin; });
  paint(f, ['sleeve'], sleeve);
  // The pulp of the index finger, as a point on its last bone.
  const pad = new THREE.Object3D(), [px, py, pz] = info.pads.finger2;
  f.updateMatrixWorld(true);
  pad.position.copy(bones['finger2-3'].worldToLocal(new THREE.Vector3(px, pz, -py)));
  bones['finger2-3'].add(pad);

  const spot = document.createElement('canvas'), sc = spot.getContext('2d');
  spot.width = spot.height = 128;
  const fade = sc.createRadialGradient(64, 64, 0, 64, 64, 64);
  for (const [k, a] of [[0, 1], [.35, .8], [.7, .22], [1, 0]]) fade.addColorStop(k, `rgba(0,0,0,${a})`);
  sc.fillStyle = fade; sc.fillRect(0, 0, 128, 128);
  const shade = new THREE.Mesh(new THREE.PlaneGeometry(1, 1.25), new THREE.MeshBasicMaterial({ map: new THREE.CanvasTexture(spot), transparent: true, depthWrite: false }));
  shade.matrixAutoUpdate = false; shade.renderOrder = 2;
  f.add(shade);

  const X = new THREE.Vector3(1, 0, 0), Z = new THREE.Vector3(0, 0, 1), RAD = Math.PI / 180, eu = new THREE.Euler();
  const bend = (name, x, z = 0) => bones[name].quaternion.copy(rest[name]).multiply(new THREE.Quaternion().setFromEuler(eu.set(x * RAD, 0, z * RAD)));
  const clamp = (x, a, b) => Math.min(b, Math.max(a, x)), soft = x => { x = clamp(x, 0, 1); return x * x * (3 - 2 * x); };
  /** The fingers for one moment. curl: how far the index finger is drawn in, in degrees. press: 0 in the air, 1 on the glass. */
  const fingers = (curl, press) => {
    for (const [n, [a, b, c, side]] of Object.entries(info.poses.point)) {
      const k = n === 'finger2' ? 1 : n === 'finger1' ? .12 : .16; // the others move along a little
      bend(n + '-1', a + curl * k * .45, side);
      bend(n + '-2', b + curl * k * .75);
      bend(n + '-3', c + curl * k * .3 - (n === 'finger2' ? press * 14 : 0)); // the tip gives way when it presses
    }
  };
  const tip = new THREE.Vector3(), q = new THREE.Quaternion(), local = new THREE.Vector3();
  /** Where the tip is, seen from the wrist, for these angles. */
  const reach = (yaw, pitch, curl, press, out) => {
    fingers(curl, press);
    for (const n of ['lowerarm01', 'lowerarm02', 'wrist', 'metacarpal1', 'finger2-1', 'finger2-2', 'finger2-3']) bones[n].updateMatrix();
    out.copy(pad.position);
    for (let o = pad.parent; o && o !== f; o = o.parent) { o.updateMatrix(); out.applyMatrix4(o.matrix); }
    return out.applyQuaternion(q.setFromAxisAngle(Z, yaw)).applyQuaternion(new THREE.Quaternion().setFromAxisAngle(X, pitch)).multiplyScalar(size);
  };
  const BASE = -38 * RAD;
  /**
   * Puts the tip on a point of the device. The finger and the wrist share the way from home: the finger leads, the arm follows.
   * at and home are in the device's own space, in centimetres.
   */
  const place = (d, part, at, home, lift, lean, side, follow = .45, flat = false) => {
    const press = 1 - soft(lift / .25), pitch0 = BASE + lean, far = Math.max(0, lift - 1.4), glass = at.clone();
    glass.z -= lift;
    // From further away it comes and goes past the lower edge, not straight at the camera.
    const slide = new THREE.Vector3(far * .3, -far, -far * .6);
    at = at.clone().add(slide); home = home.clone().add(slide);
    const wrist = home.clone().sub(reach(side, pitch0, 0, 1, tip)).add(new THREE.Vector3((at.x - home.x) * follow, (at.y - home.y) * follow, (at.z - home.z) * .8));
    // Three angles share the way. Each is held back a little, so the hand stays near its relaxed pose and never jumps to another one.
    const v0 = [side, pitch0, 0], hold = [25, 40, .0012], v = [...v0];
    const miss = w => reach(w[0], w[1], w[2], press, local).add(wrist).sub(at);
    for (let n = 0; n < 6; n++) {
      const e = miss(v).clone(), J = [.01, .01, 1].map((h, i) => { const w = [...v]; w[i] += h; return miss(w).clone().sub(e).divideScalar(h); });
      const g = new THREE.Vector3(...J.map((j, i) => j.dot(e) + hold[i] * (v[i] - v0[i])));
      const m = J.flatMap((r, i) => J.map((c, k) => r.dot(c) + (i === k ? hold[i] : 0)));
      g.applyMatrix3(new THREE.Matrix3().set(...m).invert());
      v[0] -= g.x; v[1] -= g.y; v[2] -= g.z;
    }
    wrist.sub(miss(v)); // what the angles can't reach, the arm does
    part.updateWorldMatrix(true, false);
    const t = new THREE.Vector3(), s = new THREE.Vector3(), r = new THREE.Quaternion();
    part.matrixWorld.decompose(t, r, s);
    f.position.copy(part.localToWorld(wrist));
    f.quaternion.copy(r).multiply(new THREE.Quaternion().setFromAxisAngle(X, v[1])).multiply(new THREE.Quaternion().setFromAxisAngle(Z, v[0]));
    f.scale.copy(s).multiplyScalar(size);
    if (f.parent) { f.parent.updateWorldMatrix(true, false); f.applyMatrix4(f.parent.matrixWorld.clone().invert()); }
    // The dark spot under the tip, which makes it look as if it touches.
    shade.visible = flat && lift < 1.6;
    f.updateMatrixWorld(true);
    shade.matrix.copy(f.matrixWorld).invert().multiply(part.matrixWorld).multiply(new THREE.Matrix4().compose(glass.add(new THREE.Vector3(0, -.12, .01)), new THREE.Quaternion(), new THREE.Vector3().setScalar((1.5 + lift * 1.2) * size)));
    shade.material.opacity = .6 * (1 - soft(lift / 1.6));
  };
  /** Tip on the screen at u, v (0 to 1 from the top left), lift centimetres above it. It stays there when the device moves, if you call it for every frame. side turns the hand, in radians: more than 0 brings it in from the right. */
  f.touch = (d, u, v, lift = 0, { lean = 0, side = 0, home = [.5, .5], follow } = {}) => {
    const part = d.part(v), own = p => part.worldToLocal(p);
    d.updateWorldMatrix(true, true);
    place(d, part, own(d.point(u, v, lift)), own(d.point(home[0], d.part(home[1]) === part ? home[1] : v, 0)), lift, lean, side, follow, true);
  };
  /** Tip on the ring, or on the crown, moved along by angle from where it started (clockwise from the top, in radians). */
  f.turn = (w, angle, lift = 0, { start = 1.2, lean = 0, side = 0 } = {}) => {
    if (!w.dialKind) throw new Error('This watch has no dial. Swipe with touch() instead.');
    w.updateWorldMatrix(true, true);
    if (w.dialKind === 'crown') { // a stroke upwards, as far as a finger reaches
      const c = w.crown.position, on = (b, l) => new THREE.Vector3(c.x + .13, c.y + .33 * Math.sin(b), c.z + .33 * Math.cos(b) + l);
      return place(w, w, on(clamp(angle - .5, -.9, .9), lift), on(0, 0), lift, lean, side, .3);
    }
    const on = (a, l) => new THREE.Vector3(1.95 * Math.sin(a), 1.95 * Math.cos(a), .4 + l);
    place(w, w, on(start + angle, lift), on(start + .5, 0), lift, lean, side, .5);
  };
  return f;
}

const ease = x => { x = Math.min(1, Math.max(0, x)); return x * x * x * (x * (6 * x - 15) + 10); };

/**
 * One swipe, the way a finger does it: down, along, and off again while it still moves. t in seconds.
 * Gives { u, v, lift } for touch(), and moved, 0 to 1: how far the page has gone. While the finger is on the glass the page sticks to it, then it glides on.
 */
export function swipe(t, { from = [.78, .55], to = [.3, .5], down = .22, drag = .30, up = .34, high = 1.1 } = {}) {
  const a = (t - down) / drag, k = a <= 0 ? 0 : a < 1 ? a * a * (2.2 - 1.2 * a) : 1 + (1 - Math.exp(-(t - down - drag) * 7)) * .16;
  const lift = t < down ? high * (1 - ease(t / down)) : a < 1 ? 0 : high * ease((t - down - drag) / up);
  const bow = Math.sin(Math.PI * Math.min(1, Math.max(0, k))) * .03; // a wrist swings, it doesn't draw straight lines
  const held = Math.abs(to[0] - from[0]) + Math.abs(to[1] - from[1]), left = 1 - Math.min(1, held);
  const moved = a <= 0 ? 0 : a < 1 ? k * (1 - left) : 1 - left * Math.exp(-(t - down - drag) * 9) ;
  return { u: from[0] + (to[0] - from[0]) * k, v: from[1] + (to[1] - from[1]) * k - bow, lift, moved, touching: t >= down && a < 1 };
}

/** The way back from one swipe to the next, through the air. k from 0 to 1, over about half a second that starts when the first one lifts off. */
export function between(a, b, k) {
  k = ease(k);
  const m = n => a[n] + (b[n] - a[n]) * k;
  return { ...(k < .5 ? a : b), u: m('u'), v: m('v'), lift: m('lift') };
}

/**
 * Turning a dial in strokes: the finger pushes it round, lifts, goes back and takes it again. t in seconds.
 * Gives { angle, lift } for turn(), and dial, how far the dial has turned altogether, for setDial().
 */
export function strokes(t, { count = 2, by = .9, push = .55, back = .35, down = .25, high = .9 } = {}) {
  t -= down;
  if (t < 0) return { angle: 0, lift: high * (1 - ease(1 + t / down)), dial: 0 };
  const n = Math.min(count - 1, Math.floor(t / (push + back))), x = t - n * (push + back), last = n === count - 1;
  if (x < push) { const k = ease(x / push); return { angle: by * k, lift: 0, dial: by * (n + k) }; }
  const k = (x - push) / back;
  if (last) return { angle: by * (1 + .12 * ease(k)), lift: high * ease(k), dial: by * count };
  return { angle: by * (1 - ease(k)), lift: high * .45 * Math.sin(Math.PI * Math.min(1, k)), dial: by * (n + 1) };
}

/** Light, and a room for metal and glass to mirror. Leaves the background alone. shadow: 0 to 1, for backdrop(). */
export function studio(scene, renderer, { shadow = true } = {}) {
  const room = new THREE.Scene(), ball = new THREE.SphereGeometry(50, 48, 32), at = ball.attributes.position, col = [];
  const stops = [[-1, .03], [-.4, .03], [-.04, .13], [.12, .34], [.9, .8], [1, .8]];
  for (let i = 0; i < at.count; i++) {
    const y = at.getY(i) / 50, k = Math.max(1, stops.findIndex(q => q[0] >= y)), [a, b] = [stops[k - 1], stops[k]], c = a[1] + (b[1] - a[1]) * (y - a[0]) / (b[0] - a[0]);
    col.push(c * .97, c * .98, c * 1.02);
  }
  ball.setAttribute('color', new THREE.Float32BufferAttribute(col, 3));
  room.add(new THREE.Mesh(ball, new THREE.MeshBasicMaterial({ vertexColors: true, side: THREE.BackSide })));
  for (const [x, y, z, w, h, p] of [[-9, 10, 9, 7, 9, 7], [12, 4, 3, 3, 12, 6], [-13, 3, 1, 3, 12, 4.5], [0, 14, 0, 14, 4, 5]]) {
    const m = new THREE.Mesh(new THREE.PlaneGeometry(w, h), new THREE.MeshBasicMaterial({ color: new THREE.Color(p, p, p), side: THREE.DoubleSide }));
    m.position.set(x, y, z); m.lookAt(0, 0, 0); room.add(m);
  }
  const pm = new THREE.PMREMGenerator(renderer);
  scene.environment = pm.fromScene(room, 0, .1, 100).texture;
  renderer.toneMapping = THREE.NoToneMapping;
  const key = new THREE.DirectionalLight(0xffffff, 1.15);
  key.position.set(-9, 13, 14);
  if (shadow) {
    renderer.shadowMap.enabled = true;
    renderer.shadowMap.type = THREE.VSMShadowMap;
    key.castShadow = true;
    key.shadow.mapSize.set(1024, 1024);
    Object.assign(key.shadow.camera, { left: -14, right: 14, top: 14, bottom: -14, near: 1, far: 60 });
    key.shadow.radius = 14; key.shadow.blurSamples = 25; key.shadow.bias = -.0006; key.shadow.normalBias = .03;
  }
  scene.add(key);
  return { key };
}

/** A plain color behind and below, that catches soft shadows. floor and behind in centimetres. */
export function backdrop(color, { floor = -5, behind = 7, curve = 5 } = {}) {
  const line = [[60, floor], [curve - behind, floor]];
  for (let i = 1; i <= 24; i++) { const a = i / 24 * Math.PI / 2; line.push([curve - behind - curve * Math.sin(a), floor + curve * (1 - Math.cos(a))]); }
  line.push([-behind, 60]);
  const v = line.flatMap(([z, y]) => [-80, y, z, 80, y, z]), ix = [];
  for (let i = 0; i < line.length - 1; i++) ix.push(2 * i, 2 * i + 1, 2 * i + 2, 2 * i + 1, 2 * i + 3, 2 * i + 2);
  const g = new THREE.BufferGeometry();
  g.setAttribute('position', new THREE.Float32BufferAttribute(v, 3)); g.setIndex(ix); g.computeVertexNormals();
  const o = new THREE.Group(), shade = new THREE.Mesh(g, new THREE.ShadowMaterial({ opacity: .22, depthWrite: false }));
  shade.receiveShadow = true; shade.renderOrder = -1;
  // Drawn first and without depth, so a hand from below is never cut off by the floor.
  const paper = new THREE.Mesh(g, new THREE.MeshBasicMaterial({ color, side: THREE.DoubleSide, toneMapped: false, depthWrite: false }));
  paper.renderOrder = -2;
  o.add(paper, shade);
  o.setColor = c => paper.material.color.set(c);
  return o;
}

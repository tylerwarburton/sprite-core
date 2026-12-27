// A laptop, the one thing the 3D kit doesn't have, and what is on its screen.
import * as THREE from 'three';
import { canvas, rounded, rnd, clamp, COL, MONO, FONT } from './lib.js';

const SW = 1600, SH = 1000;

function outline(w, h, r) {
  const s = new THREE.Shape(), x = -w / 2, y = -h / 2;
  s.moveTo(x + r, y); s.lineTo(x + w - r, y); s.absarc(x + w - r, y + r, r, -Math.PI / 2, 0);
  s.lineTo(x + w, y + h - r); s.absarc(x + w - r, y + h - r, r, 0, Math.PI / 2);
  s.lineTo(x + r, y + h); s.absarc(x + r, y + h - r, r, Math.PI / 2, Math.PI);
  s.lineTo(x, y + r); s.absarc(x + r, y + r, r, Math.PI, 1.5 * Math.PI);
  return s;
}
function slab(w, h, d, r, material, bevel = 0.04) {
  const b = Math.min(bevel, d / 2 - 0.001);
  const e = new THREE.ExtrudeGeometry(outline(w - 2 * b, h - 2 * b, Math.max(0.01, r - b)), { depth: d - 2 * b, bevelEnabled: true, bevelSize: b, bevelThickness: b, bevelSegments: 5, curveSegments: 20 });
  e.translate(0, 0, -d / 2 + b);
  return new THREE.Mesh(e, material);
}
const flat = (mesh, x, y, z) => { mesh.rotation.x = -Math.PI / 2; mesh.position.set(x, y, z); return mesh; };

export function makeLaptop() {
  const group = new THREE.Group(), c = canvas(SW, SH), x = c.getContext('2d'), map = new THREE.CanvasTexture(c);
  map.colorSpace = THREE.SRGBColorSpace; map.anisotropy = 8;
  const metal = new THREE.MeshPhysicalMaterial({ color: 0xaab1bb, metalness: 0.85, roughness: 0.38 });
  const black = new THREE.MeshPhysicalMaterial({ color: 0x07090c, roughness: 0.25, clearcoat: 1 }), keys = new THREE.MeshStandardMaterial({ color: 0x14181f, roughness: 0.65 });
  const lid = new THREE.Group();
  const back = slab(5.5, 3.55, 0.09, 0.2, metal, 0.035); back.position.y = 1.78; lid.add(back);
  const glass = slab(5.4, 3.45, 0.02, 0.17, black, 0.005); glass.position.set(0, 1.78, 0.046); lid.add(glass);
  const e = new THREE.ShapeGeometry(outline(5.16, 3.225, 0.08), 20), p = e.attributes.position, uv = e.attributes.uv;
  for (let i = 0; i < p.count; i++) uv.setXY(i, p.getX(i) / 5.16 + 0.5, p.getY(i) / 3.225 + 0.5);
  const screen = new THREE.Mesh(e, new THREE.MeshBasicMaterial({ map, toneMapped: false })); screen.position.set(0, 1.79, 0.06); lid.add(screen);
  lid.position.set(0, 0.03, -1.72); lid.rotation.x = -0.2; group.add(lid);
  group.add(flat(slab(5.5, 3.6, 0.13, 0.22, metal, 0.045), 0, -0.05, 0.1));
  group.add(flat(slab(4.86, 1.62, 0.02, 0.07, black, 0.005), 0, 0.012, -0.62));
  for (let r = 0; r < 5; r++) for (let k = 0; k < 14; k++) {
    const space = r === 4 && k > 3 && k < 9;
    if (space && k !== 6) continue;
    group.add(flat(slab(space ? 1.68 : 0.305, 0.27, 0.03, 0.045, keys, 0.01), -2.2 + k * 0.3385, 0.03, -1.24 + r * 0.31));
  }
  group.add(flat(slab(1.9, 1.12, 0.012, 0.09, new THREE.MeshStandardMaterial({ color: 0x969da8, metalness: 0.5, roughness: 0.45 }), 0.004), 0, 0.014, 0.98));
  group.setScreen = paint => { x.save(); paint(x); x.restore(); map.needsUpdate = true; };
  return group;
}

/** A window for each agent, all writing away. The badges float in front of them. */
export function laptopDesk(x, t, agents) {
  const q = x.createLinearGradient(0, 0, SW, SH);
  q.addColorStop(0, '#22344F'); q.addColorStop(1, '#121B29');
  x.fillStyle = q; x.fillRect(0, 0, SW, SH);
  agents.forEach((a, i) => {
    const step = (SW - 94) / agents.length, w = step - 30, l = 62 + i * step, h = 720, top = 140 + (i % 2) * 34;
    x.fillStyle = '#0D131CE6'; rounded(x, l, top, w, h, 26); x.fill();
    x.fillStyle = a.color; rounded(x, l + 28, top + 30, 90, 12, 6); x.fill();
    const busy = clamp((t - 0.1) / 2.6) * 21 + i * 0.7;
    for (let j = 0; j < 9; j++) {
      const row = busy - Math.max(0, Math.floor(busy) - 8) - j, n = Math.max(0, Math.floor(busy) - 8) + j;
      if (row <= 0) continue;
      x.fillStyle = n % 4 === 1 ? a.color + 'B0' : '#FFFFFF38';
      rounded(x, l + 28 + (n % 3 === 2 ? 26 : 0), top + 392 + j * 34, (90 + 100 * rnd(n * 7 + i * 31)) * clamp(row), 13, 6); x.fill();
    }
  });
}

const N = 25, FINDER = [[0, 0], [N - 7, 0], [0, N - 7]];
/** Looks like a QR code and opens nothing: only the three corners are right. */
export function fakeCode(x, size) {
  const z = size / N;
  x.fillStyle = COL.ink;
  for (let i = 0; i < N; i++) for (let j = 0; j < N; j++) {
    const f = FINDER.find(([a, b]) => i >= a - 1 && i < a + 8 && j >= b - 1 && j < b + 8);
    let on = rnd(i * 31 + j * 7.3) > 0.5;
    if (f) { const d = Math.max(Math.abs(i - f[0] - 3), Math.abs(j - f[1] - 3)); on = d === 3 || d < 2; }
    if (on) x.fillRect(i * z, j * z, z + 0.4, z + 0.4);
  }
}

/** The one command, and the code it answers with. */
export function laptopSetup(x, { typed, code, blink }) {
  const command = 'npx opencoms', n = Math.floor(typed * command.length);
  x.fillStyle = '#0B0F15'; x.fillRect(0, 0, SW, SH);
  x.fillStyle = '#171D27'; x.fillRect(0, 0, SW, 74);
  ['#FF5F57', '#FEBC2E', '#28C840'].forEach((c, i) => { x.fillStyle = c; x.beginPath(); x.arc(52 + i * 44, 37, 13, 0, 7); x.fill(); });
  x.font = `600 104px ${MONO}`; x.textBaseline = 'middle'; x.textAlign = 'left';
  x.fillStyle = COL.yellow; x.fillText('>', 100, 210);
  x.fillStyle = '#fff'; x.fillText(command.slice(0, n), 206, 210);
  const w = x.measureText('n').width;
  if (code <= 0 && blink) x.fillRect(212 + n * w, 156, 52, 106);
  if (code > 0) {
    x.save(); x.translate(800, 640); x.scale(code, code);
    x.fillStyle = '#fff'; rounded(x, -280, -280, 560, 560, 34); x.fill();
    x.translate(-240, -240); fakeCode(x, 480); x.restore();
  }
}

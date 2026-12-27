// The shared 3D watches, phone and hand (marketing/kit), placed by pixels: "this wide, with its middle here".
// The kit measures in centimetres. Size on the picture comes from the distance to the camera, never from scaling.
import * as THREE from 'three';
import { loadKit, makeFinger, makePhone, makeWatch, studio } from '../../kit/kit.js';
import { loadScreens } from '../../app-screens/lib.js';
import { drawPhone } from '../../app-screens/phone.js';
import { drawWatch } from '../../app-screens/watch.js';
import { ease } from '../../short-videos/src/stage.js';

const FOV = 15, WATCH = 4.7, PHONE = 16;

export async function makeDevices(S, { logos, look }) {
  await Promise.all([loadKit('/marketing/kit/models/'), loadScreens({ root: '/' })]);
  const { W, H } = S, R = new THREE.WebGLRenderer({ antialias: true, alpha: true, preserveDrawingBuffer: true });
  R.setSize(W, H, false); R.setClearColor(0, 0);
  const scene = new THREE.Scene(), cam = new THREE.PerspectiveCamera(FOV, W / H, .5, 600), tan = Math.tan(FOV * Math.PI / 360);
  studio(scene, R, { shadow: false });
  const all = [], add = o => { scene.add(o); all.push(o); return o; };
  const place = (o, size) => (x, y, px, rx = 0, ry = 0, rz = 0) => {
    const z = size * H / (2 * tan * px), u = 2 * tan * z / H;
    o.visible = px > 2; o.position.set((x - W / 2) * u, (H / 2 - y) * u, -z); o.rotation.set(rx, ry, rz); o.updateMatrixWorld(true);
  };
  const w = add(makeWatch(look)), p = add(makePhone({ model: 'slab' })), hand = add(makeFinger());
  let spots = {};
  return {
    canvas: R.domElement,
    hide() { for (const o of all) o.visible = false; },
    render() { R.render(scene, cam); },
    watch: {
      place: place(w, WATCH),
      dial: a => w.setDial(a),
      screen: state => { spots = w.setScreen(ctx => drawWatch(ctx, state, { logos })) ?? {}; },
      /**
       * The hand comes in, rests on a button (by name) or a spot [u, v] from `down` to `up`, and leaves. t in seconds.
       * Call it after place() and screen().
       */
      tap(t, spot, down, up, side = .35) {
        if (t < down - .75 || t > up + .6) return;
        const lift = t < down ? 9 * (1 - ease(Math.min(1, (t - down + .75) / .75))) : t > up ? 9 * ease((t - up) / .6) : 0;
        const [u, v] = spots[spot] ?? spot;
        hand.visible = lift < 8.9; hand.touch(w, Array.isArray(spot) ? u : u + .1, v, lift, { side });
      },
    },
    phone: { place: place(p, PHONE), screen: state => p.setScreen(ctx => drawPhone(ctx, state, { logos })) },
  };
}

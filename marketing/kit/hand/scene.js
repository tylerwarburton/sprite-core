// The hand at work, 10 seconds: it turns the dial, swipes, and taps Allow.
import * as THREE from 'three';
import { loadKit, makeWatch, makePhone, makeFinger, studio, backdrop, swipe, between, strokes } from '../kit.js';
import { loadScreens } from '../../app-screens/lib.js';
import { drawWatch } from '../../app-screens/watch.js';
import { drawPhone } from '../../app-screens/phone.js';

const W = 1920, H = 1080, logos = new URLSearchParams(location.search).has('letters') ? 'letters' : 'all';
const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true, preserveDrawingBuffer: true });
renderer.setSize(W, H);
document.body.append(renderer.domElement);
const scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera(17, W / H, 1, 200);
const pages = [{ agent: 'claude' }, { agent: 'chatgpt' }, { agent: 'grok' }, { agent: 'openclaw' }];
const ask = { from: 'openclaw', title: 'Send an email', to: 'sam@example.com', about: "Saturday's drive", text: "Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map." };
let ring, slim, pebble, finger, wall;
window.seconds = 10;

window.ready = (async () => {
  await Promise.all([loadKit('/marketing/kit/models/'), loadScreens({ root: '/' })]);
  studio(scene, renderer);
  scene.add(wall = backdrop('#FFCA25', { floor: -7 }));
  ring = makeWatch(); slim = makeWatch({ model: 'slim' }); pebble = makeWatch({ model: 'pebble' });
  for (const w of [ring, slim, pebble]) { w.scale.setScalar(1.9); w.rotation.set(.1, .22, 0); w.position.set(-1.2, 1, 0); scene.add(w); }
  finger = makeFinger();
  scene.add(finger);
})();

const ease = x => { x = Math.min(1, Math.max(0, x)); return x * x * (3 - 2 * x); };
/** The hand comes in and leaves again: extra height above the glass. */
const away = (t, from, to) => 9 * (1 - ease((t - from) / .55)) + 9 * ease((t - to) / .5);

/** t in seconds. The same t always gives the same picture. */
window.frame = t => {
  const part = t < 4.2 ? 0 : t < 7.2 ? 1 : 2;
  [ring, slim, pebble].forEach((w, i) => { w.visible = i === part; });
  wall.setColor(['#FFCA25', '#5CC3F5', '#3FBF7A'][part]);
  camera.position.set(Math.sin(t * .25) * 1.2, .3, 42); camera.lookAt(0, .2, 0);
  if (part === 0) {
    const s = strokes(t - .7, { count: 3, by: .8 });
    ring.setDial(s.dial);
    ring.setScreen(c => drawWatch(c, { pages, page: Math.min(3, s.dial / .8) }, { logos }));
    finger.turn(ring, s.angle, s.lift + away(t, .1, 3.7));
  } else if (part === 1) {
    const x = t - 4.2, a = swipe(x - .6), b = swipe(x - 1.6), s = between(a, b, (x - 1.2) / .55);
    slim.setScreen(c => drawWatch(c, { pages, page: Math.min(1, a.moved) + Math.min(1, b.moved) }, { logos }));
    finger.touch(slim, s.u, s.v, s.lift + away(x, .1, 2.45));
  } else {
    const x = t - 7.2, tap = Math.abs(x - 1.35) < .11 ? 1 : 0, k = ease((x - 1.6) / .3);
    const spots = pebble.setScreen(c => drawWatch(c, { pages, page: 3, ask: { ...ask, scroll: 1, shown: 1 - k }, press: { allow: tap } }, { logos }));
    const [u, v] = spots?.allow ?? [.5, .6];
    finger.touch(pebble, u + .17, v + .01, .9 * Math.min(1, Math.abs(x - 1.35) / .25) ** 1.6 + away(x, .15, 1.75));
  }
  renderer.render(scene, camera);
};

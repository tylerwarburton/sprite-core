// The kit in one picture: node shoot.js, or open index.html on a local server.
import * as THREE from 'three';
import { loadKit, makeWatch, makePhone, makeFinger, studio, backdrop } from '../kit.js';
import { loadScreens } from '../../app-screens/lib.js';
import { drawWatch } from '../../app-screens/watch.js';
import { drawPhone } from '../../app-screens/phone.js';

const W = 1600, H = 1000, logos = new URLSearchParams(location.search).has('letters') ? 'letters' : 'all';
const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true, preserveDrawingBuffer: true });
renderer.setSize(W, H);
document.body.append(renderer.domElement);
const scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera(17, W / H, 1, 200);
camera.position.set(0, 0, 45);
let watch, phone, finger;

window.ready = (async () => {
  await Promise.all([loadKit('/marketing/kit/models/'), loadScreens({ root: '/' })]);
  studio(scene, renderer);
  scene.add(backdrop('#FFCA25', { floor: -5.2 }));
  watch = makeWatch(); watch.scale.setScalar(1.7); watch.position.set(-4.3, .15, 0); watch.rotation.set(.12, .3, 0);
  phone = makePhone(); phone.scale.setScalar(.62); phone.position.set(4.4, -.1, 0); phone.rotation.set(.05, -.45, 0);
  finger = makeFinger();
  scene.add(watch, phone, finger);
})();

/** t in seconds. The same t always gives the same picture. */
window.frame = t => {
  const turn = Math.min(1, Math.max(0, t - .5));
  watch.setDial(turn * .7);
  watch.setScreen(c => drawWatch(c, { pages: [{ agent: 'claude' }, { agent: 'chatgpt' }, { agent: 'grok' }], page: turn }, { logos }));
  phone.setScreen(c => drawPhone(c, { screen: 'welcome' }, { logos }));
  if (t < 2) finger.turn(watch, turn * .7, Math.max(0, .4 - t) * 4); else finger.touch(watch, .5, .6, Math.max(0, 2.4 - t) * 3);
  renderer.render(scene, camera);
};

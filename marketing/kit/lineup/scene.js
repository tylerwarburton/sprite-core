import * as THREE from 'three';
import { loadKit, makeWatch, makePhone, makeFinger, studio, backdrop } from '../kit.js';
import { loadScreens } from '../../app-screens/lib.js';
import { drawWatch } from '../../app-screens/watch.js';
import { drawPhone } from '../../app-screens/phone.js';
// Every device of the kit side by side, with a hand on each.
const W = 1600, H = 1000, renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true, preserveDrawingBuffer: true });
renderer.setSize(W, H); document.body.append(renderer.domElement);
const scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera(17, W / H, 1, 200);
camera.position.set(0, 0, 58);
const d = [];
let finger;
window.ready = (async () => {
  await Promise.all([loadKit('/marketing/kit/models/'), loadScreens({ root: '/' })]);
  studio(scene, renderer); scene.add(backdrop('#5CC3F5', { floor: -7 }));
  d.push(makeWatch(), makeWatch({ model: 'slim' }), makeWatch({ model: 'pebble' }), makePhone(), makePhone({ model: 'flip' }));
  [[-8.6, 3.2, 1.35], [-1.9, 3.2, 1.35], [-5.2, -4, 1.35], [4.6, 0, .62], [10.4, 0, .62]].forEach(([x, y, s], i) => { d[i].position.set(x, y, 0); d[i].scale.setScalar(s); d[i].rotation.set(.1, i > 2 ? -.4 : .35, 0); });
  finger = makeFinger();
  scene.add(...d, finger);
})();
window.frame = t => {
  d.slice(0, 3).forEach((w, i) => w.setScreen(c => drawWatch(c, { pages: [{ agent: 'claude' }, { agent: 'chatgpt' }, { agent: 'grok' }], page: i }, { logos: new URLSearchParams(location.search).has("letters") ? "letters" : "all" })));
  d.slice(3).forEach(p => p.setScreen(c => drawPhone(c, { screen: 'welcome' }, { logos: new URLSearchParams(location.search).has("letters") ? "letters" : "all" })));
  d[4].setFold(t === 2 ? 1.2 : .3);
  if (t === 1) { d[2].setDial(.6); finger.turn(d[2], .6); } else finger.touch(d[4], .5, t === 2 ? .8 : .3);
  renderer.render(scene, camera);
};

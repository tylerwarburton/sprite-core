// The agents in the video, and their round 3D badges.
import * as THREE from 'three';
import { logoFace, agentOf } from '../../app-screens/lib.js';
import { canvas } from './lib.js';

/**
 * Who is in the video, picked with ?cast= in the address:
 * logos (as it is), letters (real names, no logos), neutral (made-up jobs instead of products, for contests that allow no brands).
 */
const cast = new URLSearchParams(location.search).get('cast') ?? 'logos';
export const LOGOS = cast === 'logos', NEUTRAL = cast === 'neutral';

const real = (id, name, back, color) => ({ id, page: id, name, back, color });
const job = (id, name, letters, back, color) => ({ id, page: { name: `${name} agent`, letters, accent: color }, name, back, color });
/** `page` is what the app's screens are told. `back` colours the whole picture while the dial is on that agent, `name` is the big word. */
export const AGENTS = NEUTRAL ? [
  job('claude', 'Home', 'H', '#D8714F', '#E07A5F'),
  job('chatgpt', 'Work', 'W', '#0F9B78', '#10A37F'),
  job('grok', 'News', 'N', '#4A5568', '#8FA0B8'),
  job('openclaw', 'Mail', 'M', '#DB3F4C', '#F2545B'),
] : [
  real('claude', 'Claude', '#D8714F', '#E07A5F'),
  real('chatgpt', 'ChatGPT', '#0F9B78', '#10A37F'),
  real('grok', 'Grok', '#4A5568', '#D0D3D8'),
  real('openclaw', 'OpenClaw', '#DB3F4C', '#F2545B'),
];
/** What to call one of the four in a screen, by its real id. */
export const pageOf = id => AGENTS.find(a => a.id === id).page;

export function makeBadge(agent) {
  const group = new THREE.Group(), c = canvas(512, 512), info = agentOf(agent.page);
  // Drawn a little larger than the coin's face, so the app's round edge never shows.
  logoFace(c.getContext('2d'), info, 256, 256, 530, LOGOS);
  const map = new THREE.CanvasTexture(c);
  map.colorSpace = THREE.SRGBColorSpace; map.anisotropy = 8;
  const edge = [[0, -0.12], [0.9, -0.12], [0.97, -0.09], [1, -0.03], [1, 0.03], [0.97, 0.09], [0.9, 0.12], [0, 0.12]].map(p => new THREE.Vector2(...p));
  const body = new THREE.LatheGeometry(edge, 96); body.rotateX(Math.PI / 2);
  const surface = LOGOS && info.surface ? info.surface : info.accent;
  group.add(new THREE.Mesh(body, new THREE.MeshPhysicalMaterial({ color: surface, roughness: 0.35, clearcoat: 0.6, side: THREE.DoubleSide })));
  for (const s of [1, -1]) {
    const face = new THREE.Mesh(new THREE.CircleGeometry(0.93, 96), new THREE.MeshBasicMaterial({ map, toneMapped: false }));
    face.position.z = 0.124 * s;
    if (s < 0) face.rotation.y = Math.PI;
    group.add(face);
  }
  return group;
}

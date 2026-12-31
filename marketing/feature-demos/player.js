// Runs in the browser that render.js opens: one demo, one moment at a time.
import { Stage } from './stage.js';
import talk from './demos/talk.js';
import switching from './demos/switch.js';
import approve from './demos/approve.js';
import record from './demos/record.js';
import update from './demos/update.js';
import setup from './demos/setup.js';
import messages from './demos/messages.js';
import pictures from './demos/pictures.js';
import modes from './demos/modes.js';
import voices from './demos/voices.js';
import models from './demos/models.js';
import screens from './demos/screens.js';

const demos = { talk, switch: switching, approve, record, update, setup, messages, pictures, modes, voices, models, screens };

window.openDemo = async ({ id, ...size }) => {
  const demo = demos[id], stage = new Stage(size);
  await stage.open();
  demo.make?.();
  window.drawAt = (t) => {
    stage.begin(demo.colors);
    demo.frame(stage, t);
    stage.render();
    stage.captions(demo.captions, t, demo);
    stage.ending(t, demo.end);
    return stage.picture.toDataURL('image/jpeg', 0.95);
  };
  return { id, duration: demo.duration, end: demo.end, sounds: demo.sounds };
};

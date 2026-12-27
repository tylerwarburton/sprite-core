// node screens.js <CI run id>: takes the store-*.png and letters-*.png screens out of a branch build's log into screens/. Needs the gh command, signed in.
const { execFileSync } = require('child_process'), fs = require('fs'), path = require('path');
const run = process.argv[2];
if (!/^\d+$/.test(run ?? '')) { console.error('Usage: node screens.js <CI run id>'); process.exit(1); }
const gh = (p, ...more) => execFileSync('gh', ['api', p, ...more], { maxBuffer: 1 << 30, encoding: 'utf8' });
const repo = 'repos/tylerwarburton/sprite-core/actions', out = path.join(__dirname, 'screens');
fs.mkdirSync(out, { recursive: true });
let name = null, data = [], count = 0;
for (const raw of gh(`${repo}/jobs/${gh(`${repo}/runs/${run}/jobs`, '--jq', '.jobs[0].id').trim()}/logs`).split('\n')) {
  const line = raw.replace(/^\ufeff?\d{4}-\d\d-\d\dT[\d:.]+Z ?/, '').trim();
  const begin = line.match(/^SHOT-BEGIN ((?:store|letters)-[a-z0-9-]+\.png)$/);
  if (begin) { name = begin[1]; data = []; }
  else if (line === 'SHOT-END') { if (name) { fs.writeFileSync(path.join(out, name), Buffer.from(data.join(''), 'base64')); count++; } name = null; }
  else if (name) data.push(line);
}
console.log(`${count} screens`);

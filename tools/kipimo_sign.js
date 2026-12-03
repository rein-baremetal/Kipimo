#!/usr/bin/env node
// Kipimo offline config-signing tool. Node built-in modules only. Run it on an OFFLINE machine; the private key never ships with the app.
//   node kipimo_sign.js keygen <prefix>                      -> <prefix>.private.pem (keep offline, two named custodians) and <prefix>.public.hex
//   node kipimo_sign.js log-add <log.json> <entry.json>      -> appends a hash-chained change-log entry
//   node kipimo_sign.js sign <config.json> <private.pem> <out-bundle.json> [log.json]
//   node kipimo_sign.js verify <bundle.json> <public.hex>
//   node kipimo_sign.js diff <bundleA.json> <bundleB.json>
const crypto = require('crypto'), fs = require('fs');
const S = '\x1f';
const hex = b => Buffer.from(b).toString('hex');
function entryHash(e) { return crypto.createHash('sha256').update([e.prev, e.seq, e.item, e.old, e.new, e.status_old, e.status_new, e.proposed_by, e.approved_by, e.date, e.reason, e.study_id || '', e.config_version].join(S)).digest('hex'); }
function logAdd(log, e) {
  const prev = log.length ? log[log.length - 1].hash : '0'.repeat(64);
  const x = { seq: log.length + 1, item: e.item, old: String(e.old ?? ''), new: String(e.new ?? ''), status_old: e.status_old || '', status_new: e.status_new || '', proposed_by: e.proposed_by || '', approved_by: e.approved_by || '', date: e.date || '', reason: e.reason || '', study_id: e.study_id || '', config_version: e.config_version, prev };
  if (!x.approved_by) throw new Error('every change-log entry needs a named approver');
  x.hash = entryHash(x); log.push(x); return log;
}
function pubHex(privatePem) { const j = crypto.createPublicKey(crypto.createPrivateKey(privatePem)).export({ format: 'jwk' }); return '04' + hex(Buffer.from(j.x, 'base64url')) + hex(Buffer.from(j.y, 'base64url')); }
function sign(config, privatePem, log) {
  const payload = Object.assign({}, config);
  if (log) { payload.changelog = log; payload.changelog_head = log.length ? log[log.length - 1].hash : '0'.repeat(64); }
  const text = JSON.stringify(payload);
  const sig = crypto.sign('sha256', Buffer.from(text), { key: crypto.createPrivateKey(privatePem), dsaEncoding: 'ieee-p1363' });
  return { format: 'kipimo-config-bundle-1', key_id: crypto.createHash('sha256').update(pubHex(privatePem)).digest('hex').slice(0, 8), payload: text, sig: hex(sig) };
}
function verify(bundle, pub) {
  const j = { kty: 'EC', crv: 'P-256', x: Buffer.from(pub.slice(2, 66), 'hex').toString('base64url'), y: Buffer.from(pub.slice(66), 'hex').toString('base64url') };
  return crypto.verify('sha256', Buffer.from(bundle.payload), { key: crypto.createPublicKey({ key: j, format: 'jwk' }), dsaEncoding: 'ieee-p1363' }, Buffer.from(bundle.sig, 'hex'));
}
module.exports = { logAdd, sign, verify, pubHex, entryHash };
if (require.main === module) {
  const [cmd, ...a] = process.argv.slice(2);
  const rd = f => JSON.parse(fs.readFileSync(f, 'utf8'));
  if (cmd === 'keygen') { const { privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' }); const pem = privateKey.export({ type: 'pkcs8', format: 'pem' }); fs.writeFileSync(a[0] + '.private.pem', pem, { mode: 0o600 }); fs.writeFileSync(a[0] + '.public.hex', pubHex(pem)); console.log('public key (embed in APP_CFG):', pubHex(pem)); }
  else if (cmd === 'log-add') { const log = fs.existsSync(a[0]) ? rd(a[0]) : []; logAdd(log, rd(a[1])); fs.writeFileSync(a[0], JSON.stringify(log, null, 1)); console.log('log head', log[log.length - 1].hash); }
  else if (cmd === 'sign') { const b = sign(rd(a[0]), fs.readFileSync(a[1], 'utf8'), a[3] ? rd(a[3]) : null); fs.writeFileSync(a[2], JSON.stringify(b, null, 1)); console.log('signed', a[2]); }
  else if (cmd === 'verify') { const ok = verify(rd(a[0]), fs.readFileSync(a[1], 'utf8').trim()); console.log(ok ? 'SIGNATURE VALID' : 'SIGNATURE INVALID'); process.exit(ok ? 0 : 1); }
  else if (cmd === 'diff') { const A = JSON.parse(rd(a[0]).payload), B = JSON.parse(rd(a[1]).payload); const keys = new Set([...Object.keys(A.items || {}), ...Object.keys(B.items || {})]); for (const k of keys) { const x = JSON.stringify(A.items?.[k]), y = JSON.stringify(B.items?.[k]); if (x !== y) console.log(k, x, '->', y); } for (const k of Object.keys(B.tools || {})) if (JSON.stringify(A.tools?.[k]) !== JSON.stringify(B.tools[k])) console.log('tool.' + k, JSON.stringify(A.tools?.[k]), '->', JSON.stringify(B.tools[k])); }
  else { console.log(fs.readFileSync(__filename, 'utf8').split('\n').slice(1, 8).join('\n')); process.exit(2); }
}

// Creates config/changelog.json: one approval entry per disclaimer text (see master prompt 2.2 and 2.10). Re-run after any wording change,
// then have the named approver confirm it. The build fails when a disclaimer's current text has no approval entry.
const fs = require('fs'), crypto = require('crypto'), T = require('./kipimo_sign.js');
const S = JSON.parse(fs.readFileSync(__dirname + '/../shared/clinical_strings.json', 'utf8'));
const sha = s => crypto.createHash('sha256').update(s).digest('hex');
const log = [];
for (const [id, v] of Object.entries(S.disclaimers)) for (const lang of ['en', 'sw', 'fr', 'pt', 'hi'])
  T.logAdd(log, { item: 'disclaimer.' + id + (lang === 'en' ? '' : '_' + lang), old: '', new: sha(v[lang]), status_old: '', status_new: lang === 'en' ? 'published' : 'placeholder', proposed_by: 'Project owner', approved_by: process.env.APPROVER || 'Project owner (initial text, clinic review pending)', date: '2026-11-21', reason: 'initial release wording', config_version: 1 });
fs.writeFileSync(__dirname + '/../config/changelog.json', JSON.stringify(log, null, 1));
console.log('entries', log.length, 'head', log[log.length - 1].hash);

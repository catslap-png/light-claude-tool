/**
 * Forwarded texts helper for Ask (the Light Phone Tool).
 *
 * Lets Ask read the text messages YOU chose to forward from your Light Phone
 * to your Gmail, so it can draft a reply for you. Read-only.
 *
 * What it can reach: it only ever looks for emails from
 * no-reply@thelightphone.com titled "Light - Message from ...". It has no
 * code to read other mail, and with the appsscript.json next to this file
 * Google only gives it permission to read mail, never to send, change or
 * delete it. Forwarded notes are ignored.
 *
 * Left out on purpose: texts from 3-6 digit numbers (banks, alerts, login
 * codes), texts that look like login codes, and pictures.
 *
 * Every request must carry the secret Ask key. Run setUpAskKey once to make
 * the key, then copy it from the Execution log to the relay server only.
 * Run newAskKey to replace it (the old key stops working at once).
 */

var LIGHT_SENDER = 'no-reply@thelightphone.com';
var SUBJECT_START = 'Light - Message from';
var DAYS_BACK = 7;
var MAX_EMAILS = 25;
var MAX_TEXTS = 10;
var MAX_TEXT_CHARS = 2000;

function setUpAskKey() {
  var props = PropertiesService.getScriptProperties();
  var key = props.getProperty('ASK_KEY');
  if (!key) {
    key = makeKey_();
    props.setProperty('ASK_KEY', key);
  }
  // Also asks Google for the read-only mail permission, the first time.
  var found = readTexts_('').length;
  Logger.log('Forwarded texts found from the last ' + DAYS_BACK + ' days: ' + found);
  Logger.log('Ask key (paste it on the relay server only): ' + key);
}

function newAskKey() {
  PropertiesService.getScriptProperties().setProperty('ASK_KEY', makeKey_());
  Logger.log('Made a new key. The old one no longer works. Run setUpAskKey to see it.');
}

function makeKey_() {
  return (Utilities.getUuid() + Utilities.getUuid()).replace(/-/g, '');
}

function doGet() {
  return reply_({ error: 'Not available.' });
}

function doPost(e) {
  var p = (e && e.parameter) || {};
  var key = PropertiesService.getScriptProperties().getProperty('ASK_KEY');
  if (!key || !sameText_(String(p.key || ''), key)) {
    return reply_({ error: 'Wrong key.' });
  }
  try {
    var req = JSON.parse(p.request || '{}') || {};
    return reply_({ texts: readTexts_(String(req.from || '')) });
  } catch (err) {
    return reply_({ error: 'The texts script hit an error: ' + String(err).slice(0, 200) });
  }
}

function sameText_(a, b) {
  if (a.length !== b.length) return false;
  var diff = 0;
  for (var i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

function reply_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}

/** Newest forwarded first. `from` narrows it to one sender's name or number. */
function readTexts_(from) {
  // Letters and digits only, so a name can't add search terms of its own.
  var name = from.replace(/[^\p{L}\p{N}]+/gu, ' ').trim().slice(0, 60);
  var query = 'from:' + LIGHT_SENDER + ' subject:"' + SUBJECT_START + '"' +
              ' newer_than:' + DAYS_BACK + 'd';
  if (name) query += ' subject:"' + name + '"';
  var found = Gmail.Users.Messages.list('me', { q: query, maxResults: MAX_EMAILS });
  var out = [];
  var list = (found && found.messages) || [];
  for (var i = 0; i < list.length && out.length < MAX_TEXTS; i++) {
    var text = parseEmail_(Gmail.Users.Messages.get('me', list[i].id, { format: 'full' }));
    if (text) out.push(text);
  }
  return out;
}

function header_(msg, name) {
  var hs = (msg.payload && msg.payload.headers) || [];
  for (var i = 0; i < hs.length; i++) {
    if (String(hs[i].name).toLowerCase() === name) return String(hs[i].value);
  }
  return '';
}

/** One forwarded text, or null if it's something Ask shouldn't see. */
function parseEmail_(msg) {
  // Check the real sender and title again, not just the search result.
  var addr = header_(msg, 'from').replace(/^.*<([^>]*)>.*$/, '$1').trim().toLowerCase();
  if (addr !== LIGHT_SENDER) return null;
  if (header_(msg, 'subject').indexOf(SUBJECT_START) !== 0) return null;

  var parts = { plain: '', html: '', files: 0 };
  collect_(msg.payload, parts);
  var lines = (parts.html ? htmlToText_(parts.html) : parts.plain)
    .split('\n').map(function (l) { return l.trim(); });

  // Layout: intro lines, "From: name", the time, then the text itself.
  var at = -1;
  for (var i = 0; i < lines.length; i++) {
    if (/^From:/.test(lines[i])) { at = i; break; }
  }
  if (at < 0) return null;
  var sender = lines[at].replace(/^From:\s*/, '').trim();
  var rest = lines.slice(at + 1).join('\n').trim().split('\n');
  var when = rest.shift() || '';
  var body = rest.join('\n').replace(/\n{2,}/g, '\n').trim();

  if (/^\d{3,6}$/.test(sender)) return null;
  if (looksLikeLoginCode_(body)) return null;
  if (!body && !parts.files) return null;
  return { from: sender, when: when, text: body.slice(0, MAX_TEXT_CHARS),
           picture: parts.files > 0 };
}

function looksLikeLoginCode_(s) {
  return /\d{4,8}/.test(s) &&
    /(verification|security|login|log-in|sign-in|one[- ]time|2fa|authentication) ?(code|pin|password|passcode)|passcode|\botp\b/i.test(s);
}

function collect_(part, out) {
  if (!part) return;
  if (part.filename) {
    out.files++;
  } else if (part.body && part.body.data) {
    if (part.mimeType === 'text/plain') out.plain += decode_(part.body.data);
    if (part.mimeType === 'text/html') out.html += decode_(part.body.data);
  }
  (part.parts || []).forEach(function (p) { collect_(p, out); });
}

/** Apps Script usually hands over raw bytes, the plain API base64 text. */
function decode_(data) {
  var bytes = typeof data === 'string' ? Utilities.base64DecodeWebSafe(data) : data;
  return Utilities.newBlob(bytes).getDataAsString('UTF-8');
}

function htmlToText_(html) {
  var named = { lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ', amp: '&' };
  return html.replace(/<(head|style|script)\b[\s\S]*?<\/\1>/gi, '')
    .replace(/\r?\n/g, ' ')
    .replace(/<br\s*\/?>|<\/(p|div|tr|li)>/gi, '\n')
    .replace(/<[^>]*>/g, '')
    .replace(/&(#x[0-9a-f]+|#\d+|lt|gt|quot|apos|nbsp|amp);/gi, function (all, e) {
      if (e[0] !== '#') return named[e.toLowerCase()];
      var n = /^#x/i.test(e) ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
      return n > 0 && n <= 0x10ffff ? String.fromCodePoint(n) : '';
    });
}

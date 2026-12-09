/**
 * Shopping list helper for Ask (the Light Phone Tool).
 *
 * Paste this into the shopping list Google Sheet: Extensions > Apps Script.
 * It is the ONLY way Ask's relay can reach your Google account, and it can
 * only touch THIS spreadsheet's "List" tab: read the list, add items, tick
 * them off, and remove them. Nothing else in your Drive, Gmail or Calendar.
 *
 * Every request must carry the secret Ask key. Run setUpAskKey once to make
 * the key, then copy it from the Execution log to the relay server only.
 * Run newAskKey to replace it (the old key stops working at once).
 *
 * Layout: tab "List", row 1 = headings "Item" and "Got it", then one item
 * per row with a checkbox in column B. You (and Claude) can also edit the
 * sheet by hand; blank rows are ignored.
 */

var SHEET_NAME = 'List';

// Only needed if this script was NOT made from inside the Sheet (Extensions >
// Apps Script): put the Sheet's ID between the quotes. The ID is the long
// code in the Sheet's web address, between /d/ and /edit.
var SHEET_ID = '';
var MAX_ITEMS = 300;
var MAX_ITEM_CHARS = 100;

function setUpAskKey() {
  var props = PropertiesService.getScriptProperties();
  var key = props.getProperty('ASK_KEY');
  if (!key) {
    key = makeKey_();
    props.setProperty('ASK_KEY', key);
  }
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
  var req;
  try {
    req = JSON.parse(p.request || '{}');
  } catch (err) {
    return reply_({ error: 'Bad request.' });
  }
  var lock = LockService.getScriptLock();
  if (!lock.tryLock(20000)) {
    return reply_({ error: 'The list is busy. Try again.' });
  }
  try {
    return reply_(handle_(req));
  } catch (err) {
    return reply_({ error: 'The list script hit an error: ' + String(err).slice(0, 200) });
  } finally {
    lock.releaseLock();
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

function sheet_() {
  var ss = SHEET_ID ? SpreadsheetApp.openById(SHEET_ID)
                    : SpreadsheetApp.getActiveSpreadsheet();
  if (!ss) {
    throw new Error('This script is not attached to the Sheet. Put the ' +
                    "Sheet's ID in SHEET_ID at the top of the script.");
  }
  var sh = ss.getSheetByName(SHEET_NAME);
  if (!sh) {
    sh = ss.insertSheet(SHEET_NAME, 0);
  }
  if (String(sh.getRange(1, 1).getValue()).trim() === '') {
    sh.getRange(1, 1, 1, 2).setValues([['Item', 'Got it']]).setFontWeight('bold');
    sh.setFrozenRows(1);
  }
  return sh;
}

function isDone_(v) {
  return v === true || /^(true|x|yes|y|done|got it|✓|✔)$/i.test(String(v).trim());
}

function readRows_(sh) {
  var last = sh.getLastRow();
  if (last < 2) return [];
  var values = sh.getRange(2, 1, last - 1, 2).getValues();
  var rows = [];
  for (var i = 0; i < values.length; i++) {
    var item = String(values[i][0]).trim();
    if (item) rows.push({ row: i + 2, item: item, done: isDone_(values[i][1]),
                          blank: values[i][1] === '' || values[i][1] == null });
  }
  return rows;
}

function cleanItems_(items) {
  if (!Array.isArray(items)) items = [items];
  var out = [];
  for (var i = 0; i < items.length && out.length < 50; i++) {
    var s = String(items[i] == null ? '' : items[i]).replace(/\s+/g, ' ').trim();
    // Keep it a plain list: no formulas or leading symbols that act as one.
    s = s.replace(/^[=+\-@]+/, '').trim().slice(0, MAX_ITEM_CHARS);
    if (s) out.push(s);
  }
  return out;
}

function norm_(s) {
  return String(s).toLowerCase().replace(/[^a-z0-9 ]/g, '').replace(/\s+/g, ' ').trim();
}

/** The word forms a name could stand for: eggs/egg, tomatoes/tomato,
 *  berries/berry, apples/apple. */
function forms_(s) {
  var out = [s];
  if (/ies$/.test(s)) out.push(s.replace(/ies$/, 'y'));
  if (/es$/.test(s)) out.push(s.replace(/es$/, ''));
  if (/s$/.test(s)) out.push(s.replace(/s$/, ''));
  return out;
}

function sameWord_(a, b) {
  var fa = forms_(a), fb = forms_(b);
  return fa.some(function (x) { return fb.indexOf(x) >= 0; });
}

/** Give every item a tick box, also ones typed in by hand or added by
 *  Claude on claude.ai (those arrive without one). */
function addMissingBoxes_(sh, rows) {
  rows.forEach(function (r) {
    if (r.blank) { sh.getRange(r.row, 2).insertCheckboxes(); r.blank = false; }
  });
}

/** Runs by itself when someone types in the Sheet: a new item in column A
 *  gets a tick box in column B. */
function onEdit(e) {
  try {
    var range = e && e.range;
    if (!range || range.getSheet().getName() !== SHEET_NAME) return;
    if (range.getColumn() !== 1 || range.getRow() < 2) return;
    var sh = range.getSheet();
    for (var i = 0; i < range.getNumRows(); i++) {
      var r = range.getRow() + i;
      if (String(sh.getRange(r, 1).getValue()).trim() !== '' &&
          sh.getRange(r, 2).getValue() === '') {
        sh.getRange(r, 2).insertCheckboxes();
      }
    }
  } catch (err) {
    // Never get in the way of typing.
  }
}

/** Find the one row a name means: exact, then singular/plural, then a
 *  unique partial match. Returns {row} or {candidates} or {}. */
function match_(rows, name) {
  var n = norm_(name);
  if (!n) return {};
  var hits = rows.filter(function (r) { return norm_(r.item) === n; });
  if (!hits.length) {
    hits = rows.filter(function (r) { return sameWord_(norm_(r.item), n); });
  }
  if (!hits.length) {
    hits = rows.filter(function (r) {
      var t = norm_(r.item);
      return t.indexOf(n) >= 0 || n.indexOf(t) >= 0;
    });
  }
  if (hits.length === 1) return { row: hits[0] };
  if (hits.length > 1) {
    // Several rows with the same words: act on the first one only if they
    // are all the same item, otherwise ask.
    var first = norm_(hits[0].item);
    if (hits.every(function (h) { return norm_(h.item) === first; })) return { row: hits[0] };
    return { candidates: hits.map(function (h) { return h.item; }) };
  }
  return {};
}

function listOut_(rows) {
  return rows.map(function (r) { return { item: r.item, got_it: r.done }; });
}

function handle_(req) {
  var action = String(req.action || 'list');
  var sh = sheet_();
  var rows = readRows_(sh);
  var changed = [], notFound = [], unsure = [];

  if (action === 'list') {
    return { items: listOut_(rows) };
  }

  if (action === 'add') {
    var add = cleanItems_(req.items);
    var newRows = [];
    add.forEach(function (name) {
      var same = rows.filter(function (r) { return norm_(r.item) === norm_(name); })[0];
      if (same) {
        if (same.done) {
          sh.getRange(same.row, 2).setValue(false);
          same.done = false;
          changed.push(same.item + ' (was ticked, now back on the list)');
        } else {
          changed.push(same.item + ' (already on the list)');
        }
        return;
      }
      if (rows.length + newRows.length >= MAX_ITEMS) {
        notFound.push(name + ' (list is full)');
        return;
      }
      newRows.push([name, false]);
      changed.push(name);
    });
    if (newRows.length) {
      // Just below the last item, so empty rows with tick boxes don't push
      // new items far down the sheet.
      var start = rows.reduce(function (m, r) { return Math.max(m, r.row); }, 1) + 1;
      sh.getRange(start, 1, newRows.length, 2).setValues(newRows);
      sh.getRange(start, 2, newRows.length, 1).insertCheckboxes();
    }
  } else if (action === 'check' || action === 'uncheck') {
    var value = action === 'check';
    cleanItems_(req.items).forEach(function (name) {
      var m = match_(rows, name);
      if (m.row) {
        sh.getRange(m.row.row, 2).setValue(value);
        m.row.done = value;
        changed.push(m.row.item);
      } else if (m.candidates) {
        unsure.push(name + ': ' + m.candidates.join(' / '));
      } else {
        notFound.push(name);
      }
    });
  } else if (action === 'remove') {
    var gone = [];
    if (req.ticked_only) {
      rows.forEach(function (r) { if (r.done) gone.push(r); });
    } else {
      cleanItems_(req.items).forEach(function (name) {
        var left = rows.filter(function (r) { return gone.indexOf(r) < 0; });
        var m = match_(left, name);
        if (m.row) gone.push(m.row);
        else if (m.candidates) unsure.push(name + ': ' + m.candidates.join(' / '));
        else notFound.push(name);
      });
    }
    gone.sort(function (a, b) { return b.row - a.row; });
    gone.forEach(function (r) { sh.deleteRow(r.row); changed.push(r.item); });
  } else {
    return { error: 'Unknown action.' };
  }
  rows = readRows_(sh);
  addMissingBoxes_(sh, rows);

  return {
    changed: changed,
    not_found: notFound,
    unsure: unsure,
    items: listOut_(rows)
  };
}

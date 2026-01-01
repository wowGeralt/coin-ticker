/*
 * options.js — export and import of Coin Ticker settings.
 *
 * A settings file is plain JSON:
 *   { "app": "coin-ticker", "version": "2.0.0", "exportedAt": "...", "settings": { ... } }
 * Import only accepts known setting names and passes them through withDefaults(),
 * which throws away anything invalid, so a broken or tampered file can't do harm.
 */
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var MAX_IMPORT_CHARS = 200000;

  function note(id, text, kind) {
    var p = $(id);
    p.textContent = text;
    p.className = 'note' + (kind ? ' ' + kind : '');
  }

  function loadSettings() {
    return api.storage.local.get('settings').then(function (got) { return withDefaults(got.settings); });
  }

  /* ---------- export ---------- */

  function exportText() {
    return loadSettings().then(function (s) {
      var out = {};
      Object.keys(DEFAULTS).forEach(function (k) { out[k] = s[k]; });
      if (!$('incSites').checked) SITE_KEYS.forEach(function (k) { delete out[k]; });
      if (!$('incAlerts').checked) delete out.alerts;
      return JSON.stringify({
        app: 'coin-ticker',
        version: api.runtime.getManifest().version,
        exportedAt: new Date().toISOString(),
        settings: out
      }, null, 2);
    });
  }

  $('download').addEventListener('click', function () {
    exportText().then(function (text) {
      var blob = new Blob([text + '\n'], { type: 'application/json' });
      var url = URL.createObjectURL(blob);
      var a = document.createElement('a');
      a.href = url;
      a.download = 'coin-ticker-settings-' + new Date().toISOString().slice(0, 10) + '.json';
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(function () { URL.revokeObjectURL(url); }, 10000);
      note('exportNote', 'Saved ' + a.download + ' to your downloads.', 'good');
    });
  });

  $('copy').addEventListener('click', function () {
    exportText().then(function (text) {
      var box = $('exportText');
      box.hidden = false;
      box.value = text;
      var done = function () { note('exportNote', 'Copied. Paste it into a message to a friend, or into Import on another browser.', 'good'); };
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(done, function () {
          box.select();
          note('exportNote', 'Press Ctrl+C (or long-press → Copy) to copy the selected text.');
        });
      } else {
        box.select();
        try { if (document.execCommand('copy')) { done(); return; } } catch (e) { /* fall through */ }
        note('exportNote', 'Press Ctrl+C (or long-press → Copy) to copy the selected text.');
      }
    });
  });

  /* ---------- import ---------- */

  $('file').addEventListener('change', function () {
    var f = $('file').files[0];
    if (!f) return;
    if (f.size > MAX_IMPORT_CHARS) { note('importNote', 'That file is too big to be a Coin Ticker settings file.', 'bad'); return; }
    var reader = new FileReader();
    reader.onload = function () {
      $('importText').value = String(reader.result || '');
      note('importNote', 'Loaded ' + f.name + '. Click “Import settings” to use it.');
    };
    reader.onerror = function () { note('importNote', 'Could not read that file.', 'bad'); };
    reader.readAsText(f);
    $('file').value = '';
  });

  function parseImport(text) {
    if (!text.trim()) throw new Error('Choose a file or paste settings first.');
    if (text.length > MAX_IMPORT_CHARS) throw new Error('That is too long to be Coin Ticker settings.');
    var data;
    try { data = JSON.parse(text); } catch (e) {
      throw new Error('That isn’t valid settings text. Make sure you copied all of it, from { to }.');
    }
    if (!data || data.app !== 'coin-ticker' || !data.settings || typeof data.settings !== 'object' || Array.isArray(data.settings)) {
      throw new Error('That isn’t a Coin Ticker settings file.');
    }
    return data;
  }

  $('import').addEventListener('click', function () {
    var data;
    try { data = parseImport($('importText').value); } catch (e) { note('importNote', e.message, 'bad'); return; }
    loadSettings().then(function (current) {
      var picked = {};
      /* Only names Coin Ticker knows; values are checked by withDefaults below. */
      Object.keys(DEFAULTS).forEach(function (k) {
        if (Object.prototype.hasOwnProperty.call(data.settings, k)) picked[k] = data.settings[k];
      });
      if ($('keepPosition').checked) { delete picked.pos; delete picked.sitePositions; }
      /*
       * A value withDefaults rejects comes back as the default. If the file didn't ask for the
       * default, the value was bad: keep the user's own setting instead of resetting it.
       */
      var same = function (a, b) { return JSON.stringify(a) === JSON.stringify(b); };
      var skipped = 0;
      Object.keys(picked).forEach(function (k) {
        var one = {}; one[k] = picked[k];
        if (same(withDefaults(one)[k], DEFAULTS[k]) && !same(picked[k], DEFAULTS[k])) {
          delete picked[k];
          skipped++;
        }
      });
      var count = Object.keys(picked).length;
      if (!count) throw new Error('No usable settings found in that file.');
      var merged = withDefaults(Object.assign({}, current, picked));
      return api.storage.local.set({ settings: merged }).then(function () { return [count, skipped]; });
    }).then(function (r) {
      note('importNote', 'Imported ' + r[0] + ' settings' +
        (r[1] ? ' (' + (r[1] === 1 ? '1 invalid one was' : r[1] + ' invalid ones were') + ' skipped)' : '') + '. Open tabs update straight away.', 'good');
      $('importText').value = '';
    }).catch(function (e) {
      note('importNote', e.message || 'Import failed.', 'bad');
    });
  });
})();

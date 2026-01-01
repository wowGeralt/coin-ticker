/*
 * popup.js — the settings panel that opens from the toolbar icon.
 * Every change is saved straight to extension storage; open tabs update instantly.
 */
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var settings = withDefaults(null);
  var record = null;
  var currentHost = null;
  var styleScope = 'all'; /* which style the appearance controls edit: 'all' sites or this 'site' */
  var tabBlocked = false; /* true when the browser doesn't let the box run on the current tab */

  function fill(select, entries) {
    select.innerHTML = '';
    entries.forEach(function (e) {
      var o = document.createElement('option');
      o.value = e[0];
      o.textContent = e[1];
      select.appendChild(o);
    });
  }

  function intervalLabel(s) {
    return s < 60 ? s + ' seconds' : (s / 60) + (s === 60 ? ' minute' : ' minutes');
  }

  fill($('coin'), Object.keys(COINS).map(function (k) { return [k, COINS[k].label + ' (' + COINS[k].symbol + ')']; }));
  fill($('currency'), Object.keys(CURRENCIES).map(function (k) { return [k, CURRENCIES[k].code + ' — ' + CURRENCIES[k].label]; }));
  fill($('source'), Object.keys(SOURCES).map(function (k) { return [k, SOURCES[k].label]; }));
  fill($('interval'), INTERVALS.map(function (s) { return [String(s), intervalLabel(s)]; }));
  fill($('fontFamily'), Object.keys(FONTS).map(function (k) { return [k, FONTS[k].label]; }));

  /* Firefox for Android has no toolbar badge, and shows this panel as a full page. */
  var isAndroid = /Android/i.test(navigator.userAgent);
  if (isAndroid) document.body.classList.add('fullpage');
  if (!api.action || !api.action.setBadgeText || isAndroid) {
    $('badgeRow').style.display = 'none';
  }

  function save(patch) {
    settings = withDefaults(Object.assign({}, settings, patch));
    return api.storage.local.set({ settings: settings });
  }

  function showForm() {
    $('enabled').checked = settings.enabled;
    $('badge').checked = settings.badge;
    $('coin').value = settings.coin;
    $('currency').value = settings.currency;
    $('interval').value = String(settings.interval);
    $('source').value = settings.source;
    showSourceNote();
    showStyle();
    $('showSymbol').checked = settings.showSymbol;
    $('showChange').checked = settings.showChange;
    $('compact').checked = settings.compact;
    $('scrollWithPage').checked = settings.scrollWithPage;
    $('showBoth').checked = settings.showBoth;
    showSites();
    showAlerts();
  }

  /* ---------- price alerts ---------- */

  /* "60,000", "$60000", "59 500.50", "0.5" -> number; anything else -> NaN. Commas are thousands. */
  function parsePrice(text) {
    var t = String(text || '').replace(/[\s,$€£]/g, '');
    return /^\d+(\.\d+)?$/.test(t) ? Number(t) : NaN;
  }

  function showAlerts() {
    var sym = COINS[settings.coin].symbol;
    $('alertPrefix').textContent = 'Tell me when ' + sym + ' reaches';
    $('alertPrice').placeholder = settings.coin === 'bitcoin' ? '60,000' : '400';
    var list = $('alertList');
    list.innerHTML = '';
    settings.alerts.forEach(function (a) {
      var li = document.createElement('li');
      var text = document.createElement('span');
      if (a.active) {
        text.textContent = formatAlert(a) + ' · waiting';
      } else if (a.triggeredAt) {
        text.textContent = (a.seen ? '' : '🔔 ') + formatAlert(a) + ' · reached ' +
          formatPrice(a.triggeredPrice, a.currency, false) + ' ' + timeAgo(a.triggeredAt);
        li.className = a.seen ? 'done' : 'fired';
      } else {
        text.textContent = formatAlert(a) + ' · off';
        li.className = 'done';
      }
      text.title = text.textContent;
      var btns = document.createElement('span');
      btns.className = 'btns';
      if (!a.active) btns.appendChild(linkButton('Re-arm', function () { rearmAlert(a.id); }));
      btns.appendChild(linkButton('Remove', function () { removeAlert(a.id); }));
      li.appendChild(text);
      li.appendChild(btns);
      list.appendChild(li);
    });
  }

  function linkButton(label, onClick) {
    var b = document.createElement('button');
    b.type = 'button';
    b.className = 'link';
    b.textContent = label;
    b.addEventListener('click', onClick);
    return b;
  }

  function currentPrice(coin, currency) {
    var q = pickQuote(record, settings, coin, currency);
    return q && typeof q.price === 'number' ? q.price : null;
  }

  function newAlert(coin, currency, target) {
    var now = currentPrice(coin, currency);
    if (now === null) return null;
    return {
      id: 'a' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
      coin: coin, currency: currency, price: target,
      /* Above the current price: wait for it to rise. Below: wait for it to fall. */
      direction: target >= now ? 'above' : 'below',
      active: true, triggeredAt: 0, triggeredPrice: 0, seen: true
    };
  }

  function rearmAlert(id) {
    var alerts = settings.alerts.map(function (a) {
      if (a.id !== id) return a;
      var fresh = newAlert(a.coin, a.currency, a.price);
      return fresh ? Object.assign(fresh, { id: a.id }) : a;
    });
    save({ alerts: alerts }).then(showAlerts);
  }

  function removeAlert(id) {
    save({ alerts: settings.alerts.filter(function (a) { return a.id !== id; }) }).then(showAlerts);
  }

  /*
   * Notifications are an optional permission, asked for the first time an alert is added.
   * The browser only allows asking straight from a click, so this runs before anything async.
   */
  var canNotify = false;
  if (api.permissions && api.permissions.contains) {
    api.permissions.contains({ permissions: ['notifications'] })
      .then(function (yes) { canNotify = !!yes; }).catch(function () {});
  }
  function askForNotifications() {
    if (canNotify || !api.permissions || !api.permissions.request) return;
    try {
      var p = api.permissions.request({ permissions: ['notifications'] });
      if (p && p.then) p.then(function (yes) {
        canNotify = !!yes;
        if (!yes) $('alertNote').textContent = 'Notifications are off, so alerts only show as a 🔔 on the price box.';
      }).catch(function () {});
    } catch (e) { /* browser without notifications (some mobile browsers) */ }
  }

  $('alertForm').addEventListener('submit', function (e) {
    e.preventDefault();
    var input = $('alertPrice');
    var target = parsePrice(input.value);
    if (!(target > 0)) {
      input.classList.add('bad');
      $('alertNote').textContent = 'Type a price, like 60000 or 60,000.';
      return;
    }
    var a = newAlert(settings.coin, settings.currency, target);
    if (!a) {
      $('alertNote').textContent = 'Wait for the current price to load, then try again.';
      return;
    }
    if (settings.alerts.length >= 50) {
      $('alertNote').textContent = 'You have 50 alerts. Remove some first.';
      return;
    }
    input.classList.remove('bad');
    input.value = '';
    $('alertNote').textContent = 'You’ll be told once when ' + formatAlert(a).replace(/ (above|below) /, ' goes $1 ') +
      '. The alert works even when the box is hidden.';
    save({ alerts: settings.alerts.concat([a]) }).then(showAlerts);
    askForNotifications();
  });
  $('alertPrice').addEventListener('input', function () { $('alertPrice').classList.remove('bad'); });

  /* Opening the panel counts as having seen alerts that went off (the bell on the box goes away). */
  function markAlertsSeen() {
    if (!settings.alerts.some(function (a) { return !a.seen; })) return;
    save({ alerts: settings.alerts.map(function (a) { return Object.assign({}, a, { seen: true }); }) });
  }

  /* ---------- keyboard shortcut and backup ---------- */

  var isFirefox = location.protocol === 'moz-extension:';
  function showShortcut() {
    if (!api.commands || !api.commands.getAll || isAndroid) {
      $('shortcutRow').style.display = 'none';
      return;
    }
    api.commands.getAll().then(function (cmds) {
      var c = cmds.filter(function (x) { return x.name === 'toggle-box'; })[0];
      var keys = c && c.shortcut;
      var t = $('shortcutText');
      t.textContent = '';
      if (keys) {
        var k = document.createElement('kbd');
        k.textContent = keys;
        t.appendChild(k);
        t.appendChild(document.createTextNode(' shows or hides the box'));
      } else {
        t.textContent = 'No keyboard shortcut set for show/hide';
      }
      $('changeShortcut').style.display = isFirefox ? 'none' : '';
      $('shortcutHelp').textContent = isFirefox
        ? 'To change it: open about:addons, click the ⚙ gear, then “Manage Extension Shortcuts”.'
        : (keys ? '' : 'Another extension may already use Alt+Shift+K. Click Change to pick keys.');
    }).catch(function () { $('shortcutRow').style.display = 'none'; });
  }
  $('changeShortcut').addEventListener('click', function () {
    api.tabs.create({ url: 'chrome://extensions/shortcuts' }).catch(function () {});
  });
  $('openBackup').addEventListener('click', function () {
    var p = api.runtime.openOptionsPage();
    if (p && p.then) p.then(function () { window.close(); }).catch(function () {});
  });

  /* ---------- style: all sites / per coin / this site ---------- */

  function editingHost() {
    return styleScope === 'site' && currentHost ? currentHost : null;
  }

  /* Show the values of the style being edited, and explain what a change will affect. */
  function showStyle() {
    var host = editingHost();
    var look = effectiveStyle(settings, settings.coin, host);
    $('fontSize').value = look.fontSize;
    $('fontSizeOut').textContent = look.fontSize + 'px';
    $('fontFamily').value = look.fontFamily;
    $('fontWeight').value = String(look.fontWeight);
    showColor('textColor', look.textColor);
    showColor('bgColor', look.bgColor);
    $('opacity').value = look.opacity;
    $('opacityOut').textContent = Math.round(look.opacity * 100) + '%';

    $('styleByCoin').checked = settings.styleByCoin;
    var siteOpt = $('styleScope').options[1];
    siteOpt.disabled = !currentHost;
    siteOpt.textContent = currentHost ? 'Only ' + currentHost : 'Only this site (not available here)';
    $('styleScope').value = host ? 'site' : 'all';

    var coinName = COINS[settings.coin].label;
    var note;
    if (host) {
      note = 'Changes apply on ' + host + ' only' +
        (settings.styleByCoin ? ', for both coins.' : '.');
    } else if (settings.styleByCoin) {
      note = 'Editing ' + coinName + '’s style. Pick the other coin above to edit its style.';
    } else {
      note = 'Changes apply on every site and to both coins.';
    }
    if (!host && currentHost && settings.siteStyles[currentHost]) {
      note += ' ' + currentHost + ' has its own style, so changes won’t show there.';
    }
    $('styleNote').textContent = note;
    $('resetSiteStyle').style.display = host && settings.siteStyles[host] ? '' : 'none';
  }

  /* ---------- colours: picker, code box and swatches ---------- */

  var SWATCHES = [
    ['#ffffff', 'White'], ['#000000', 'Black'], ['#f7931a', 'Bitcoin orange'], ['#ff6600', 'Monero orange'],
    ['#9ca3af', 'Grey'], ['#16181d', 'Dark'], ['#22c55e', 'Green'], ['#3b82f6', 'Blue']
  ];

  /* "#f93", "F7931A" or "#f7931a" -> "#f7931a"; anything else -> null. */
  function normalizeHex(v) {
    var m = /^#?([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(String(v || '').trim());
    if (!m) return null;
    var h = m[1].toLowerCase();
    if (h.length === 3) h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2];
    return '#' + h;
  }

  function showColor(id, value) {
    $(id).value = value;
    var box = $(id + 'Hex');
    if (document.activeElement !== box) {
      box.value = value.toUpperCase();
      box.classList.remove('bad');
    }
    document.querySelectorAll('.swatches[data-for="' + id + '"] .swatch').forEach(function (s) {
      s.classList.toggle('on', s.dataset.color === value.toLowerCase());
    });
  }

  ['textColor', 'bgColor'].forEach(function (id) {
    var holder = document.querySelector('.swatches[data-for="' + id + '"]');
    SWATCHES.forEach(function (sw) {
      var b = document.createElement('button');
      b.type = 'button';
      b.className = 'swatch';
      b.style.background = sw[0];
      b.dataset.color = sw[0];
      b.title = sw[1] + ' ' + sw[0].toUpperCase();
      b.setAttribute('aria-label', sw[1]);
      b.addEventListener('click', function () { saveStyle(id, sw[0]); });
      holder.appendChild(b);
    });

    /* Native picker: works in Chrome. "change" too, since some browsers only send that one. */
    ['input', 'change'].forEach(function (ev) {
      $(id).addEventListener(ev, function () { saveStyle(id, $(id).value.toLowerCase()); });
    });

    /* Code box: saves as soon as a full valid code is typed. */
    var box = $(id + 'Hex');
    box.addEventListener('input', function () {
      var hex = normalizeHex(box.value);
      box.classList.toggle('bad', !hex && box.value.trim().length >= 4);
      if (hex && box.value.replace('#', '').length === 6) saveStyle(id, hex);
    });
    box.addEventListener('change', function () {
      var hex = normalizeHex(box.value);
      if (hex) { saveStyle(id, hex); box.value = hex.toUpperCase(); box.classList.remove('bad'); }
      else { box.classList.add('bad'); }
    });
    box.addEventListener('keydown', function (e) { if (e.key === 'Enter') box.blur(); });
  });

  /* Save one appearance value into the right layer. */
  function saveStyle(key, value) {
    var host = editingHost();
    var patch = {};
    if (host) {
      var ss = Object.assign({}, settings.siteStyles);
      ss[host] = Object.assign({}, ss[host]);
      ss[host][key] = value;
      patch.siteStyles = ss;
    } else if (settings.styleByCoin) {
      var cs = Object.assign({}, settings.coinStyles);
      cs[settings.coin] = Object.assign({}, cs[settings.coin]);
      cs[settings.coin][key] = value;
      patch.coinStyles = cs;
    } else {
      patch[key] = value;
    }
    return save(patch).then(function () { showStyle(); showSites(); });
  }

  function showSourceNote() {
    var note = SOURCES[settings.source].note;
    if (settings.source === 'blockchair' && settings.interval < 60) note += ' Your 30-second setting acts as 1 minute.';
    $('sourceNote').textContent = note;
  }

  function showNow() {
    var q = pickQuote(record, settings);
    $('nowSymbol').textContent = COINS[settings.coin].symbol;
    $('nowPrice').textContent = q ? formatPrice(q.price, settings.currency, false) : '…';
    var chg = $('nowChange');
    if (q && typeof q.change === 'number') {
      chg.textContent = formatChange(q.change);
      chg.className = 'now-chg ' + (q.change >= 0 ? 'up' : 'down');
    } else {
      chg.textContent = '';
    }
    var meta;
    if (q) meta = q.source + ' · ' + timeAgo(q.updated) + (isStale(q, settings) ? ' · out of date' : '');
    else meta = record && record.error ? 'Could not load price' : 'Loading…';
    if (record && record.error && q) meta += ' · last try failed';
    $('nowMeta').textContent = meta;
    $('nowMeta').title = (record && record.error) || '';
  }

  function listItem(text, buttonLabel, onClick) {
    var li = document.createElement('li');
    var name = document.createElement('span');
    name.textContent = text;
    var btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'link';
    btn.textContent = buttonLabel;
    btn.addEventListener('click', onClick);
    li.appendChild(name);
    li.appendChild(btn);
    return li;
  }

  function withoutSitePosition(h) {
    var sp = Object.assign({}, settings.sitePositions);
    delete sp[h];
    return sp;
  }

  /*
   * The site list can get long, so only SITE_LIST_LIMIT lines show until "Show N more" is clicked.
   * Lines for the current site always come first, so they're never folded away.
   */
  var SITE_LIST_LIMIT = 10;
  var showAllSites = false;

  function showSites() {
    var items = [];   /* list lines, in the usual order */
    settings.hiddenSites.forEach(function (h) {
      items.push([h, listItem('Hidden on ' + h, 'Show', function () {
        save({ hiddenSites: settings.hiddenSites.filter(function (x) { return x !== h; }) }).then(showSites);
      })]);
    });
    Object.keys(settings.sitePositions).sort().forEach(function (h) {
      items.push([h, listItem('Own position on ' + h, 'Use shared', function () {
        save({ sitePositions: withoutSitePosition(h) }).then(showSites);
      })]);
    });
    Object.keys(settings.siteStyles).sort().forEach(function (h) {
      items.push([h, listItem('Own style on ' + h, 'Use shared', function () {
        var ss = Object.assign({}, settings.siteStyles);
        delete ss[h];
        save({ siteStyles: ss }).then(function () { showStyle(); showSites(); });
      })]);
    });
    Object.keys(settings.siteScroll).sort().forEach(function (h) {
      var text = (settings.siteScroll[h] ? 'Scrolls with the page on ' : 'Stays on screen on ') + h;
      items.push([h, listItem(text, 'Use default', function () {
        var ss = Object.assign({}, settings.siteScroll);
        delete ss[h];
        save({ siteScroll: ss }).then(showSites);
      })]);
    });

    /* This site's lines first (keeping the order otherwise), then fold everything past the limit. */
    var here = items.filter(function (it) { return it[0] === currentHost; });
    var others = items.filter(function (it) { return it[0] !== currentHost; });
    var list = $('hiddenList');
    list.innerHTML = '';
    here.concat(others).forEach(function (it, i) {
      it[1].hidden = !showAllSites && i >= SITE_LIST_LIMIT;
      list.appendChild(it[1]);
    });
    var extra = items.length - SITE_LIST_LIMIT;
    var more = $('moreSites');
    more.hidden = extra <= 0;
    more.textContent = showAllSites ? 'Show fewer' : 'Show ' + extra + ' more';

    var toggle = $('toggleSite');
    if (!currentHost) {
      $('siteName').textContent = 'Not available on browser pages';
      toggle.style.display = 'none';
      $('ownPosRow').style.display = 'none';
      $('siteScrollRow').style.display = 'none';
    } else {
      $('siteScrollRow').style.display = '';
      var ss = settings.siteScroll[currentHost];
      $('siteScroll').value = typeof ss === 'boolean' ? (ss ? 'page' : 'screen') : 'default';
      $('siteScroll').options[0].textContent = 'Use default (' + (settings.scrollWithPage ? 'scroll with page' : 'stay on screen') + ')';
      var hidden = settings.hiddenSites.indexOf(currentHost) !== -1;
      $('siteName').textContent = currentHost;
      toggle.style.display = '';
      toggle.textContent = hidden ? 'Show here' : 'Hide here';
      $('ownPosRow').style.display = '';
      $('ownPos').checked = !!settings.sitePositions[currentHost];
    }
    /* Site options do nothing where the box can't run, so hide them there. */
    if (tabBlocked) {
      toggle.style.display = 'none';
      $('ownPosRow').style.display = 'none';
      $('siteScrollRow').style.display = 'none';
    }
  }

  /* Wire up inputs. "input" gives live updates while dragging sliders. */
  function bindCheck(id) {
    $(id).addEventListener('change', function () { var p = {}; p[id] = $(id).checked; save(p); });
  }
  ['enabled', 'badge', 'showSymbol', 'showChange', 'compact', 'scrollWithPage'].forEach(bindCheck);
  $('scrollWithPage').addEventListener('change', function () { setTimeout(showSites, 0); });
  $('moreSites').addEventListener('click', function () {
    showAllSites = !showAllSites;
    showSites();
  });

  $('siteScroll').addEventListener('change', function () {
    if (!currentHost) return;
    var ss = Object.assign({}, settings.siteScroll);
    var v = $('siteScroll').value;
    if (v === 'default') delete ss[currentHost]; else ss[currentHost] = (v === 'page');
    save({ siteScroll: ss }).then(showSites);
  });

  $('showBoth').addEventListener('change', function () { save({ showBoth: $('showBoth').checked }); });

  ['coin', 'currency'].forEach(function (id) {
    $(id).addEventListener('input', function () {
      var p = {}; p[id] = $(id).value;
      save(p).then(function () { showNow(); showStyle(); showAlerts(); });
    });
  });
  $('fontFamily').addEventListener('input', function () { saveStyle('fontFamily', $('fontFamily').value); });

  $('styleScope').addEventListener('change', function () {
    styleScope = $('styleScope').value;
    showStyle();
  });
  $('styleByCoin').addEventListener('change', function () {
    save({ styleByCoin: $('styleByCoin').checked }).then(showStyle);
  });
  $('resetSiteStyle').addEventListener('click', function () {
    if (!currentHost) return;
    var ss = Object.assign({}, settings.siteStyles);
    delete ss[currentHost];
    styleScope = 'all';
    save({ siteStyles: ss }).then(function () { showStyle(); showSites(); });
  });
  $('interval').addEventListener('change', function () {
    save({ interval: Number($('interval').value) }).then(showSourceNote);
  });
  $('source').addEventListener('change', function () {
    $('nowMeta').textContent = 'Switching source…';
    save({ source: $('source').value }).then(showSourceNote);
    setTimeout(showNow, 15000); /* never leave "Switching source…" up if no new price arrives */
  });
  $('fontWeight').addEventListener('change', function () { saveStyle('fontWeight', Number($('fontWeight').value)); });
  $('fontSize').addEventListener('input', function () {
    $('fontSizeOut').textContent = $('fontSize').value + 'px';
    saveStyle('fontSize', Number($('fontSize').value));
  });
  $('opacity').addEventListener('input', function () {
    $('opacityOut').textContent = Math.round($('opacity').value * 100) + '%';
    saveStyle('opacity', Number($('opacity').value));
  });

  $('toggleSite').addEventListener('click', function () {
    if (!currentHost) return;
    var list = settings.hiddenSites.slice();
    var i = list.indexOf(currentHost);
    if (i === -1) list.push(currentHost); else list.splice(i, 1);
    save({ hiddenSites: list }).then(showSites);
  });

  /* Turning it on starts this site at the shared position; after that, dragging here only moves it here. */
  $('ownPos').addEventListener('change', function () {
    if (!currentHost) return;
    var sp;
    if ($('ownPos').checked) {
      sp = Object.assign({}, settings.sitePositions);
      sp[currentHost] = Object.assign({}, settings.pos);
    } else {
      sp = withoutSitePosition(currentHost);
    }
    save({ sitePositions: sp }).then(showSites);
  });

  /* Resets this site's own position if it has one, otherwise the shared position. */
  $('resetPos').addEventListener('click', function () {
    if (currentHost && settings.sitePositions[currentHost]) {
      var sp = Object.assign({}, settings.sitePositions);
      sp[currentHost] = Object.assign({}, DEFAULTS.pos);
      save({ sitePositions: sp });
    } else {
      save({ pos: DEFAULTS.pos });
    }
  });
  $('resetAll').addEventListener('click', function () {
    settings = withDefaults(null);
    api.storage.local.set({ settings: settings }).then(function () { showForm(); showNow(); });
  });

  $('refreshNow').addEventListener('click', function () {
    $('nowMeta').textContent = 'Refreshing…';
    api.runtime.sendMessage({ type: 'refresh', force: true }).catch(function () {}).then(showNow);
  });

  api.storage.onChanged.addListener(function (changes, area) {
    if (area !== 'local') return;
    if (changes.price) { record = changes.price.newValue; showNow(); }
    /* An alert can go off while the panel is open. */
    if (changes.settings) {
      var fresh = withDefaults(changes.settings.newValue);
      if (JSON.stringify(fresh.alerts) !== JSON.stringify(settings.alerts)) {
        settings.alerts = fresh.alerts;
        showAlerts();
        setTimeout(markAlertsSeen, 3000);
      }
    }
  });

  /*
   * Browsers never let extensions run on some sites, to protect the user. Firefox blocks these
   * Mozilla domains (list from MDN "Content scripts > Restricted domains"); Chrome blocks its Web Store.
   */
  var PROTECTED_HOSTS = {
    'accounts-static.cdn.mozilla.net': 'Firefox', 'accounts.firefox.com': 'Firefox',
    'addons.cdn.mozilla.net': 'Firefox', 'addons.mozilla.org': 'Firefox',
    'api.accounts.firefox.com': 'Firefox', 'content.cdn.mozilla.net': 'Firefox',
    'discovery.addons.mozilla.org': 'Firefox', 'install.mozilla.org': 'Firefox',
    'oauth.accounts.firefox.com': 'Firefox', 'profile.accounts.firefox.com': 'Firefox',
    'support.mozilla.org': 'Firefox', 'sync.services.mozilla.com': 'Firefox',
    'chromewebstore.google.com': 'Chrome', 'chrome.google.com': 'Chrome',
    'microsoftedge.microsoft.com': 'Edge'
  };

  function showBlocked(text) {
    tabBlocked = !!text;
    var p = $('siteBlocked');
    p.textContent = text;
    p.hidden = !text;
    showSites();
  }

  /* Ask this tab's copy of content.js to answer. No answer = the browser didn't let it run. */
  function checkTabCanShowBox(tabId, attempt) {
    if (!api.tabs.sendMessage || tabId === undefined) return;
    api.tabs.sendMessage(tabId, { type: 'coin-ticker-ping' }).then(function (r) {
      if (!r || !r.here) throw new Error('no answer');
      showBlocked('');
    }).catch(function () {
      if (attempt < 2) { setTimeout(function () { checkTabCanShowBox(tabId, attempt + 1); }, 700); return; }
      var browserName = PROTECTED_HOSTS[currentHost];
      showBlocked(browserName
        ? browserName + ' doesn’t let any extension run on ' + currentHost + ', to protect your account and add-ons. The box can’t appear here.'
        : 'The box isn’t running on this page. If it’s a normal website, reload the page. Browsers also block extensions on some protected pages, and then the box can’t appear there.');
    });
  }

  /* The "activeTab" permission lets us see the current tab's address only while this popup is open. */
  api.tabs.query({ active: true, currentWindow: true }).then(function (tabs) {
    try {
      var u = new URL(tabs[0].url);
      currentHost = /^https?:$/.test(u.protocol) ? u.hostname : null;
    } catch (e) { currentHost = null; }
    if (currentHost) checkTabCanShowBox(tabs[0].id, 0);
    /* If this site already has its own style, open the panel ready to edit it. */
    if (currentHost && settings.siteStyles[currentHost]) styleScope = 'site';
    showSites();
    showStyle();
  }).catch(function () { showSites(); showStyle(); });

  api.storage.local.get(['settings', 'price']).then(function (got) {
    settings = withDefaults(got.settings);
    record = got.price || null;
    if (currentHost && settings.siteStyles[currentHost]) styleScope = 'site';
    showForm();
    showNow();
    showShortcut();
    /* Show which alerts went off with a 🔔 first, then mark them seen. */
    setTimeout(markAlertsSeen, 3000);
    api.runtime.sendMessage({ type: 'refresh' }).catch(function () {});
  });

  setInterval(showNow, 15000);
})();

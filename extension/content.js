/*
 * content.js — draws the floating price box on web pages.
 *
 * It does not read or change anything on the page. It only adds one box,
 * kept inside a closed Shadow DOM so the page's styles can't affect it
 * (and it can't affect the page). It never makes network requests itself;
 * it reads prices that background.js saved in extension storage.
 */
(function () {
  if (window.top !== window) return;            /* only the main page, not iframes */
  if (window.__coinTickerLoaded) return;
  window.__coinTickerLoaded = true;

  /* After an extension update the old copy's box is orphaned; remove it so there's only one. */
  document.querySelectorAll('[data-coin-ticker]').forEach(function (n) { n.remove(); });

  var HOST_NAME = location.hostname;
  var settings = withDefaults(null);
  var record = null;
  var host = null, box = null, rowsEl = null, detailEl = null, bellEl = null;
  var rowEls = [];   /* one {row, sym, price, chg} per coin shown */
  var detailTimer = null;
  var reattachCount = 0, reattachWindowStart = 0;

  /*
   * !important rules on :host win over everything the page sets, even the page's own !important rules,
   * so these keep the box floating and visible. Position comes in through two CSS variables.
   */
  /* --ct-position is "fixed" (stays on screen) or "absolute" (scrolls with the page). */
  var CSS =
    ':host{all:initial!important;display:block!important;position:var(--ct-position,fixed)!important;' +
    'z-index:2147483647!important;left:var(--ct-left,0px)!important;top:var(--ct-top,0px)!important;' +
    'right:auto!important;bottom:auto!important;width:auto!important;height:auto!important;' +
    'margin:0!important;padding:0!important;visibility:visible!important;opacity:1!important;' +
    'transform:none!important;filter:none!important;clip-path:none!important;pointer-events:auto!important}' +
    '@media print{:host{display:none!important}}' +
    '.box{box-sizing:border-box;display:inline-flex;flex-direction:column;align-items:flex-start;' +
    'padding:.3em .6em;border-radius:.55em;line-height:1.2;white-space:nowrap;' +
    'cursor:grab;user-select:none;-webkit-user-select:none;touch-action:none;' +
    'box-shadow:0 2px 10px rgba(0,0,0,.25);transition:opacity .2s}' +
    '.box.dragging{cursor:grabbing}' +
    '.row{display:flex;align-items:baseline;gap:.4em}' +
    '.sym{font-size:.62em;opacity:.7;letter-spacing:.04em}' +
    '.chg{font-size:.7em;font-weight:600}' +
    '.up{color:#22c55e}.down{color:#ef4444}' +
    '.bell{font-size:.7em;margin-left:.1em}' +
    '.detail{font-size:.6em;opacity:.75;margin-top:.15em;display:none;white-space:pre}' +
    '.detail.on{display:block}' +
    '.row.stale .price{opacity:.5}';

  function contextAlive() {
    try { return !!(api && api.runtime && api.runtime.id); } catch (e) { return false; }
  }

  function requestRefresh() {
    if (!contextAlive()) return;
    try {
      var p = api.runtime.sendMessage({ type: 'refresh' });
      if (p && p.catch) p.catch(function () {});
    } catch (e) { /* extension was reloaded or removed */ }
  }

  function shouldShow() {
    return settings.enabled && settings.hiddenSites.indexOf(HOST_NAME) === -1;
  }

  /* Position for this site: its own if the user chose that, otherwise the shared one. */
  function currentPos() {
    return settings.sitePositions[HOST_NAME] || settings.pos;
  }

  /* Inline !important styles: a backup in case the stylesheet below can't load. */
  function setHostStyle(prop, value) {
    host.style.setProperty(prop, value, 'important');
  }

  /*
   * "fixed": stays at the same spot on screen while you scroll.
   * "absolute" (on <html>): sits at a spot on the page and scrolls away with it.
   */
  var pageMode = false;
  var curLeft = 0, curTop = 0;

  function setMode(scrolls) {
    pageMode = scrolls;
    var p = scrolls ? 'absolute' : 'fixed';
    setHostStyle('position', p);
    setHostStyle('--ct-position', p);
  }

  function moveHost(left, top) {
    curLeft = left;
    curTop = top;
    setHostStyle('left', left + 'px');
    setHostStyle('top', top + 'px');
    setHostStyle('--ct-left', left + 'px');
    setHostStyle('--ct-top', top + 'px');
  }

  function build() {
    host = document.createElement('div');
    host.setAttribute('data-coin-ticker', '');
    host.style.cssText = 'all:initial';
    [['display', 'block'], ['position', 'fixed'], ['z-index', '2147483647'], ['left', '0px'], ['top', '0px'],
     ['right', 'auto'], ['bottom', 'auto'], ['width', 'auto'], ['height', 'auto'], ['margin', '0'],
     ['visibility', 'visible'], ['opacity', '1'], ['transform', 'none'], ['pointer-events', 'auto']]
      .forEach(function (p) { setHostStyle(p[0], p[1]); });

    var root = host.attachShadow({ mode: 'closed' });
    /* Constructed stylesheets aren't blocked by strict site security policies; fall back to <style>. */
    var styled = false;
    try {
      var sheet = new CSSStyleSheet();
      sheet.replaceSync(CSS);
      root.adoptedStyleSheets = [sheet];
      styled = true;
    } catch (e) { /* older browsers, or Firefox content-script limits */ }
    if (!styled) {
      var st = document.createElement('style');
      st.textContent = CSS;
      root.appendChild(st);
    }

    box = document.createElement('div');
    box.className = 'box';
    rowsEl = document.createElement('div');
    detailEl = document.createElement('div'); detailEl.className = 'detail';
    bellEl = document.createElement('span'); bellEl.className = 'bell'; bellEl.textContent = '🔔';
    box.appendChild(rowsEl); box.appendChild(detailEl);
    root.appendChild(box);
    enableDrag();
  }

  /* Makes sure there is one line per coin shown (one normally, two with "show both"). */
  function ensureRows(n) {
    while (rowEls.length < n) {
      var r = { row: document.createElement('div') };
      r.row.className = 'row';
      r.sym = document.createElement('span'); r.sym.className = 'sym';
      r.price = document.createElement('span'); r.price.className = 'price'; r.price.textContent = '…';
      r.chg = document.createElement('span'); r.chg.className = 'chg';
      r.row.appendChild(r.sym); r.row.appendChild(r.price); r.row.appendChild(r.chg);
      rowsEl.appendChild(r.row);
      rowEls.push(r);
    }
    while (rowEls.length > n) rowsEl.removeChild(rowEls.pop().row);
  }

  /* Alerts that went off and haven't been looked at in the settings panel yet. */
  function unseenAlerts() {
    return settings.alerts.filter(function (a) { return !a.active && a.triggeredAt && !a.seen; });
  }

  /* Attach to <html> rather than <body>: single-page apps often re-render <body> and drop foreign nodes. */
  function attach() {
    if (host && !host.isConnected) document.documentElement.appendChild(host);
  }

  /* If the page removes the box, put it back — but give up if the page keeps fighting it. */
  var observer = new MutationObserver(function () {
    if (!host || host.isConnected || !shouldShow() || !contextAlive()) return;
    var now = Date.now();
    if (now - reattachWindowStart > 10000) { reattachWindowStart = now; reattachCount = 0; }
    if (++reattachCount > 5) return;
    attach();
    place();
  });

  function hexToRgba(hex, alpha) {
    var m = /^#?([0-9a-f]{6})$/i.exec(hex || '');
    var n = m ? parseInt(m[1], 16) : 0x16181d;
    return 'rgba(' + (n >> 16 & 255) + ',' + (n >> 8 & 255) + ',' + (n & 255) + ',' + alpha + ')';
  }

  function render() {
    if (!shouldShow()) {
      observer.disconnect();
      if (host && host.isConnected) host.remove();
      return;
    }
    if (!host) build();
    attach();
    observer.observe(document.documentElement, { childList: true });
    if (document.body) observer.observe(document.body, { childList: true });

    /* Main style, then this coin's style, then this site's style (see effectiveStyle in shared.js). */
    var look = effectiveStyle(settings, settings.coin, HOST_NAME);
    box.style.fontFamily = (FONTS[look.fontFamily] || FONTS.system).stack;
    box.style.fontSize = look.fontSize + 'px';
    box.style.fontWeight = look.fontWeight;
    box.style.color = look.textColor;
    box.style.background = hexToRgba(look.bgColor, look.opacity);

    var coins = shownCoins(settings);
    var both = coins.length > 1;
    ensureRows(coins.length);
    var lines = [];
    coins.forEach(function (coin, i) {
      var r = rowEls[i];
      var q = pickQuote(record, settings, coin);
      var stale = isStale(q, settings);
      /* With two coins each line takes its own coin's text colour and font. */
      if (both) {
        var own = effectiveStyle(settings, coin, HOST_NAME);
        r.row.style.color = own.textColor;
        r.row.style.fontFamily = (FONTS[own.fontFamily] || FONTS.system).stack;
        r.row.style.fontWeight = own.fontWeight;
      } else {
        r.row.style.color = r.row.style.fontFamily = r.row.style.fontWeight = '';
      }
      /* The coin label is always shown with two coins, otherwise you couldn't tell them apart. */
      var sym = settings.showSymbol || both;
      r.sym.textContent = sym ? COINS[coin].symbol : '';
      r.sym.style.display = sym ? '' : 'none';
      r.price.textContent = q && typeof q.price === 'number'
        ? formatPrice(q.price, settings.currency, settings.compact) : '…';

      var hasChange = settings.showChange && q && typeof q.change === 'number';
      r.chg.textContent = hasChange ? formatChange(q.change) : '';
      r.chg.className = 'chg ' + (hasChange ? (q.change >= 0 ? 'up' : 'down') : '');
      r.chg.style.display = hasChange ? '' : 'none';
      r.row.classList.toggle('stale', !!q && stale);

      lines.push(q
        ? COINS[coin].label + ' · ' + q.source + ' · ' + timeAgo(q.updated) +
          (stale ? ' · may be out of date' : '')
        : (record && record.error ? COINS[coin].label + ': could not load price' : 'Loading price…'));
    });

    /* A bell after the first price while an alert has gone off; details list which ones. */
    var fired = unseenAlerts();
    if (fired.length) {
      rowEls[0].row.appendChild(bellEl);
      fired.forEach(function (a) {
        lines.push('🔔 ' + formatAlert(a) + ' — reached ' +
          formatPrice(a.triggeredPrice, a.currency, false) + ', ' + timeAgo(a.triggeredAt));
      });
    } else if (bellEl.parentNode) {
      bellEl.parentNode.removeChild(bellEl);
    }

    var detail = lines.join('\n');
    detailEl.textContent = detail;
    box.title = detail + '\nDrag to move · tap for details';

    place();
  }

  /* Position is stored as a fraction of the free space, so it survives resizes and rotation. */
  function place() {
    var vw = document.documentElement.clientWidth || window.innerWidth;
    var vh = document.documentElement.clientHeight || window.innerHeight;
    var w = host.offsetWidth, h = host.offsetHeight;
    var pos = currentPos();
    setMode(scrollsWithPage(settings, HOST_NAME));
    var left = Math.round(pos.x * Math.max(0, vw - w));
    var top = pageMode && typeof pos.py === 'number'
      ? Math.max(0, Math.round(pos.py))                 /* spot on the page */
      : Math.round(pos.y * Math.max(0, vh - h));         /* spot on the screen */
    moveHost(left, top);
  }

  function pageHeight() {
    var d = document.documentElement, b = document.body;
    return Math.max(d.scrollHeight, b ? b.scrollHeight : 0, d.clientHeight);
  }

  function enableDrag() {
    var start = null, moved = false;

    box.addEventListener('pointerdown', function (e) {
      if (e.button !== undefined && e.button !== 0) return;
      start = { x: e.clientX, y: e.clientY, left: curLeft, top: curTop };
      moved = false;
      box.setPointerCapture(e.pointerId);
      e.preventDefault();
    });

    box.addEventListener('pointermove', function (e) {
      if (!start) return;
      var dx = e.clientX - start.x, dy = e.clientY - start.y;
      if (!moved && Math.abs(dx) + Math.abs(dy) < 4) return;
      moved = true;
      box.classList.add('dragging');
      var vw = document.documentElement.clientWidth, vh = document.documentElement.clientHeight;
      var maxTop = pageMode ? pageHeight() - host.offsetHeight : vh - host.offsetHeight;
      var left = Math.min(Math.max(0, start.left + dx), Math.max(0, vw - host.offsetWidth));
      var top = Math.min(Math.max(0, start.top + dy), Math.max(0, maxTop));
      moveHost(left, top);
    });

    function end() {
      if (!start) return;
      start = null;
      box.classList.remove('dragging');
      if (!moved) { toggleDetail(); return; }
      var vw = document.documentElement.clientWidth, vh = document.documentElement.clientHeight;
      var freeX = Math.max(1, vw - host.offsetWidth), freeY = Math.max(1, vh - host.offsetHeight);
      /* Save both forms, so switching between "on screen" and "on the page" keeps the box nearby. */
      var screenTop = pageMode ? curTop - window.scrollY : curTop;
      var pos = {
        x: Math.min(1, Math.max(0, curLeft / freeX)),
        y: Math.min(1, Math.max(0, screenTop / freeY)),
        py: pageMode ? curTop : curTop + window.scrollY
      };
      savePosition(pos);
    }
    box.addEventListener('pointerup', end);
    box.addEventListener('pointercancel', end);
  }

  function toggleDetail() {
    var on = !detailEl.classList.contains('on');
    detailEl.classList.toggle('on', on);
    clearTimeout(detailTimer);
    if (on) detailTimer = setTimeout(function () { detailEl.classList.remove('on'); place(); }, 4000);
    place();
  }

  /* Saves to this site's own position if it has one, otherwise to the shared position. */
  function savePosition(pos) {
    var ownSite = !!settings.sitePositions[HOST_NAME];
    if (ownSite) settings.sitePositions[HOST_NAME] = pos; else settings.pos = pos;
    if (!contextAlive()) return;
    api.storage.local.get('settings').then(function (got) {
      var saved = Object.assign({}, got.settings || {});
      if (ownSite) {
        saved.sitePositions = Object.assign({}, saved.sitePositions || {});
        saved.sitePositions[HOST_NAME] = pos;
      } else {
        saved.pos = pos;
      }
      return api.storage.local.set({ settings: saved });
    }).catch(function () {});
  }

  api.storage.local.get(['settings', 'price']).then(function (got) {
    settings = withDefaults(got.settings);
    record = got.price || null;
    render();
    if (shouldShow()) requestRefresh();
  });

  api.storage.onChanged.addListener(function (changes, area) {
    if (area !== 'local') return;
    if (changes.settings) settings = withDefaults(changes.settings.newValue);
    if (changes.price) record = changes.price.newValue || null;
    if (changes.settings || changes.price) render();
  });

  /* Lets the settings panel check the box can run on this page (browsers block some sites). */
  api.runtime.onMessage.addListener(function (msg, sender, sendResponse) {
    if (msg && msg.type === 'coin-ticker-ping') {
      sendResponse({ here: true });
      return false;
    }
    return false;
  });

  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'visible' && shouldShow()) { requestRefresh(); render(); }
  });

  window.addEventListener('resize', function () { if (host && host.isConnected) place(); });

  /* Re-check every 30s so "out of date" dimming appears even if no update arrives. */
  setInterval(function () {
    if (!contextAlive()) { observer.disconnect(); return; }
    if (document.visibilityState === 'visible' && shouldShow()) render();
  }, 30000);
})();

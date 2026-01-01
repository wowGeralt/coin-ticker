/*
 * Coin Ticker bookmarklet — no install needed.
 *
 * Tap the bookmark to show the price box on the current page; tap it again to remove it.
 * Works in mobile Chrome, Safari and any browser that can't install extensions.
 *
 * Limits compared with the extension:
 *   - it disappears when you go to a new page (tap the bookmark again)
 *   - some sites block it with their security policy
 *   - settings are remembered per website, in that site's localStorage
 *
 * It fetches prices from api.coingecko.com; backups are api.blockchair.com (with
 * api.frankfurter.dev exchange rates for EUR/GBP) and then mempool.space (Bitcoin only).
 * execution/build_extension.py turns this file into the bookmark link.
 * The build minifies it, so: block comments only (no //), end every statement with ";",
 * and add any new local variable or function name to BOOKMARKLET_RENAMES there.
 * Keep it small: Chrome on Android cuts saved bookmarks at about 5,000 characters.
 */
(() => {
  var ID = 'coin-ticker-bm', old = document.getElementById(ID);
  if (old) { old.__stop(); old.remove(); return; }

  var KEY = 'coinTickerBookmarklet', COINS = { bitcoin: 'BTC', monero: 'XMR' }, CUR = ['usd', 'eur', 'gbp'], prefs = { coin: 'bitcoin', currency: 'usd', x: .98, y: .03 };
  try { Object.assign(prefs, JSON.parse(localStorage[KEY])); } catch (e) {}
  var savePrefs = () => { try { localStorage[KEY] = JSON.stringify(prefs); } catch (e) {} };

  /* note: short text shown instead of the price when every source failed */
  var data = {}, updated = 0, source = 'Loading', note = '';

  var host = document.createElement('div');
  host.id = ID;
  host.style.cssText = 'all:initial;position:fixed;z-index:2147483647;left:0;top:0';
  var root = host.attachShadow({ mode: 'open' });
  root.innerHTML =
    '<style>' +
    '.b{display:inline-flex;align-items:center;gap:.45em;padding:.3em .55em;border-radius:.55em;' +
    'background:rgba(22,24,29,.9);color:#fff;font:600 16px/1.2 system-ui,sans-serif;' +
    'white-space:nowrap;cursor:grab;user-select:none;-webkit-user-select:none;touch-action:none}' +
    '.s{font-size:.62em;opacity:.7}.c{font-size:.7em}.u{color:#2c5}.d{color:#e44}' +
    'button{all:unset;cursor:pointer;font-size:.75em;opacity:.6}' +
    '.o .p{opacity:.5}' +
    '</style>' +
    '<div class=b><span class=s></span><span class=p></span><span class=c></span>' +
    '<button title=Coin>⇄</button><button title=Close>×</button></div>';
  var box = root.lastChild, parts = box.children;

  /* Viewport size minus the box size: the room the box can move in. */
  var room = (d = document.documentElement) =>
    [Math.max(1, d.clientWidth - host.offsetWidth), Math.max(1, d.clientHeight - host.offsetHeight)];

  var place = (r = room()) => {
    host.style.left = Math.round(prefs.x * r[0]) + 'px';
    host.style.top = Math.round(prefs.y * r[1]) + 'px';
  };

  var render = () => {
    var c = data[prefs.coin] || {}, v = c[prefs.currency], p = c[prefs.currency + '_24h_change'] ?? c.usd_24h_change,
      digits = v < 1000 ? 2 : 0;
    parts[0].textContent = COINS[prefs.coin];
    parts[1].textContent = v ? v.toLocaleString('en-US', {
      style: 'currency', currency: prefs.currency, minimumFractionDigits: digits, maximumFractionDigits: digits
    }) : note || '…';
    parts[2].textContent = p == null ? '' : (p < 0 ? '▼ ' : '▲ ') + Math.abs(p).toFixed(1) + '%';
    parts[2].className = 'c ' + (p < 0 ? 'd' : 'u');
    box.className = 'b' + (Date.now() - updated > 18e4 ? ' o' : '');
    box.title = source + ' · drag to move, tap price for currency';
    place();
  };

  /* Cross-site fetches send no cookies by default, so no credentials option is needed. */
  var get = (url) => fetch(url, { signal: AbortSignal.timeout(1e4) })
    .then((r) => { if (!r.ok) throw r.status; return r.json(); });

  /*
   * Blockchair gives USD only; EUR/GBP are converted with European Central Bank rates.
   */
  var blockchair = () => Promise.all([
    get('https://api.blockchair.com/stats'),
    get('https://api.frankfurter.dev/v1/latest?base=USD&symbols=EUR,GBP').catch(() => ({}))
  ]).then((r) => {
    var fx = r[1].rates || {}, out = {};
    ['bitcoin', 'monero'].forEach((id) => {
      var s = r[0].data[id].data, u = s.market_price_usd, c = s.market_price_usd_change_24h_percentage;
      out[id] = { usd: u, eur: u * fx.EUR, gbp: u * fx.GBP, usd_24h_change: c };
    });
    return out;
  });

  /*
   * CoinGecko first, then Blockchair, then mempool.space (Bitcoin only).
   */
  var done = (name) => (d) => { Object.assign(data, d); updated = Date.now(); source = name; note = ''; render(); };
  var load = () =>
    get('https://api.coingecko.com/api/v3/simple/price?ids=bitcoin,monero&vs_currencies=usd,eur,gbp&include_24hr_change=true')
      .then(done('CoinGecko'))
      .catch(() => blockchair().then(done('Blockchair')))
      .catch(() => get('https://mempool.space/api/v1/prices')
        .then((d) => done('mempool.space')({ bitcoin: { usd: d.USD, eur: d.EUR, gbp: d.GBP } })))
      /*
       * Sites with a strict Content Security Policy (Facebook, GitHub, ...) only allow
       * requests to their own servers. A bookmarklet runs as part of the page, so it
       * can't get around that; say so in the box instead of showing "…" forever.
       */
      .catch(() => { note = navigator.onLine ? 'blocked by site' : 'offline'; source = 'No price'; render(); });

  var start, moved;
  box.onpointerdown = (e) => {
    if (e.target.tagName == 'BUTTON') return;
    start = [e.clientX, e.clientY, host.offsetLeft, host.offsetTop];
    moved = 0;
    box.setPointerCapture(e.pointerId);
    e.preventDefault();
  };
  box.onpointermove = (e) => {
    if (!start) return;
    var dx = e.clientX - start[0], dy = e.clientY - start[1], r = room();
    if (!moved && Math.abs(dx) + Math.abs(dy) < 4) return;
    moved = 1;
    prefs.x = Math.min(1, Math.max(0, (start[2] + dx) / r[0]));
    prefs.y = Math.min(1, Math.max(0, (start[3] + dy) / r[1]));
    place();
  };
  box.onpointerup = box.onpointercancel = () => {
    if (!start) return;
    start = 0;
    if (!moved) prefs.currency = CUR[(CUR.indexOf(prefs.currency) + 1) % 3];
    savePrefs();
    render();
  };

  parts[3].onclick = () => {
    prefs.coin = prefs.coin == 'bitcoin' ? 'monero' : 'bitcoin';
    savePrefs(); render();
  };
  parts[4].onclick = () => { host.__stop(); host.remove(); };

  var timer = setInterval(load, 6e4), onResize = () => place();
  addEventListener('resize', onResize);
  host.__stop = () => { clearInterval(timer); removeEventListener('resize', onResize); };

  (document.body || document.documentElement).appendChild(host);
  render();
  load();
})();

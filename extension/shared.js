/*
 * shared.js — settings defaults and number formatting.
 * Loaded by the background script, the on-page overlay and the popup,
 * so every part of the extension agrees on the same defaults.
 */

/* Chrome uses `chrome.*`, Firefox also offers `browser.*`. Both return promises in Manifest V3. */
var api = globalThis.browser || globalThis.chrome;

var COINS = {
  bitcoin: { label: 'Bitcoin', symbol: 'BTC' },
  monero: { label: 'Monero', symbol: 'XMR' }
};

var CURRENCIES = {
  usd: { label: 'US Dollar', code: 'USD' },
  eur: { label: 'Euro', code: 'EUR' },
  gbp: { label: 'British Pound', code: 'GBP' }
};

/* Price sources the user can pick. If the chosen one fails, the others are tried as backups. */
var SOURCES = {
  coingecko: { label: 'CoinGecko', note: 'USD, EUR and GBP prices direct from CoinGecko.' },
  blockchair: { label: 'Blockchair', note: 'USD prices from Blockchair; EUR/GBP converted at European Central Bank daily rates. Updates at most once a minute (free-tier limit).' },
  mempool: { label: 'mempool.space', note: 'Bitcoin only, in USD, EUR and GBP. 24-hour change is worked out from mempool.space’s hourly price history. Monero prices come from CoinGecko.' }
};

/* Refresh choices in seconds. 30s is the fastest Chrome allows for background timers. */
var INTERVALS = [30, 60, 120, 300, 600, 1800];

var FONTS = {
  system: { label: 'System', stack: 'system-ui, -apple-system, "Segoe UI", Roboto, sans-serif' },
  rounded: { label: 'Rounded', stack: 'ui-rounded, "SF Pro Rounded", "Arial Rounded MT Bold", system-ui, sans-serif' },
  serif: { label: 'Serif', stack: 'Georgia, "Times New Roman", serif' },
  mono: { label: 'Monospace', stack: 'ui-monospace, "Cascadia Mono", Consolas, "Courier New", monospace' },
  condensed: { label: 'Condensed', stack: '"Arial Narrow", "Roboto Condensed", sans-serif-condensed, sans-serif' },
  bold: { label: 'Impact', stack: 'Impact, "Arial Black", sans-serif' }
};

var DEFAULTS = {
  enabled: true,          /* show the floating price box on web pages */
  coin: 'bitcoin',
  currency: 'usd',
  source: 'coingecko',    /* main price source, see SOURCES */
  interval: 60,          /* seconds between price updates */
  fontSize: 16,           /* px */
  fontFamily: 'system',
  fontWeight: 600,
  textColor: '#ffffff',
  bgColor: '#16181d',
  opacity: 0.9,
  showSymbol: true,       /* small BTC / XMR label before the price */
  showChange: true,       /* show 24h change arrow and percent */
  compact: false,         /* $59.6K instead of $59,621 */
  badge: false,           /* show the price on the toolbar icon */
  hiddenSites: [],        /* hostnames where the box is never shown */
  styleByCoin: false,     /* true: Bitcoin and Monero each have their own look (coinStyles) */
  coinStyles: {},         /* coin -> partial style, used when styleByCoin is on */
  siteStyles: {},         /* hostname -> partial style that overrides everything on that site */
  scrollWithPage: false,    /* false: box stays on screen while scrolling; true: it scrolls away with the page */
  siteScroll: {},            /* hostname -> true/false, overrides scrollWithPage on that site */
  pos: { x: 0.98, y: 0.03 }, /* x, y: 0..1 across the free space of the window; py: px from the top of the page */
  sitePositions: {},         /* hostname -> {x, y, py} for sites that remember their own position */
  showBoth: false,           /* true: the box shows Bitcoin and Monero on two lines */
  alerts: []                 /* price alerts, see cleanAlerts() */
};

/* Settings that belong to particular websites. Export can leave them out. */
var SITE_KEYS = ['hiddenSites', 'sitePositions', 'siteScroll', 'siteStyles'];

/* Coins the box shows: the chosen coin first, then the other one if "show both" is on. */
function shownCoins(settings) {
  var list = [settings.coin];
  if (settings.showBoth) Object.keys(COINS).forEach(function (c) { if (c !== settings.coin) list.push(c); });
  return list;
}

/*
 * A price alert:
 *   { id, coin, currency, price, direction: 'above'|'below', active,
 *     triggeredAt, triggeredPrice, seen }
 * "active" alerts are checked after every price update. When one fires it
 * becomes inactive (so it only fires once) and stays in the list, unseen,
 * until the popup is opened.
 */
function cleanAlerts(list) {
  if (!Array.isArray(list)) return [];
  var out = [];
  list.forEach(function (a) {
    if (!a || typeof a !== 'object') return;
    var price = Number(a.price);
    if (!COINS[a.coin] || !CURRENCIES[a.currency] || !(price > 0) || !isFinite(price)) return;
    out.push({
      id: typeof a.id === 'string' && a.id ? a.id.slice(0, 40) : 'a' + Date.now().toString(36) + out.length,
      coin: a.coin,
      currency: a.currency,
      price: price,
      direction: a.direction === 'below' ? 'below' : 'above',
      active: a.active !== false,
      triggeredAt: typeof a.triggeredAt === 'number' ? a.triggeredAt : 0,
      triggeredPrice: typeof a.triggeredPrice === 'number' ? a.triggeredPrice : 0,
      seen: a.seen !== false
    });
  });
  return out.slice(0, 50);
}

/* "BTC above $60,000" */
function formatAlert(a) {
  return COINS[a.coin].symbol + ' ' + a.direction + ' ' + formatPrice(a.price, a.currency, false);
}

/*
 * Look of the box, in layers (later wins):
 *   1. the main settings (fontSize, fontFamily, … at the top level)
 *   2. coinStyles[coin], if "separate style for each coin" is on
 *   3. siteStyles[hostname], if that site has its own style
 * Layers 2 and 3 only hold the values that were changed there.
 */
var STYLE_KEYS = ['fontSize', 'fontFamily', 'fontWeight', 'textColor', 'bgColor', 'opacity'];

function cleanStyle(o) {
  var out = {};
  if (!o || typeof o !== 'object') return out;
  if (typeof o.fontSize === 'number' && o.fontSize >= 8 && o.fontSize <= 96) out.fontSize = o.fontSize;
  if (typeof o.fontFamily === 'string' && FONTS[o.fontFamily]) out.fontFamily = o.fontFamily;
  if (typeof o.fontWeight === 'number') out.fontWeight = o.fontWeight;
  if (typeof o.textColor === 'string' && /^#[0-9a-f]{6}$/i.test(o.textColor)) out.textColor = o.textColor;
  if (typeof o.bgColor === 'string' && /^#[0-9a-f]{6}$/i.test(o.bgColor)) out.bgColor = o.bgColor;
  if (typeof o.opacity === 'number' && o.opacity >= 0 && o.opacity <= 1) out.opacity = o.opacity;
  return out;
}

function cleanStyleMap(m) {
  var out = {};
  if (!m || typeof m !== 'object' || Array.isArray(m)) return out;
  Object.keys(m).forEach(function (k) {
    var s = cleanStyle(m[k]);
    if (Object.keys(s).length) out[k] = s;
  });
  return out;
}

function effectiveStyle(settings, coin, hostname) {
  var s = {};
  STYLE_KEYS.forEach(function (k) { s[k] = settings[k]; });
  if (settings.styleByCoin && settings.coinStyles[coin]) Object.assign(s, settings.coinStyles[coin]);
  if (hostname && settings.siteStyles[hostname]) Object.assign(s, settings.siteStyles[hostname]);
  return s;
}

/* Does the box scroll with the page on this site? */
function scrollsWithPage(settings, hostname) {
  return typeof settings.siteScroll[hostname] === 'boolean' ? settings.siteScroll[hostname] : !!settings.scrollWithPage;
}

function isPlainObject(o) {
  return !!o && typeof o === 'object' && !Array.isArray(o);
}

/* {x, y} fractions 0..1 plus optional py (px from the top of the page); null if unusable. */
function cleanPos(p) {
  if (!isPlainObject(p) || typeof p.x !== 'number' || typeof p.y !== 'number' ||
      !isFinite(p.x) || !isFinite(p.y)) return null;
  var out = { x: Math.min(1, Math.max(0, p.x)), y: Math.min(1, Math.max(0, p.y)) };
  if (typeof p.py === 'number' && isFinite(p.py)) out.py = Math.max(0, p.py);
  return out;
}

/* Settings are stored under one key so a single change event covers everything. */
function withDefaults(saved) {
  var s = Object.assign({}, DEFAULTS, saved || {});
  s.pos = cleanPos(saved && saved.pos) || Object.assign({}, DEFAULTS.pos);
  if (!COINS[s.coin]) s.coin = DEFAULTS.coin;
  if (!CURRENCIES[s.currency]) s.currency = DEFAULTS.currency;
  if (!FONTS[s.fontFamily]) s.fontFamily = DEFAULTS.fontFamily;
  if (!SOURCES[s.source]) s.source = DEFAULTS.source;
  s.hiddenSites = Array.isArray(s.hiddenSites)
    ? s.hiddenSites.filter(function (h) { return typeof h === 'string' && h; }) : [];
  var sp = {};
  if (isPlainObject(s.sitePositions)) Object.keys(s.sitePositions).forEach(function (h) {
    var p = cleanPos(s.sitePositions[h]);
    if (p) sp[h] = p;
  });
  s.sitePositions = sp;
  var sc = {};
  if (isPlainObject(s.siteScroll)) Object.keys(s.siteScroll).forEach(function (h) {
    if (typeof s.siteScroll[h] === 'boolean') sc[h] = s.siteScroll[h];
  });
  s.siteScroll = sc;
  ['enabled', 'showSymbol', 'showChange', 'compact', 'badge', 'scrollWithPage'].forEach(function (k) {
    if (typeof s[k] !== 'boolean') s[k] = DEFAULTS[k];
  });
  var base = cleanStyle(s);
  STYLE_KEYS.forEach(function (k) { s[k] = k in base ? base[k] : DEFAULTS[k]; });
  s.styleByCoin = !!s.styleByCoin;
  s.coinStyles = cleanStyleMap(s.coinStyles);
  s.siteStyles = cleanStyleMap(s.siteStyles);
  s.interval = Math.max(30, Number(s.interval) || DEFAULTS.interval);
  s.showBoth = !!s.showBoth;
  s.alerts = cleanAlerts(s.alerts);
  return s;
}

/* $59,621 / €54,269 / £45,418. Prices under 1,000 (Monero) keep cents. */
function formatPrice(value, currency, compact) {
  if (typeof value !== 'number' || !isFinite(value)) return '—';
  var opts = { style: 'currency', currency: currency.toUpperCase() };
  if (compact && value >= 1000) {
    opts.notation = 'compact';
    opts.maximumFractionDigits = 1;
  } else {
    opts.maximumFractionDigits = value < 1000 ? 2 : 0;
    opts.minimumFractionDigits = value < 1000 ? 2 : 0;
  }
  return new Intl.NumberFormat('en-US', opts).format(value);
}

function formatChange(pct) {
  if (typeof pct !== 'number' || !isFinite(pct)) return '';
  var arrow = pct >= 0 ? '▲' : '▼';
  return arrow + ' ' + Math.abs(pct).toFixed(1) + '%';
}

/* Toolbar badges fit about 4 characters: 352, 5.9k, 60k, 124k. */
function formatBadge(value) {
  if (typeof value !== 'number' || !isFinite(value)) return '';
  if (value < 1000) return String(Math.round(value));
  if (value < 10000) return (value / 1000).toFixed(1) + 'k';
  if (value < 1000000) return Math.round(value / 1000) + 'k';
  return (value / 1000000).toFixed(1) + 'M';
}

/* Pulls the numbers for the chosen coin/currency out of the stored price record. */
function pickQuote(priceRecord, settings, coinId, currencyId) {
  var cur = currencyId || settings.currency;
  var coin = priceRecord && priceRecord.coins && priceRecord.coins[coinId || settings.coin];
  if (!coin) return null;
  return {
    price: coin[cur],
    change: coin[cur + '_24h_change'],
    updated: coin.updated,
    source: coin.source
  };
}

/* Blockchair's free tier allows about one request a minute, so it never refreshes faster. */
function effectiveInterval(settings) {
  return settings.source === 'blockchair' ? Math.max(settings.interval, 60) : settings.interval;
}

/* A price is "stale" when it is older than three refresh periods (and at least 3 minutes). */
function isStale(quote, settings) {
  if (!quote || !quote.updated) return true;
  var limit = Math.max(effectiveInterval(settings) * 3, 180) * 1000;
  return Date.now() - quote.updated > limit;
}

function timeAgo(ms) {
  if (!ms) return 'never';
  var s = Math.round((Date.now() - ms) / 1000);
  if (s < 60) return s + 's ago';
  if (s < 3600) return Math.round(s / 60) + ' min ago';
  return Math.round(s / 3600) + ' h ago';
}

/*
 * background.js — the only part that talks to the internet.
 *
 * It fetches prices once per refresh period and saves them to extension storage.
 * Every open tab reads from storage, so ten tabs still make one request.
 *
 * Network requests go only to:
 *   https://api.coingecko.com   (Bitcoin + Monero, USD/EUR/GBP, 24h change)
 *   https://api.blockchair.com  (Bitcoin + Monero, USD only, 24h change)
 *   https://api.frankfurter.dev (USD→EUR/GBP daily rates, only for Blockchair prices)
 *   https://mempool.space       (Bitcoin only, USD/EUR/GBP; 24h change from its price history)
 * The source chosen in settings is tried first; the others are backups. If the chosen source
 * has no price for the selected coin (mempool.space has no Monero), the backups fill it in.
 * Nothing about you or the pages you visit is sent anywhere.
 */

/* Chrome runs this as a service worker and needs shared.js imported.
   Firefox loads shared.js itself (see "scripts" in manifest.json). */
if (typeof importScripts === 'function' && typeof DEFAULTS === 'undefined') {
  importScripts('shared.js');
}

var COINGECKO_URL = 'https://api.coingecko.com/api/v3/simple/price' +
  '?ids=bitcoin,monero&vs_currencies=usd,eur,gbp&include_24hr_change=true';
var MEMPOOL_URL = 'https://mempool.space/api/v1/prices';
var MEMPOOL_HISTORY_URL = 'https://mempool.space/api/v1/historical-price?currency=USD&timestamp=';
var MEMPOOL_HISTORY_MAX_AGE_MS = 30 * 60 * 1000; /* history is hourly; refresh it every 30 min */
var BLOCKCHAIR_URL = 'https://api.blockchair.com/stats'; /* one request covers every coin */
var FX_URL = 'https://api.frankfurter.dev/v1/latest?base=USD&symbols=EUR,GBP';
var FX_MAX_AGE_MS = 6 * 60 * 60 * 1000; /* ECB rates change once a day */
var REQUEST_TIMEOUT_MS = 10000;
var MIN_GAP_MS = 25000; /* never hit the APIs more than about twice a minute */
var ALARM = 'refresh-price';

var inFlight = null;

async function getSettings() {
  var got = await api.storage.local.get('settings');
  return withDefaults(got.settings);
}

async function getPriceRecord() {
  var got = await api.storage.local.get('price');
  return got.price || { coins: {}, lastAttempt: 0, error: null };
}

async function fetchJson(url) {
  var ctrl = new AbortController();
  var timer = setTimeout(function () { ctrl.abort(); }, REQUEST_TIMEOUT_MS);
  try {
    var res = await fetch(url, { signal: ctrl.signal, cache: 'no-store', credentials: 'omit' });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    return await res.json();
  } finally {
    clearTimeout(timer);
  }
}

async function fetchFromCoinGecko() {
  var data = await fetchJson(COINGECKO_URL);
  var now = Date.now();
  var coins = {};
  Object.keys(COINS).forEach(function (id) {
    var c = data[id];
    if (!c || typeof c.usd !== 'number') return;
    coins[id] = {
      usd: c.usd, eur: c.eur, gbp: c.gbp,
      usd_24h_change: c.usd_24h_change,
      eur_24h_change: c.eur_24h_change,
      gbp_24h_change: c.gbp_24h_change,
      updated: now,
      source: 'CoinGecko'
    };
  });
  if (!coins.bitcoin) throw new Error('CoinGecko returned no data');
  return coins;
}

/* USD→EUR/GBP rates, cached in the price record for a few hours. */
async function getFxRates(record) {
  var now = Date.now();
  if (record.fx && now - record.fx.updated < FX_MAX_AGE_MS) return record.fx;
  try {
    var d = await fetchJson(FX_URL);
    if (d && d.rates && typeof d.rates.EUR === 'number' && typeof d.rates.GBP === 'number') {
      record.fx = { eur: d.rates.EUR, gbp: d.rates.GBP, updated: now, date: d.date };
    }
  } catch (e) { /* keep any older rates */ }
  return record.fx || null;
}

async function fetchFromBlockchair(record, settings) {
  var data = await fetchJson(BLOCKCHAIR_URL);
  var fx = await getFxRates(record);
  if (!fx && settings.currency !== 'usd') throw new Error('no EUR/GBP exchange rate');
  var now = Date.now();
  var coins = {};
  Object.keys(COINS).forEach(function (id) {
    var s = data && data.data && data.data[id] && data.data[id].data;
    if (!s || typeof s.market_price_usd !== 'number') return;
    var usd = s.market_price_usd;
    var chg = s.market_price_usd_change_24h_percentage;
    coins[id] = {
      usd: usd,
      eur: fx ? usd * fx.eur : null,
      gbp: fx ? usd * fx.gbp : null,
      /* 24h change is measured in USD; converted prices reuse it */
      usd_24h_change: chg,
      eur_24h_change: fx ? chg : null,
      gbp_24h_change: fx ? chg : null,
      updated: now,
      source: 'Blockchair'
    };
  });
  if (!coins.bitcoin) throw new Error('Blockchair returned no data');
  return coins;
}

/* Bitcoin's USD price about 24 hours ago (hourly history), cached for 30 minutes. */
async function getMempoolDayAgo(record) {
  var now = Date.now();
  if (record.mempoolDayAgo && now - record.mempoolDayAgo.fetched < MEMPOOL_HISTORY_MAX_AGE_MS) {
    return record.mempoolDayAgo.usd;
  }
  try {
    var ts = Math.floor(now / 1000) - 86400;
    var h = await fetchJson(MEMPOOL_HISTORY_URL + ts);
    var p = h && h.prices && h.prices[0];
    if (p && typeof p.USD === 'number' && p.USD > 0) {
      record.mempoolDayAgo = { usd: p.USD, time: p.time, fetched: now };
    }
  } catch (e) { /* no 24h change this time; the price itself still shows */ }
  return record.mempoolDayAgo ? record.mempoolDayAgo.usd : null;
}

async function fetchFromMempool(record) {
  var d = await fetchJson(MEMPOOL_URL);
  if (typeof d.USD !== 'number') throw new Error('mempool.space returned no data');
  var dayAgo = await getMempoolDayAgo(record);
  /* Change is measured in USD and reused for EUR/GBP, as with Blockchair. */
  var chg = dayAgo ? (d.USD - dayAgo) / dayAgo * 100 : null;
  return {
    bitcoin: {
      usd: d.USD, eur: d.EUR, gbp: d.GBP,
      usd_24h_change: chg, eur_24h_change: chg, gbp_24h_change: chg,
      updated: Date.now(),
      source: 'mempool.space'
    }
  };
}

/* The chosen source first, then the others as backups. */
function sourceOrder(settings) {
  var all = {
    coingecko: { name: 'CoinGecko', run: fetchFromCoinGecko },
    blockchair: { name: 'Blockchair', run: fetchFromBlockchair },
    mempool: { name: 'mempool.space', run: fetchFromMempool }
  };
  var order = { coingecko: ['coingecko', 'blockchair', 'mempool'],
                blockchair: ['blockchair', 'coingecko', 'mempool'],
                mempool: ['mempool', 'coingecko', 'blockchair'] }[settings.source];
  return order.map(function (k) { return all[k]; });
}

/*
 * Fetch new prices unless the stored ones are still fresh.
 * mode: 'auto' (timer, tab opened), 'force' (Refresh button), 'now' (source changed).
 */
function refresh(mode) {
  /* A settings change ('now') must not be swallowed by a refresh that started before it. */
  if (inFlight) {
    return mode === 'now' ? inFlight.then(function () { return refresh('now'); }) : inFlight;
  }
  inFlight = (async function () {
    var settings = await getSettings();
    var record = await getPriceRecord();
    var now = Date.now();

    var floor = settings.source === 'blockchair' ? 55000 : MIN_GAP_MS;
    var gap = mode === 'now' ? 0
      : mode === 'force' ? floor
      : Math.max(floor, effectiveInterval(settings) * 1000 - 5000);
    if (now - (record.lastAttempt || 0) < gap) return record;

    record.lastAttempt = now;
    /*
     * Go down the list until we have the coin the user is looking at.
     * Earlier sources win: a backup only fills in coins the earlier ones didn't give.
     */
    var fresh = null;
    var errors = [];
    var sources = sourceOrder(settings);
    var needed = neededCoins(settings);
    var haveAll = function () { return fresh && needed.every(function (c) { return fresh[c]; }); };
    for (var i = 0; i < sources.length && !haveAll(); i++) {
      try {
        var got = await sources[i].run(record, settings);
        fresh = fresh || {};
        Object.keys(got).forEach(function (id) { if (!fresh[id]) fresh[id] = got[id]; });
      } catch (e) {
        errors.push(sources[i].name + ': ' + e.message);
      }
    }

    /* Keep old values for any coin no source could provide this time. */
    record.coins = Object.assign({}, record.coins, fresh || {});
    record.error = fresh ? (errors.length ? errors[0] : null) : errors.join('; ');
    await api.storage.local.set({ price: record });
    await updateBadge(settings, record);
    if (fresh) await checkAlerts(record);
    return record;
  })().finally(function () { inFlight = null; });
  return inFlight;
}

/* Coins we must have a price for: the ones on screen plus any with an active alert. */
function neededCoins(settings) {
  var list = shownCoins(settings);
  settings.alerts.forEach(function (a) {
    if (a.active && list.indexOf(a.coin) < 0) list.push(a.coin);
  });
  return list;
}

function hasActiveAlerts(settings) {
  return settings.alerts.some(function (a) { return a.active; });
}

/*
 * Price alerts. Each active alert fires once, when the price reaches its target
 * (direction "above": price >= target; "below": price <= target). Old prices are ignored,
 * so a price saved hours ago can't set off an alert.
 */
async function checkAlerts(record) {
  var settings = await getSettings(); /* read again: the popup may have changed alerts meanwhile */
  var fired = [];
  settings.alerts.forEach(function (a) {
    if (!a.active) return;
    var q = pickQuote(record, settings, a.coin, a.currency);
    if (!q || typeof q.price !== 'number' || isStale(q, settings)) return;
    var hit = a.direction === 'above' ? q.price >= a.price : q.price <= a.price;
    if (!hit) return;
    a.active = false;
    a.triggeredAt = Date.now();
    a.triggeredPrice = q.price;
    a.seen = false;
    fired.push(a);
  });
  if (!fired.length) return;
  await api.storage.local.set({ settings: settings });
  for (var i = 0; i < fired.length; i++) await notify(fired[i]);
}

/* A system notification, if the user allowed them (optional permission asked for in the popup). */
async function notify(a) {
  try {
    if (!api.notifications || !api.notifications.create) return;
    if (api.permissions && api.permissions.contains &&
        !(await api.permissions.contains({ permissions: ['notifications'] }))) return;
    await api.notifications.create('coin-ticker-' + a.id, {
      type: 'basic',
      iconUrl: api.runtime.getURL('icons/icon128.png'),
      title: 'Coin Ticker: ' + COINS[a.coin].symbol + ' is ' + a.direction + ' ' +
        formatPrice(a.price, a.currency, false),
      message: COINS[a.coin].label + ' is now ' + formatPrice(a.triggeredPrice, a.currency, false) + '.'
    });
  } catch (e) {
    /* No notifications on this browser: the bell on the price box still shows the alert. */
  }
}

async function updateBadge(settings, record) {
  if (!api.action || !api.action.setBadgeText) return; /* e.g. Firefox for Android */
  try {
    if (!settings.badge) {
      await api.action.setBadgeText({ text: '' });
      await api.action.setTitle({ title: 'Coin Ticker' });
      return;
    }
    var q = pickQuote(record, settings);
    var text = q ? formatBadge(q.price) : '';
    await api.action.setBadgeText({ text: text });
    var color = !q || isStale(q, settings) ? '#6b7280'
      : (typeof q.change === 'number' && q.change < 0 ? '#dc2626' : '#16a34a');
    await api.action.setBadgeBackgroundColor({ color: color });
    if (api.action.setBadgeTextColor) await api.action.setBadgeTextColor({ color: '#ffffff' });
    var title = q
      ? COINS[settings.coin].symbol + ' ' + formatPrice(q.price, settings.currency, false) +
        (typeof q.change === 'number' ? '  ' + formatChange(q.change) : '') +
        '\nUpdated ' + timeAgo(q.updated) + ' from ' + q.source
      : 'Coin Ticker — no price yet';
    await api.action.setTitle({ title: title });
  } catch (e) {
    /* Badge is optional; never let it break price updates. */
  }
}

/* Only poll when something is actually showing a price. */
async function schedule() {
  var settings = await getSettings();
  var period = Math.max(effectiveInterval(settings) / 60, 0.5);
  if (!settings.enabled && !settings.badge && !hasActiveAlerts(settings)) {
    await api.alarms.clear(ALARM);
    return;
  }
  var existing = await api.alarms.get(ALARM);
  if (!existing || existing.periodInMinutes !== period) {
    await api.alarms.create(ALARM, { periodInMinutes: period, delayInMinutes: period });
  }
}

api.alarms.onAlarm.addListener(function (alarm) {
  if (alarm.name === ALARM) refresh('auto');
});

/*
 * Chrome only runs content scripts in tabs opened *after* install or update, so tabs that were
 * already open (like a webmail tab left open all day) would show nothing until reloaded.
 * Add the box to those tabs now. Firefox does this by itself; there the call simply fails quietly.
 */
async function injectIntoOpenTabs() {
  if (!api.scripting || !api.scripting.executeScript) return;
  var tabs = await api.tabs.query({ url: ['http://*/*', 'https://*/*'] });
  tabs.forEach(function (tab) {
    if (tab.discarded) return;
    api.scripting.executeScript({ target: { tabId: tab.id }, files: ['shared.js', 'content.js'] })
      .catch(function () { /* e.g. Chrome Web Store pages, which no extension may touch */ });
  });
}

api.runtime.onInstalled.addListener(function () {
  schedule();
  refresh('force');
  injectIntoOpenTabs().catch(function () {});
});
api.runtime.onStartup.addListener(function () { schedule(); refresh('auto'); });

api.storage.onChanged.addListener(function (changes, area) {
  if (area !== 'local' || !changes.settings) return;
  var before = withDefaults(changes.settings.oldValue);
  var after = withDefaults(changes.settings.newValue);
  var wasActive = before.enabled || before.badge || hasActiveAlerts(before);
  var isActive = after.enabled || after.badge || hasActiveAlerts(after);
  if (before.interval !== after.interval || before.source !== after.source || wasActive !== isActive) {
    schedule();
    if (before.source !== after.source) refresh('now');
    else if (isActive && !wasActive) refresh('auto');
  }
  /*
   * After switching coin or currency, turning on "show both", or adding an alert, there may be
   * no price for it yet (e.g. Monero while using mempool.space, or EUR on Blockchair before an
   * exchange rate was loaded). Fetch one right away.
   */
  if (before.source === after.source &&
      (before.currency !== after.currency || before.coin !== after.coin ||
       before.showBoth !== after.showBoth ||
       JSON.stringify(before.alerts) !== JSON.stringify(after.alerts))) {
    getPriceRecord().then(function (r) {
      var pairs = shownCoins(after).map(function (c) { return [c, after.currency]; });
      after.alerts.forEach(function (a) { if (a.active) pairs.push([a.coin, a.currency]); });
      var missing = pairs.some(function (p) {
        var q = pickQuote(r, after, p[0], p[1]);
        return !q || typeof q.price !== 'number' || isStale(q, after);
      });
      if (missing) refresh('now');
      else if (hasActiveAlerts(after)) checkAlerts(r); /* a new alert may already be met */
    });
  }
  if (before.badge !== after.badge || before.coin !== after.coin || before.currency !== after.currency) {
    getPriceRecord().then(function (r) { updateBadge(after, r); });
  }
});

/* Tabs and the popup ask for a refresh when they open; we skip it if prices are fresh. */
api.runtime.onMessage.addListener(function (msg, sender, sendResponse) {
  if (msg && msg.type === 'refresh') {
    refresh(msg.force ? 'force' : 'auto')
      .then(function () { sendResponse({ ok: true }); })
      .catch(function (e) { sendResponse({ ok: false, error: String(e) }); });
    return true; /* keep the channel open for the async reply (works in Chrome and Firefox) */
  }
  return false;
});

/* Keyboard shortcut (default Alt+Shift+K) shows or hides the price box everywhere. */
if (api.commands && api.commands.onCommand) {
  api.commands.onCommand.addListener(function (command) {
    if (command !== 'toggle-box') return;
    getSettings().then(function (s) {
      s.enabled = !s.enabled;
      return api.storage.local.set({ settings: s });
    });
  });
}

schedule();

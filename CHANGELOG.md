# Release notes

Your settings are kept when you update to any of these versions.

## 2.0.1

- **Shorter site list.** The settings panel lists sites where the box is hidden, has its own position or has its own style. Once that list gets long, it now shows only the first 10 sites, with a **Show N more** link for the rest. The site you're on is always listed first. The Android app's "Hidden in" list works the same way.

## 2.0.0

New features in the browser extension and the Android app:
- **Price alerts.** Get a notification when Bitcoin or Monero goes above or below a price you set. A 🔔 on the box shows alerts you haven't seen yet.
- **Show both coins.** Bitcoin and Monero can be shown at once, one row each, with each coin keeping its own colours.
- **Show/hide shortcut.** `Alt+Shift+K` turns the box on and off (you can change the keys). On Android, there's a Quick Settings tile instead.
- **Back up your settings.** Export them to a file and import them on another computer or phone. The extension and the Android app use the same file format. Invalid values in a file are skipped, so a damaged file can't break the box.

## 1.4.3

- **Pages where browsers block extensions.** Browsers don't let extensions run on some pages, such as their own settings pages and add-on stores. On these pages the settings panel now says so, instead of looking broken.
- **Bookmarklet works in Chrome on Android.** It was too long for Chrome on Android to save in full, so it silently did nothing. It's now much shorter.
- **Bookmarklet explains itself.** On sites that block outside connections, the box now says "blocked by site" (or "offline") instead of showing "…" forever.
- **New: Android app.** A floating price box over other apps, for phones where the extension can't run.

## 1.4.2

- **Fixed: colour picker in Firefox.** On Windows, picking a colour never reached the extension. Every colour now also has one-click swatches and a box for a hex code such as `#F7931A`.

## 1.4.1

- **Fixed: flickering settings panel in Firefox.** The panel kept resizing itself on desktop Firefox.

## 1.4.0

- **Style per site.** Colours, font and size can be different on one site while everything else follows your normal settings.
- **Style per coin.** Bitcoin and Monero can each have their own look.

## 1.3.0

- **New price source: mempool.space** (Bitcoin only; Monero then comes from CoinGecko). Includes the 24-hour change.
- **Scroll with the page.** The box can stay where you put it on the page, instead of staying in the same spot on screen. You can set this for every site or for one site.
- **Fixed:** switching the price source while a price update was running was ignored.

## 1.2.0

- **Fixed: box missing on some web apps.** Some web apps hide or delete elements they don't recognise. The box now survives this and comes back if it's removed.
- **Fixed: box missing in tabs that were already open.** In Chrome, the box is now added to open tabs right after you install or update the extension, without reloading them.
- **Position per site.** The box can have its own position on one site.
- **New icon:** the Bitcoin logo.

## 1.1.0

- **Choice of price source:** CoinGecko or Blockchair. If the chosen one fails, the other is tried automatically, then mempool.space.
- Tap the box to see which source the price came from.
- EUR and GBP prices from Blockchair are converted from USD using European Central Bank daily rates.

## 1.0.0

- First release: a small floating Bitcoin or Monero price box for Chrome and Firefox, plus a bookmarklet. You can turn it on and off, drag it anywhere, and choose the currency (USD, EUR, GBP), refresh rate, colours, font and size.

# Coin Ticker

A small, movable box that shows the live **Bitcoin** and/or **Monero** price in **USD, EUR or GBP**, on every web page or on top of every app on your phone.

Open source (MIT licence). No tracking, no accounts, no ads, no third-party libraries. It only connects to public price services (see [Privacy](#privacy)).

**[⬇ Download the latest version](../../releases/latest)** · [What's new in each version](CHANGELOG.md)

| Where | What to use |
|---|---|
| Chrome, Edge, Brave (Windows, macOS, Linux) | Browser extension |
| Firefox (Windows, macOS, Linux and Android) | Browser add-on (Android needs one extra step, see below) |
| Any Android phone, over every app | Android app |
| Chrome on Android, iPhone, Safari | Bookmarklet (no install) |

---

## Features

- **Live price** of Bitcoin, Monero, or both at once, in USD, EUR or GBP
- **Price alerts:** a notification when a coin goes above or below a price you choose
- **Move it anywhere:** drag the box; the position is remembered and adapts to window size and phone rotation
- **Your look:** size, font, weight, text colour, background colour and transparency
  - optionally a different look for each coin (e.g. orange for Bitcoin, grey for Monero)
  - optionally a different look, position or visibility on particular websites (or apps, on Android)
- **Show/hide in one step:** keyboard shortcut `Alt+Shift+K` on a computer, Quick Settings tile on Android
- **24-hour change** (▲ green / ▼ red), short format ($59.6K), optional BTC/XMR label
- **Choice of price source:** CoinGecko (default), Blockchair or mempool.space, with the others as automatic backups
- **Refresh** every 30 seconds, 1, 2, 5, 10 or 30 minutes
- **Stays on screen** while you scroll, or stays at its spot on the page (for all sites or per site)
- **Back up and share settings** as a small file; it works between the browser extension and the Android app
- Optional price on the toolbar icon (computer) or in the notification (Android)
- Dims when the price is out of date; tap the box to see where the price came from and when

---

## Install

Download the files from the **[latest release](../../releases/latest)**.

### Chrome, Edge, Brave

1. Download `coin-ticker-<version>-chrome.zip` and unzip it into a folder you'll keep (for example `Documents\Coin Ticker`).
2. Open `chrome://extensions` (Edge: `edge://extensions`) and turn on **Developer mode**.
3. Click **Load unpacked** and choose that folder.
4. Click the puzzle-piece icon and pin **Coin Ticker**. Its icon opens the settings.

To update later: unzip the new version into the same folder, then click the reload arrow on Coin Ticker in `chrome://extensions`. Your settings are kept.

### Firefox (computer)

1. Open `coin-ticker-<version>-firefox.xpi` from the release in Firefox.
2. Click **Add**.

The file is signed by Mozilla, so Firefox installs it normally. To update, install the newer `.xpi` the same way; your settings are kept.

### Firefox for Android

Firefox for Android only installs add-on files from a hidden debug menu. The menu turns itself off again when Firefox is closed, so repeat step 2 each time you install or update.

1. In Firefox, download `coin-ticker-<version>-firefox.xpi` from the release.
2. Open **Settings → About Firefox** and tap the Firefox logo at the top several times, until a message says **Debug menu enabled**.
3. Go back to **Settings**. A new option, **Install extension from file**, now appears.
4. Tap it, choose the `.xpi` file you downloaded, and tap **Add**.

To update, download the newer `.xpi` and install it the same way, turning the debug menu on again first. Your settings are kept.

### Android app

The app shows the price box on top of every app: browsers, YouTube, the home screen. It isn't on the Play Store, so you install the file yourself.

1. Download `coin-ticker-<version>-android.apk` on your phone and open it.
2. If Android asks, allow your browser or file manager to **install unknown apps**, go back, and tap **Install**.
3. Open **Coin Ticker** and tap **Allow display over other apps**, then switch Coin Ticker on in the list.
4. Optional: allow notifications (for price alerts and the price in the notification bar) and **Usage access** (only needed for per-app settings).

To update, install the newer APK over the old one; your settings are kept. Needs Android 8 or newer.

### Bookmarklet (Chrome on Android, iPhone, Safari)

Phone browsers like Chrome on Android and Safari don't allow extensions. A bookmarklet is a bookmark that adds the price box to the page you're on.

1. Open `bookmarklet.html` from the release on your phone and tap **Copy code**.
2. Bookmark any page, then edit that bookmark: name it `Coin Ticker` and replace its address with the copied code (it starts with `javascript:`).
3. On any website, type `Coin Ticker` in the address bar and tap the starred suggestion. The box appears.

`bookmarklet.html` has detailed steps for Chrome on Android, iPhone and computers. Tap the price to switch currency, **⇄** to switch coin, **×** to close. Some sites (banks, GitHub) block bookmarklets; the extension and the app aren't affected.

---

## How to use it

### Browser extension

Click the Coin Ticker icon in the toolbar to open the settings. Every change applies straight away on all open tabs.

- **Move the box:** drag it. All sites share one position, unless you tick **Remember a separate position on this site** while on a site. **Reset position** puts it back in the top-right corner.
- **Hide it on a site:** **Hide here**. Hidden sites, own positions and own styles are listed at the bottom of the panel; the first 10 are shown, and **Show more** lists the rest.
- **Colours:** tap a colour dot, or type a colour code like `#F7931A` (Bitcoin orange).
- **A different look for each coin:** tick **Separate style for each coin**. The style controls then change the coin selected under **Coin**.
- **A different look on one site:** while on that site, set **Style changes apply to** to **Only *that site***, then change the style.
- **Both coins:** tick **Show Bitcoin and Monero together**.
- **When you scroll:** by default the box stays on screen. Tick **Scroll with the page** to leave it at its spot on the page instead, or choose per site under **When scrolling on this site**.
- **Price alerts:** type a price under **Price alerts** and click **Add**. It's for the coin and currency selected above. If the price is above the current one, you're told when the coin rises to it; if below, when it falls to it. Each alert goes off once; a 🔔 then shows on the box until you open the settings. **Re-arm** sets it again. Alerts keep working while the box is hidden.
- **Keyboard shortcut:** `Alt+Shift+K` (on a Mac: `Option+Shift+K`) shows or hides the box. To change it, click **Change** in the panel (Chrome), or open `about:addons` → ⚙ → **Manage Extension Shortcuts** (Firefox).
- **Back up / share:** opens a page where you can download your settings as a file or copy them as text, and import someone else's. Untick **Include site settings** before sharing if you don't want others to see which sites you hid the box on.

**The box doesn't appear on a page?** Reload the page. Browsers never let extensions run on some pages: their own settings pages, add-on stores, and (in Firefox) Mozilla's websites. The settings panel tells you when you're on one of these.

### Android app

Open the **Coin Ticker** app for settings, or **hold the box** to open them with the app you're in already chosen.

- **Move:** drag the box. **Details:** tap it.
- **Look, coins, currency, source, refresh:** the same choices as the extension.
- **Per-app settings:** under **Apps**, choose an app to hide the box there or give it its own position or style. This needs **Usage access**, which only lets Coin Ticker see which app is in front.
- **Price alerts:** type a price and tap **Add alert**. You get a notification once; **Re-arm** sets it again.
- **Show/hide in one tap:** add the **Coin Ticker** tile to Quick Settings (swipe down, tap the pencil, drag the tile in). On Android 13 and newer, the **Add the Quick Settings tile** button does it for you.
- **Back up and share:** **Share…** or **Save to file**; import with **Open file…** or **Paste copied text**. Files from the browser extension work too.
- **Battery:** one small request per refresh period, and nothing at all while the screen is off.

---

## Privacy

- Coin Ticker has no servers, no analytics and no accounts. Your settings stay on your device.
- It only connects to these public services, to get prices:
  - `api.coingecko.com`: Bitcoin and Monero prices
  - `api.blockchair.com`: Bitcoin and Monero prices (if chosen)
  - `mempool.space`: Bitcoin prices (if chosen)
  - `api.frankfurter.dev`: euro and pound exchange rates, only for Blockchair prices
- Nothing about you or the pages you visit is sent. Like any website you open, these services see your IP address when the price is fetched.
- The extension draws the box on pages but never reads them. The permission to "read and change data on websites" is needed only to add the box.
- Prices are fetched once per refresh period and shared by all tabs, so many open tabs don't mean many requests.

| Permission (extension) | Why |
|---|---|
| Access to websites | To draw the box on pages |
| Storage | Your settings and the last price |
| Active tab | To show the current site's name in the settings |
| Scripting (Chrome) | To add the box to tabs that were already open when you install or update |
| Alarms | To refresh the price on time |
| Notifications (optional) | Price alerts; asked only when you add your first alert |

---

## Price sources

| Source | Coins | Currencies | Notes |
|---|---|---|---|
| CoinGecko (default) | BTC, XMR | USD, EUR, GBP | |
| Blockchair | BTC, XMR | USD; EUR and GBP converted at European Central Bank rates | Updates at most once a minute (free tier) |
| mempool.space | BTC only | USD, EUR, GBP | Monero prices then come from CoinGecko |

If the chosen source fails, the others are used as backups.

---

## Building from source

Everything here is plain source code. The release files are built from it with the scripts in `execution/`, using only Python 3 (standard library). The builds are tested on Windows. macOS and Linux are supported but not yet tested there (use `python3` instead of `python`); if a build fails, please open an issue.

- **Extension and bookmarklet:** `python execution/build_extension.py` writes the Chrome and Firefox zips and the bookmarklet page to `dist/`. You can also load the `extension/` folder directly in Chrome or Firefox for testing.
- **Android app:** `python execution/build_android.py` needs a JDK and the Android SDK tools; [INSTALLED_TOOLS.md](INSTALLED_TOOLS.md) shows how to install them on each system (no Android Studio or Gradle; an existing Android Studio SDK works too). On the first build it creates your own signing key in `android/signing/` and saves its password in `.env`. Keep both: updates must be signed with the same key.

```
extension/     browser extension (Chrome and Firefox)
bookmarklet/   bookmarklet source
android/       Android app (Java, no libraries)
execution/     build scripts
assets/        Bitcoin logo used to make the icons
```

## Licence

MIT, see [LICENSE](LICENSE).

The Bitcoin logo used for the icons comes from [Wikimedia Commons (Bitcoin.svg)](https://commons.wikimedia.org/wiki/File:Bitcoin.svg). It is not covered by the MIT licence; see that page for its terms.

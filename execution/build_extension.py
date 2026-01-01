"""
build_extension.py — packages Coin Ticker for sharing.

What it does (standard library only, no installs needed):
  1. Makes the toolbar icons in extension/icons/ by scaling down assets/bitcoin-logo.png
     (when the icons are missing, older than the logo, or with --icons).
     Without that file it draws a plain orange fallback icon.
  2. Checks manifest.json is valid and every file it names exists.
  3. Zips extension/ into dist/coin-ticker-<version>-chrome.zip and -firefox.zip,
     each with a manifest trimmed to what that browser uses (no warnings).
  4. Turns bookmarklet/bookmarklet.js into dist/bookmarklet.txt and an install page dist/bookmarklet.html.

Usage:
  python execution/build_extension.py            # build everything
  python execution/build_extension.py --icons    # also redraw the icons
"""

import html
import json
import re
import struct
import sys
import urllib.parse
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXT = ROOT / "extension"
DIST = ROOT / "dist"
BOOKMARKLET_SRC = ROOT / "bookmarklet" / "bookmarklet.js"
ICON_SIZES = (16, 32, 48, 128)
LOGO = ROOT / "assets" / "bitcoin-logo.png"

# Every file in a built zip gets this date instead of its last-saved time on this PC,
# so shared packages don't reveal when (or in which time zone) they were made.
FIXED_DATE = (2026, 1, 1, 0, 0, 0)


def zip_add(z, name, data):
    """Add bytes to a zip under `name`, with the fixed date and compression."""
    info = zipfile.ZipInfo(name, date_time=FIXED_DATE)
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    z.writestr(info, data)


# ---------- icons ----------

def _png(width, height, rgba_rows):
    """Encode rows of RGBA bytes as a PNG file."""
    raw = b"".join(b"\x00" + row for row in rgba_rows)

    def chunk(kind, data):
        body = kind + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    header = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")


def _seg_dist(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
    cx, cy = ax + t * dx, ay + t * dy
    return ((px - cx) ** 2 + (py - cy) ** 2) ** 0.5


def draw_icon(size):
    """Orange disc with a white rising price line. 4x4 supersampling for smooth edges."""
    orange = (247, 147, 26)
    line = [(0.25, 0.64), (0.43, 0.46), (0.56, 0.57), (0.76, 0.34)]
    stroke = 0.085 if size >= 32 else 0.11
    ss = 4
    rows = []
    for y in range(size):
        row = bytearray()
        for x in range(size):
            disc = white = 0
            for sy in range(ss):
                for sx in range(ss):
                    u = (x + (sx + 0.5) / ss) / size
                    v = (y + (sy + 0.5) / ss) / size
                    if (u - 0.5) ** 2 + (v - 0.5) ** 2 <= 0.48 ** 2:
                        disc += 1
                        d = min(_seg_dist(u, v, *line[i], *line[i + 1]) for i in range(len(line) - 1))
                        if d <= stroke / 2:
                            white += 1
            n = ss * ss
            a = disc / n
            if disc == 0:
                row += bytes((0, 0, 0, 0))
                continue
            w = white / disc
            r, g, b = (round(c * (1 - w) + 255 * w) for c in orange)
            row += bytes((r, g, b, round(a * 255)))
        rows.append(bytes(row))
    return _png(size, size, rows)


def read_png_rgba(path):
    """Decode an 8-bit RGBA, non-interlaced PNG (what Wikimedia thumbnails are) into rows of bytes."""
    data = path.read_bytes()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"{path.name} is not a PNG file")
    pos, idat, header = 8, bytearray(), None
    while pos < len(data):
        length = struct.unpack(">I", data[pos:pos + 4])[0]
        kind, body = data[pos + 4:pos + 8], data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if kind == b"IHDR":
            header = struct.unpack(">IIBBBBB", body)
        elif kind == b"IDAT":
            idat += body
        elif kind == b"IEND":
            break
    width, height, depth, color_type, _, _, interlace = header
    if depth != 8 or color_type != 6 or interlace != 0:
        raise ValueError(f"{path.name}: need an 8-bit RGBA non-interlaced PNG "
                         f"(got depth {depth}, colour type {color_type}, interlace {interlace})")
    raw = zlib.decompress(bytes(idat))
    stride, bpp = width * 4, 4
    rows, prev, i = [], bytearray(stride), 0
    for _ in range(height):
        filt = raw[i]
        line = bytearray(raw[i + 1:i + 1 + stride])
        i += 1 + stride
        if filt == 1:
            for x in range(bpp, stride):
                line[x] = (line[x] + line[x - bpp]) & 255
        elif filt == 2:
            for x in range(stride):
                line[x] = (line[x] + prev[x]) & 255
        elif filt == 3:
            for x in range(stride):
                left = line[x - bpp] if x >= bpp else 0
                line[x] = (line[x] + ((left + prev[x]) >> 1)) & 255
        elif filt == 4:
            for x in range(stride):
                a = line[x - bpp] if x >= bpp else 0
                b = prev[x]
                c = prev[x - bpp] if x >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pred = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                line[x] = (line[x] + pred) & 255
        rows.append(line)
        prev = line
    return width, height, rows


def scale_icon(src, size):
    """Area-average downscale with premultiplied alpha, so edges stay clean on any toolbar colour."""
    width, height, rows = src
    sx, sy = width / size, height / size
    out = []
    for ty in range(size):
        y0, y1 = int(ty * sy), max(int(ty * sy) + 1, int((ty + 1) * sy))
        row = bytearray()
        for tx in range(size):
            x0, x1 = int(tx * sx), max(int(tx * sx) + 1, int((tx + 1) * sx))
            r = g = b = a = 0
            n = 0
            for y in range(y0, y1):
                line = rows[y]
                for x in range(x0, x1):
                    k = x * 4
                    alpha = line[k + 3]
                    r += line[k] * alpha
                    g += line[k + 1] * alpha
                    b += line[k + 2] * alpha
                    a += alpha
                    n += 1
            if a == 0:
                row += bytes((0, 0, 0, 0))
            else:
                row += bytes((round(r / a), round(g / a), round(b / a), round(a / n)))
        out.append(bytes(row))
    return _png(size, size, out)


def build_icons(force):
    out = EXT / "icons"
    out.mkdir(exist_ok=True)
    targets = [out / f"icon{s}.png" for s in ICON_SIZES]
    logo_newer = LOGO.exists() and any(not t.exists() or t.stat().st_mtime < LOGO.stat().st_mtime for t in targets)
    if not (force or logo_newer or any(not t.exists() for t in targets)):
        return
    src = read_png_rgba(LOGO) if LOGO.exists() else None
    for s, p in zip(ICON_SIZES, targets):
        p.write_bytes(scale_icon(src, s) if src else draw_icon(s))
        print(f"  made {p.relative_to(ROOT)}" + (" from assets/bitcoin-logo.png" if src else " (fallback drawing)"))


# ---------- checks + zip ----------

def check_manifest():
    manifest = json.loads((EXT / "manifest.json").read_text(encoding="utf-8"))
    named = set()
    named.update(manifest.get("icons", {}).values())
    named.update(manifest.get("action", {}).get("default_icon", {}).values())
    named.add(manifest["action"]["default_popup"])
    if "options_ui" in manifest:
        named.add(manifest["options_ui"]["page"])
    bg =manifest.get("background", {})
    named.update(bg.get("scripts", []))
    if "service_worker" in bg:
        named.add(bg["service_worker"])
    for cs in manifest.get("content_scripts", []):
        named.update(cs.get("js", []))
        named.update(cs.get("css", []))
    missing = sorted(n for n in named if not (EXT / n).exists())
    if missing:
        sys.exit("manifest.json names files that don't exist: " + ", ".join(missing))
    return manifest


def manifest_for(manifest, browser):
    """
    extension/manifest.json lists both background styles so the folder loads in either browser.
    Each browser warns about the key it doesn't use, so the zips get a trimmed copy:
      chrome  -> service worker only, no Firefox settings
      firefox -> background scripts only
    """
    m = json.loads(json.dumps(manifest))
    bg = m.get("background", {})
    if browser == "chrome":
        m["background"] = {"service_worker": bg["service_worker"]}
        m.pop("browser_specific_settings", None)
        # Lets background.js add the box to tabs that were open before install/update.
        # Same "read and change data on websites" warning the content script already causes.
        for pattern in ("http://*/*", "https://*/*"):
            if pattern not in m["host_permissions"]:
                m["host_permissions"].append(pattern)
    else:
        m["background"] = {"scripts": bg["scripts"]}
    return m


def build_zip(manifest, browser):
    DIST.mkdir(exist_ok=True)
    zip_path = DIST / f"coin-ticker-{manifest['version']}-{browser}.zip"
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(EXT.rglob("*")):
            if not f.is_file() or f.name.startswith("."):
                continue
            rel = f.relative_to(EXT).as_posix()
            if rel == "manifest.json":
                zip_add(z, rel, (json.dumps(manifest_for(manifest, browser), indent=2) + "\n").encode("utf-8"))
            else:
                zip_add(z, rel, f.read_bytes())
    print(f"  wrote {zip_path.relative_to(ROOT)} ({zip_path.stat().st_size // 1024 + 1} KB)")
    return zip_path


def remove_old_zips():
    """Older builds used one shared zip name; delete those so nobody installs a stale copy."""
    for old in DIST.glob("coin-ticker-*.zip"):
        if not old.stem.endswith(("-chrome", "-firefox")):
            old.unlink()


# ---------- bookmarklet ----------

# Chrome on Android silently cuts saved bookmark URLs at about 5,000 characters
# (found by testing on a phone). The build fails if the link gets close to that.
BOOKMARKLET_MAX = 4200

# Local names in bookmarklet.js -> short names. Only bare identifiers are renamed,
# never ones after a "." (properties). None of these may be used as an object key.
BOOKMARKLET_RENAMES = {
    "ID": "A", "old": "B", "KEY": "K", "COINS": "C", "CUR": "U", "prefs": "P",
    "savePrefs": "S", "data": "D", "updated": "T", "source": "O", "host": "H",
    "root": "R", "box": "X", "parts": "Y", "onResize": "E", "room": "G",
    "render": "N", "place": "L", "get": "Q", "blockchair": "W", "load": "M",
    "done": "J", "start": "Z", "moved": "V", "timer": "z", "digits": "k",
    "name": "n", "out": "w", "fx": "f", "note": "q",
}


def minify_js(src, renames):
    """Small, dependency-free JS minifier for bookmarklet.js.

    Strips /* */ comments and whitespace, renames the given local names, and writes
    non-ASCII characters in strings as \\u escapes. It relies on the source ending
    every statement with ";" (newlines are removed, so no automatic semicolons) and
    on there being no regex literals or // comments.
    """
    ident = re.compile(r"[A-Za-z0-9_$]")
    out = []
    i, n = 0, len(src)
    pending_space = False
    while i < n:
        ch = src[i]
        if src.startswith("/*", i):
            i = src.index("*/", i + 2) + 2
            pending_space = True
        elif ch in " \t\r\n":
            i += 1
            pending_space = True
        elif ch in "'\"":
            j = i + 1
            while src[j] != ch:
                j += 2 if src[j] == "\\" else 1
            body = "".join(c if ord(c) < 128 else "\\u%04x" % ord(c) for c in src[i + 1:j])
            # 'a' + 'b' -> 'ab' (the source splits long strings over several lines)
            if len(out) >= 2 and out[-1] == "+" and len(out[-2]) > 1 and out[-2][0] == out[-2][-1] == ch:
                out.pop()
                out[-1] = out[-1][:-1] + body + ch
            else:
                out.append(ch + body + ch)
            i = j + 1
            pending_space = False
        else:
            m = re.compile(r"[A-Za-z_$][A-Za-z0-9_$]*").match(src, i)
            tok = m.group(0) if m else ch
            if tok == "}" and out and out[-1] == ";":
                out.pop()                                      # ";}" -> "}" is always valid
            prev = out[-1][-1] if out else ""
            if m and prev != "." and tok in renames:
                tok = renames[tok]
            if pending_space and prev and (
                (ident.match(prev) and ident.match(tok[0])) or (prev in "+-" and tok[0] == prev)
            ):
                out.append(" ")
            out.append(tok)
            i += len(m.group(0)) if m else 1
            pending_space = False
    return "".join(out)


def build_bookmarklet(version):
    src = BOOKMARKLET_SRC.read_text(encoding="utf-8")
    code = minify_js(src, BOOKMARKLET_RENAMES)
    # Encode only what a URL can't hold as-is: space, %, #, ", backslash, control chars.
    link = "javascript:" + urllib.parse.quote(code, safe="(){}[];,.:=+-*/!?&|'_<>$~@^`")
    # Chrome may re-encode ' < > ` when it saves the bookmark, so check that longer form.
    worst = len(link) + 2 * sum(link.count(c) for c in "'<>`")
    if worst > BOOKMARKLET_MAX:
        sys.exit(f"Bookmarklet could grow to {worst} characters when saved; keep it under "
                 f"{BOOKMARKLET_MAX} (Chrome on Android cuts saved bookmarks at about 5,000).")
    (DIST / "bookmarklet.txt").write_text(link, encoding="utf-8")

    page = INSTALL_PAGE.replace("{{LINK}}", html.escape(link, quote=True)) \
                       .replace("{{TEXT}}", html.escape(link)) \
                       .replace("{{VERSION}}", version)
    (DIST / "bookmarklet.html").write_text(page, encoding="utf-8")
    print(f"  wrote dist/bookmarklet.txt ({len(link)} characters, at most {worst} once saved) "
          "and dist/bookmarklet.html")


INSTALL_PAGE = """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Coin Ticker bookmarklet</title>
<style>
:root{--bg:#fff;--fg:#16181d;--muted:#5b6170;--line:#e5e7eb;--card:#f6f7f9;--accent:#f7931a;--warn-bg:#fff4e5;--warn-fg:#7a4300}
@media (prefers-color-scheme:dark){:root{--bg:#16181d;--fg:#f3f4f6;--muted:#a3a9b6;--line:#2a2e36;--card:#1f232a;--warn-bg:#3a2a12;--warn-fg:#ffd9a8}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--fg);font:16px/1.6 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
main{max-width:660px;margin:0 auto;padding:28px 16px 48px}
h1{font-size:26px;margin:0 0 4px;line-height:1.25}
h2{font-size:20px;margin:36px 0 8px;padding-top:16px;border-top:1px solid var(--line)}
h3{font-size:17px;margin:22px 0 6px}
p,li{margin:6px 0}
ol,ul{padding-left:22px}
li+li{margin-top:8px}
.muted{color:var(--muted)}
a{color:var(--accent);text-underline-offset:2px}
.card{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:12px 14px;margin:12px 0}
.warn{background:var(--warn-bg);color:var(--warn-fg);border-radius:10px;padding:12px 14px;margin:12px 0}
nav a{display:inline-block;margin:4px 6px 4px 0;padding:6px 10px;border:1px solid var(--line);border-radius:999px;color:var(--fg);text-decoration:none;font-size:14px}
kbd,code{font:14px ui-monospace,Consolas,monospace;background:var(--card);border:1px solid var(--line);border-radius:4px;padding:0 4px}
a.bm{display:inline-block;padding:10px 16px;border-radius:8px;background:var(--accent);color:#16181d;font-weight:700;text-decoration:none}
textarea{width:100%;height:96px;font:12px ui-monospace,Consolas,monospace;border:1px solid var(--line);border-radius:8px;background:var(--bg);color:var(--fg);padding:8px}
button{font:inherit;font-weight:600;padding:10px 16px;border-radius:8px;border:0;background:var(--accent);color:#16181d;cursor:pointer}
</style></head><body><main>
<h1>Coin Ticker bookmarklet</h1>
<p class="muted">Version {{VERSION}}. Shows the Bitcoin or Monero price on the page you're looking at. Nothing to install.</p>

<p>A bookmarklet is a bookmark that runs a small piece of code instead of opening a website.
You save it once, and then each time you <b>open the bookmark while you're on a website</b>, the price box appears on that website.</p>

<nav><a href="#android">Chrome on Android</a><a href="#computer">Computer</a><a href="#iphone">iPhone / iPad</a><a href="#code-box">The code</a><a href="#help">It doesn't work</a></nav>

<h2 id="android">Chrome on Android</h2>

<h3>Step 1: Copy the code</h3>
<ol>
<li>Open <b>this page on your phone</b> in Chrome. For example, email <code>bookmarklet.html</code> to yourself or save it to Google Drive, then open it from your phone.</li>
<li>Scroll down to <a href="#code-box">the code box</a> and tap <b>Copy code</b>. It's long, about 3,700 characters, which is normal.</li>
</ol>
<div class="card"><b>Shortcut if you use Chrome on a computer too:</b> if you're signed in to Chrome with bookmark sync on, do the <a href="#computer">computer steps</a> instead.
The bookmark then appears on your phone automatically, under <b>Bookmarks &rarr; Mobile bookmarks</b> or <b>Bookmarks bar</b>. Skip to Step 3.</div>

<h3>Step 2: Save it as a bookmark</h3>
<ol>
<li>Stay on this page (any page works). Tap the <b>&#8942;</b> menu at the top right, then the <b>&#9734;</b> star at the top of the menu. This bookmarks the page.</li>
<li>A message appears at the bottom: <b>Bookmarked</b> &middot; <b>Edit</b>. Tap <b>Edit</b>.
<br><span class="muted">Missed it? Tap &#8942; &rarr; <b>Bookmarks</b>, find the bookmark, tap its &#8942; &rarr; <b>Edit</b>.</span></li>
<li>In <b>Name</b>, type <code>Coin Ticker</code>.</li>
<li>Tap the <b>URL</b> field, select everything in it (long-press &rarr; <b>Select all</b>), delete it, then long-press &rarr; <b>Paste</b>.
The URL must now start with <code>javascript:</code></li>
<li>Tap the <b>&larr;</b> back arrow at the top left. Chrome saves the change.</li>
</ol>

<h3>Step 3: Use it on a website</h3>
<ol>
<li>Open any website, for example a news site.</li>
<li>Tap the <b>address bar</b> and type <code>Coin Ticker</code>. Don't press Enter.</li>
<li>In the list of suggestions, tap the one with the <b>&#9734; star</b> named <b>Coin Ticker</b>.</li>
<li>The price box appears on the page after a second.</li>
</ol>
<div class="warn"><b>Important:</b> open it from the <b>address bar</b> as above. Opening it from the <b>Bookmarks</b> screen doesn't work, because Chrome on Android then opens it in a blank tab instead of on the website you were on.</div>

<h3>Using the box</h3>
<ul>
<li><b>Move it:</b> press and drag.</li>
<li><b>Currency:</b> tap the price to switch USD &rarr; EUR &rarr; GBP.</li>
<li><b>Coin:</b> tap <b>&#8644;</b> to switch between Bitcoin and Monero.</li>
<li><b>Close it:</b> tap <b>&times;</b>, or run the bookmarklet again.</li>
<li>It disappears when you go to another page. Run it again there (Step 3).</li>
</ul>

<h2 id="computer">On a computer (Chrome, Edge, Firefox)</h2>
<ol>
<li>Show the bookmarks bar if it's hidden: press <kbd>Ctrl</kbd>+<kbd>Shift</kbd>+<kbd>B</kbd> (<kbd>Cmd</kbd>+<kbd>Shift</kbd>+<kbd>B</kbd> on a Mac).</li>
<li>Drag this button onto the bookmarks bar: <a class="bm" href="{{LINK}}">Coin Ticker</a></li>
<li>On any website, click <b>Coin Ticker</b> in the bookmarks bar. Click it again to remove the box.</li>
</ol>
<p class="muted">On a computer the browser extension is better: it stays on every page and has all the settings.</p>

<h2 id="iphone">iPhone / iPad (Safari or Chrome)</h2>
<ol>
<li>Tap <b>Copy code</b> below.</li>
<li><b>Safari:</b> tap the Share button &rarr; <b>Add Bookmark</b> &rarr; <b>Save</b>. Then open Bookmarks, tap <b>Edit</b>, tap the new bookmark, rename it <code>Coin Ticker</code>, and paste the code into the address field.
<br><b>Chrome:</b> follow the Android Step 2, using &middot;&middot;&middot; &rarr; <b>Add to Bookmarks</b> and then edit it.</li>
<li>To use it: <b>Safari</b>: open a website, open Bookmarks and tap <b>Coin Ticker</b>. <b>Chrome</b>: type <code>Coin Ticker</code> in the address bar and tap the starred suggestion.</li>
</ol>

<h2 id="code-box">The code</h2>
<p>Tap <b>Copy code</b>. Or long-press inside the box &rarr; <b>Select all</b> &rarr; <b>Copy</b>.</p>
<textarea id="code" readonly>{{TEXT}}</textarea>
<p><button id="copy" type="button">Copy code</button> <span id="copied" class="muted"></span></p>

<h2 id="help">It doesn't work</h2>
<ul>
<li><b>Nothing happens on Android:</b> you probably opened it from the Bookmarks screen. Use the address bar instead (Step 3).</li>
<li><b>The suggestion doesn't show when typing:</b> check the bookmark's name is exactly <code>Coin Ticker</code>, or type just <code>coin</code>. Pick the suggestion with the star, not a search suggestion.</li>
<li><b>A web search opens instead:</b> the bookmark's URL doesn't start with <code>javascript:</code>. Edit it and paste the code again (Step 2).</li>
<li><b>Works on some sites but not others:</b> some sites block bookmarklets for security (for example GitHub and banking sites). That's the site's choice and can't be changed.</li>
<li><b>"Could not load price":</b> the site blocks outside connections, or you're offline.</li>
<li><b>Coin or currency resets:</b> the bookmarklet remembers your choices separately on each website.</li>
</ul>
<p class="muted">The browser extension, available for computers and Firefox for Android, doesn't have these limits.</p>

<script>
document.getElementById('copy').addEventListener('click', function () {
  var t = document.getElementById('code');
  var note = document.getElementById('copied');
  function fallback() {
    t.focus(); t.select(); t.setSelectionRange(0, t.value.length);
    var ok = false;
    try { ok = document.execCommand('copy'); } catch (e) {}
    note.textContent = ok ? 'Copied.' : 'Long-press the box, then Select all and Copy.';
  }
  if (navigator.clipboard && window.isSecureContext) {
    navigator.clipboard.writeText(t.value).then(function () { note.textContent = 'Copied.'; }, fallback);
  } else {
    fallback();
  }
});
</script>
</main></body></html>
"""


def main():
    force_icons = "--icons" in sys.argv
    print("Building Coin Ticker")
    build_icons(force_icons)
    manifest = check_manifest()
    version = manifest["version"]
    DIST.mkdir(exist_ok=True)
    remove_old_zips()
    build_zip(manifest, "chrome")
    build_zip(manifest, "firefox")
    build_bookmarklet(version)
    print("Done.")


if __name__ == "__main__":
    main()

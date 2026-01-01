"""
build_android.py — builds the Coin Ticker Android app (android/) into a signed APK.

No Gradle and no libraries: it calls the Android SDK tools directly (aapt2, javac, d8,
zipalign, apksigner). That keeps the app tiny and the build fast and repeatable.
Works on Windows, macOS and Linux. The tools live in an "AndroidBuildTools" folder in your
home folder (see INSTALLED_TOOLS.md); set ANDROID_TOOLS_DIR in .env to use another folder.
If they aren't there, an existing JDK (JAVA_HOME) and Android SDK (ANDROID_HOME or
ANDROID_SDK_ROOT) are used instead.

What it does:
  1. Makes launcher icons in 5 sizes from assets/bitcoin-logo.png (cached in .tmp/android/).
  2. aapt2: compiles resources and links them with AndroidManifest.xml -> base APK + R.java.
  3. javac: compiles android/src against the platform's android.jar.
  4. d8: turns the classes into classes.dex, which goes into the APK.
  5. zipalign + apksigner: signs with the key in android/signing/ (made on the first run;
     its password is saved in .env as ANDROID_KEYSTORE_PASSWORD). Keep both safe: Android only
     installs an update if it is signed with the same key.

Output: dist/coin-ticker-<version>-android.apk (version from extension/manifest.json).

Usage:
  python execution/build_android.py           # build the APK
  python execution/build_android.py --lint    # also run Android lint (API-level and other checks)
"""

import json
import os
import secrets
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_extension import FIXED_DATE, LOGO, draw_icon, read_png_rgba, scale_icon  # noqa: E402  (shared code)

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "android"
DIST = ROOT / "dist"
WORK = ROOT / ".tmp" / "android"
ENV_FILE = ROOT / ".env"
KEYSTORE = APP / "signing" / "coin-ticker.p12"
KEY_ALIAS = "cointicker"
PASSWORD_VAR = "ANDROID_KEYSTORE_PASSWORD"

BUILD_TOOLS = "36.1.0"
PLATFORM = "android-36"
MIN_SDK = 26        # Android 8.0: the overlay window type this app uses
TARGET_SDK = 36

# Launcher icon size in pixels per screen density (48 dp each).
ICON_DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def read_env():
    env = {}
    if ENV_FILE.exists():
        for line in ENV_FILE.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                env[k.strip()] = v.strip()
    return env


WINDOWS = os.name == "nt"
EXE = ".exe" if WINDOWS else ""          # javac.exe on Windows, javac on macOS/Linux
SCRIPT = ".bat" if WINDOWS else ""       # lint.bat on Windows, lint on macOS/Linux


def find_jdk(base):
    """The JDK folder: AndroidBuildTools/jdk (on macOS its Contents/Home), else JAVA_HOME."""
    candidates = [base / "jdk", base / "jdk" / "Contents" / "Home"]
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]))
    for c in candidates:
        if (c / "bin" / f"javac{EXE}").exists():
            return c
    return candidates[0]


def find_sdk(base):
    """The Android SDK folder: AndroidBuildTools/sdk, else ANDROID_HOME / ANDROID_SDK_ROOT."""
    candidates = [base / "sdk"] + [Path(os.environ[v]) for v in ("ANDROID_HOME", "ANDROID_SDK_ROOT") if os.environ.get(v)]
    for c in candidates:
        if (c / "build-tools" / BUILD_TOOLS).exists():
            return c
    return candidates[0]


def tools(env):
    base = Path(env.get("ANDROID_TOOLS_DIR", str(Path.home() / "AndroidBuildTools")))
    jdk, sdk = find_jdk(base), find_sdk(base)
    bt = sdk / "build-tools" / BUILD_TOOLS
    t = {
        "jdk": jdk,
        "javac": jdk / "bin" / f"javac{EXE}",
        "java": jdk / "bin" / f"java{EXE}",
        "keytool": jdk / "bin" / f"keytool{EXE}",
        "aapt2": bt / f"aapt2{EXE}",
        "zipalign": bt / f"zipalign{EXE}",
        "d8": bt / "lib" / "d8.jar",
        "apksigner": bt / "lib" / "apksigner.jar",
        "android_jar": sdk / "platforms" / PLATFORM / "android.jar",
        "sdk": sdk,
    }
    missing = [str(p) for p in t.values() if not p.exists()]
    if missing:
        sys.exit("Android build tools not found:\n  " + "\n  ".join(missing) +
                 "\nInstall them as described in INSTALLED_TOOLS.md.")
    t["lint"] = sdk / "cmdline-tools" / "latest" / "bin" / f"lint{SCRIPT}"   # only needed for --lint
    return t


def run(cmd, env=None):
    """Run a tool; stop the build with its output if it fails."""
    res = subprocess.run([str(c) for c in cmd], capture_output=True, text=True, env=env)
    if res.returncode != 0:
        sys.exit(f"Failed: {Path(str(cmd[0])).name}\n{res.stdout}\n{res.stderr}")
    return res


def version():
    m = json.loads((ROOT / "extension" / "manifest.json").read_text(encoding="utf-8"))
    name = m["version"]
    parts = [int(p) for p in name.split(".")] + [0, 0]
    code = parts[0] * 10000 + parts[1] * 100 + parts[2]   # 1.4.3 -> 10403; must grow with every release
    return name, code


def make_icons():
    """Launcher icons for every density, redrawn only when the logo changes."""
    out = WORK / "res-icons"
    targets = {d: out / f"drawable-{d}" / "ic_launcher.png" for d in ICON_DENSITIES}
    fresh = all(t.exists() and (not LOGO.exists() or t.stat().st_mtime >= LOGO.stat().st_mtime) for t in targets.values())
    if fresh:
        return out
    src = read_png_rgba(LOGO) if LOGO.exists() else None
    for d, size in ICON_DENSITIES.items():
        targets[d].parent.mkdir(parents=True, exist_ok=True)
        targets[d].write_bytes(scale_icon(src, size) if src else draw_icon(size))
    print("  made launcher icons" + (" from assets/bitcoin-logo.png" if src else " (fallback drawing)"))
    return out


def ensure_key(t, env):
    """Signing key: created once, then reused for every build."""
    password = env.get(PASSWORD_VAR)
    if KEYSTORE.exists():
        if not password:
            sys.exit(f"{KEYSTORE.relative_to(ROOT)} exists but {PASSWORD_VAR} is missing from .env.")
        return password
    if password is None:
        password = secrets.token_urlsafe(24)
        with ENV_FILE.open("a", encoding="utf-8") as f:
            f.write(f"\n# Password for android/signing/coin-ticker.p12 (Android app signing key). Keep it with the key.\n"
                    f"{PASSWORD_VAR}={password}\n")
    KEYSTORE.parent.mkdir(parents=True, exist_ok=True)
    run([t["keytool"], "-genkeypair", "-keystore", KEYSTORE, "-storetype", "PKCS12",
         "-alias", KEY_ALIAS, "-keyalg", "RSA", "-keysize", "3072", "-validity", "36500",
         "-dname", "CN=Coin Ticker", "-storepass:env", PASSWORD_VAR, "-keypass:env", PASSWORD_VAR],
        env=dict(os.environ, **{PASSWORD_VAR: password}))
    print(f"  created signing key {KEYSTORE.relative_to(ROOT)} (password saved in .env as {PASSWORD_VAR})")
    return password


def build():
    env = read_env()
    t = tools(env)
    name, code = version()
    print(f"Building Coin Ticker for Android {name} (versionCode {code})")

    if WORK.exists():
        for sub in ("compiled", "gen", "classes", "dex", "apk"):
            shutil.rmtree(WORK / sub, ignore_errors=True)
    for sub in ("compiled", "gen", "classes", "dex", "apk"):
        (WORK / sub).mkdir(parents=True, exist_ok=True)

    # 1-2. resources
    icons = make_icons()
    run([t["aapt2"], "compile", "--dir", APP / "res", "-o", WORK / "compiled" / "res.zip"])
    run([t["aapt2"], "compile", "--dir", icons, "-o", WORK / "compiled" / "icons.zip"])
    base_apk = WORK / "apk" / "base.apk"
    run([t["aapt2"], "link", "-o", base_apk, "-I", t["android_jar"],
         "--manifest", APP / "AndroidManifest.xml", "--java", WORK / "gen",
         "--min-sdk-version", MIN_SDK, "--target-sdk-version", TARGET_SDK,
         "--version-code", code, "--version-name", name,
         WORK / "compiled" / "res.zip", WORK / "compiled" / "icons.zip"])

    # 3. Java -> classes
    sources = sorted((APP / "src").rglob("*.java")) + sorted((WORK / "gen").rglob("*.java"))
    run([t["javac"], "-source", "8", "-target", "8", "-encoding", "UTF-8", "-Xlint:-options",
         "-bootclasspath", t["android_jar"], "-d", WORK / "classes"] + sources)

    # 4. classes -> classes.dex
    classes = sorted((WORK / "classes").rglob("*.class"))
    run([t["java"], "-cp", t["d8"], "com.android.tools.r8.D8", "--release", "--min-api", MIN_SDK,
         "--lib", t["android_jar"], "--output", WORK / "dex"] + classes)
    unsigned = WORK / "apk" / "unsigned.apk"
    shutil.copyfile(base_apk, unsigned)
    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as z:
        # Fixed date (like aapt2's entries), so the APK doesn't record when or in which time zone it was built.
        info = zipfile.ZipInfo("classes.dex", date_time=FIXED_DATE)
        info.compress_type = zipfile.ZIP_DEFLATED
        z.writestr(info, (WORK / "dex" / "classes.dex").read_bytes())

    # 5. align + sign
    aligned = WORK / "apk" / "aligned.apk"
    run([t["zipalign"], "-f", "4", unsigned, aligned])
    password = ensure_key(t, env)
    DIST.mkdir(exist_ok=True)
    out = DIST / f"coin-ticker-{name}-android.apk"
    sign_env = dict(os.environ, **{PASSWORD_VAR: password})
    run([t["java"], "-jar", t["apksigner"], "sign", "--ks", KEYSTORE, "--ks-key-alias", KEY_ALIAS,
         "--ks-pass", f"env:{PASSWORD_VAR}", "--key-pass", f"env:{PASSWORD_VAR}",
         "--out", out, aligned], env=sign_env)
    run([t["java"], "-jar", t["apksigner"], "verify", out])
    idsig = out.with_name(out.name + ".idsig")
    if idsig.exists():
        idsig.unlink()   # only needed for incremental adb installs
    print(f"  wrote {out.relative_to(ROOT)} ({out.stat().st_size // 1024} KB)")
    if "--lint" in sys.argv:
        lint(t)
    print("Done.")


def lint(t):
    """
    Android lint in "directory mode". Its --project XML mode silently skipped the Java sources
    (found by testing with a probe file), so sources, resources and classes are passed as flags.
    The manifest copy gets a <uses-sdk> line, because aapt2 adds minSdk only at link time.
    """
    proj = WORK / "lintproj"
    proj.mkdir(parents=True, exist_ok=True)
    manifest = (APP / "AndroidManifest.xml").read_text(encoding="utf-8").replace(
        "<queries>", f'<uses-sdk android:minSdkVersion="{MIN_SDK}" android:targetSdkVersion="{TARGET_SDK}" />\n    <queries>', 1)
    (proj / "AndroidManifest.xml").write_text(manifest, encoding="utf-8")
    report = WORK / "lint.txt"
    if not t["lint"].exists():
        sys.exit(f"Android lint not found: {t['lint']}\nInstall cmdline-tools as described in INSTALLED_TOOLS.md.")
    env = dict(os.environ, JAVA_HOME=str(t["jdk"]))
    # .bat files need cmd on Windows; on macOS/Linux lint is a shell script that runs directly.
    launcher = ["cmd", "/c", str(t["lint"])] if WINDOWS else [str(t["lint"])]
    # Ignored: version is added by aapt2, OldTargetApi needs SDK updates, text is English only.
    subprocess.run(launcher + ["--sdk-home", str(t["sdk"]), "--jdk-home", str(t["jdk"]),
                    "--compile-sdk-version", PLATFORM.split("-")[1],
                    "--sources", f"{APP / 'src'}{os.pathsep}{WORK / 'gen'}", "--resources", str(APP / "res"),
                    "--classpath", str(WORK / "classes"),
                    "--disable", "MissingVersion,OldTargetApi,GradleDependency,SetTextI18n",
                    "--text", str(report), str(proj)], capture_output=True, text=True, env=env)
    text = report.read_text(encoding="utf-8", errors="replace") if report.exists() else "lint wrote no report"
    print("  lint: " + (text.strip().splitlines() or ["no output"])[-1] + f" (details in {report.relative_to(ROOT)})")
    if " 0 errors" not in " " + text.strip().splitlines()[-1] and "No issues found" not in text:
        sys.exit(text)


if __name__ == "__main__":
    build()

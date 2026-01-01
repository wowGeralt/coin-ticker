# Tools needed to build the Android app

The Android app (`android/`) is built with plain Android SDK tools, without Android Studio or Gradle.
It builds on **Windows, macOS and Linux**. It is tested on Windows; macOS and Linux are supported but not yet tested there, so if the build fails, please open an issue.

`execution/build_android.py` looks for the tools in an `AndroidBuildTools` folder in your home folder
(`%USERPROFILE%\AndroidBuildTools` on Windows, `~/AndroidBuildTools` on macOS and Linux).
To use another folder, set `ANDROID_TOOLS_DIR` in `.env`. Nothing needs to be added to PATH.

**Already have a JDK and the Android SDK** (for example from Android Studio)? You can skip the install below.
The script then uses `JAVA_HOME` and `ANDROID_HOME` (or `ANDROID_SDK_ROOT`), as long as the SDK has
Build-Tools 36.1.0 and Platform 36.

| What | Where (inside `AndroidBuildTools`) | Size | Source |
|---|---|---|---|
| Eclipse Temurin JDK 21 (Java) | `jdk` | about 330 MB | adoptium.net |
| Android SDK command-line tools (`sdkmanager`, `lint`) | `sdk/cmdline-tools/latest` | part of `sdk` | developer.android.com/studio |
| Android SDK Build-Tools 36.1.0 (`aapt2`, `d8`, `zipalign`, `apksigner`) | `sdk/build-tools/36.1.0` | part of `sdk` | via `sdkmanager` |
| Android SDK Platform 36 (`android.jar`) | `sdk/platforms/android-36` | part of `sdk` | via `sdkmanager` |

The command-line tools also unpack about 324 MB into the `.android` folder in your home folder (`bin`, `cli`) on first run.
Total: about 1 GB. Installing the SDK packages means accepting the Android SDK License Agreement.

## Install on Windows

1. Download the Temurin 21 JDK **zip** for Windows x64 from adoptium.net and unzip it so `%USERPROFILE%\AndroidBuildTools\jdk\bin\java.exe` exists.
2. Download "Command line tools only" for Windows from developer.android.com/studio and unzip it so `%USERPROFILE%\AndroidBuildTools\sdk\cmdline-tools\latest\bin\sdkmanager.bat` exists.
3. Run in PowerShell:

```powershell
$t = "$env:USERPROFILE\AndroidBuildTools"; $env:JAVA_HOME = "$t\jdk"; & "$t\sdk\cmdline-tools\latest\bin\sdkmanager.bat" --sdk_root="$t\sdk" "build-tools;36.1.0" "platforms;android-36"
```

## Install on macOS or Linux

1. Download the Temurin 21 JDK **.tar.gz** for your system from adoptium.net (macOS: aarch64 for Apple silicon, x64 for Intel). Unpack it and rename the folder so one of these exists:
   - Linux: `~/AndroidBuildTools/jdk/bin/java`
   - macOS: `~/AndroidBuildTools/jdk/Contents/Home/bin/java`
2. Download "Command line tools only" for your system from developer.android.com/studio and unzip it so `~/AndroidBuildTools/sdk/cmdline-tools/latest/bin/sdkmanager` exists. (The zip contains a `cmdline-tools` folder; rename it to `latest` and put it inside `sdk/cmdline-tools/`.)
3. Run in Terminal:

```sh
t=~/AndroidBuildTools
export JAVA_HOME="$t/jdk"; [ -d "$t/jdk/Contents/Home" ] && export JAVA_HOME="$t/jdk/Contents/Home"
"$t/sdk/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$t/sdk" "build-tools;36.1.0" "platforms;android-36"
```

On macOS, if a tool is blocked as "from an unidentified developer", run `xattr -dr com.apple.quarantine ~/AndroidBuildTools` once.

## Build

```sh
python3 execution/build_android.py          # use "python" on Windows
```

## Remove everything

Windows (PowerShell):

```powershell
Remove-Item -Recurse -Force "$env:USERPROFILE\AndroidBuildTools"
```

```powershell
Remove-Item -Recurse -Force "$env:USERPROFILE\.android\bin", "$env:USERPROFILE\.android\cli"
```

macOS or Linux (Terminal):

```sh
rm -rf ~/AndroidBuildTools ~/.android/bin ~/.android/cli
```

Don't delete the whole `.android` folder if you use adb: it also holds your adb keys.

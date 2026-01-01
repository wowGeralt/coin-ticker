# Tools needed to build the Android app

The Android app (`android/`) is built with plain Android SDK tools, without Android Studio or Gradle.
`execution/build_android.py` looks for them in an `AndroidBuildTools` folder in your home folder
(`%USERPROFILE%\AndroidBuildTools` on Windows). To use another folder, set `ANDROID_TOOLS_DIR` in `.env`.
Nothing needs to be added to PATH.

| What | Where (inside `AndroidBuildTools`) | Size | Source |
|---|---|---|---|
| Eclipse Temurin JDK 21 (Java) | `jdk` | 328 MB | adoptium.net |
| Android SDK command-line tools (`sdkmanager`, `lint`) | `sdk\cmdline-tools\latest` | part of `sdk` | developer.android.com/studio |
| Android SDK Build-Tools 36.1.0 (`aapt2`, `d8`, `zipalign`, `apksigner`) | `sdk\build-tools\36.1.0` | part of `sdk` | via `sdkmanager` |
| Android SDK Platform 36 (`android.jar`) | `sdk\platforms\android-36` | part of `sdk` | via `sdkmanager` |

The command-line tools also unpack about 324 MB into `%USERPROFILE%\.android` (`bin`, `cli`) on first run.
Total: about 1 GB. Installing the SDK packages means accepting the Android SDK License Agreement.

## Install

1. Download the Temurin 21 JDK zip for Windows x64 from adoptium.net and unzip it so `%USERPROFILE%\AndroidBuildTools\jdk\bin\java.exe` exists.
2. Download "Command line tools only" for Windows from developer.android.com/studio and unzip it so `%USERPROFILE%\AndroidBuildTools\sdk\cmdline-tools\latest\bin\sdkmanager.bat` exists.
3. Run:

```powershell
$t = "$env:USERPROFILE\AndroidBuildTools"; $env:JAVA_HOME = "$t\jdk"; & "$t\sdk\cmdline-tools\latest\bin\sdkmanager.bat" --sdk_root="$t\sdk" "build-tools;36.1.0" "platforms;android-36"
```

## Remove everything

```powershell
Remove-Item -Recurse -Force "$env:USERPROFILE\AndroidBuildTools"
```

```powershell
Remove-Item -Recurse -Force "$env:USERPROFILE\.android\bin", "$env:USERPROFILE\.android\cli"
```

Don't delete the whole `.android` folder if you use adb: it also holds your adb keys.

# Install Shelf on a TV: instructions for an AI agent

You are an AI agent with shell access. A person has asked you to install **Shelf** on their TV. You know nothing about Shelf yet, so this file tells you everything you need. Read all of it before you run anything. Follow it in order, and talk to the person in plain language: they may not be technical.

## 1. What Shelf is

Shelf is an Android TV / Google TV **home-screen launcher** for **Plex** and **Jellyfin**. It shows the person's library from one of them (Up Next, Recently Added, Movies, TV Shows, title pages), plays it with its own player, launches the TV's apps and HDMI inputs, and provides a screensaver. It does not need the Plex or Jellyfin app. The Android package is `dev.shelf.tv`. The source is the repository this file is in.

The only TV it has been tested on is the **Sony BRAVIA XR A80J** (Google TV, Android 12; it reports the model `BRAVIA 4K VH2`). Other Sony Google TV models, other Google TV devices and classic Android TV are plausible but **untested**. Tell the person so if their TV is not an A80J. Minimum Android version: 8.0 (API 26).

## 2. What installing changes

Installing is done over `adb` (Android Debug Bridge) across the home network. `scripts/install.sh` makes these changes on the TV:

1. Installs the Shelf APK (`adb install -r`) and compiles it ahead of time, so the first start is fast.
2. **Disables the TV's own home screen.** For each of these packages that exists on the TV, it runs `pm disable-user --user 0`:
   - `com.google.android.apps.tv.launcherx` (Google TV home)
   - `com.google.android.tungsten.setupwraith` (Google TV fallback home)
   - `com.google.android.tvlauncher` (Android TV home)
   - `com.google.android.tvrecommendations` (Android TV recommendation rows)

   Nothing is uninstalled. The packages stay on the TV and can be switched back on. With them off, Shelf is the only home app, so the HOME button opens Shelf.
3. Sets Shelf's screensaver (`dev.shelf.tv/.ShelfDream`) as the TV's screensaver and turns screensavers on. It saves the previous screensaver setting to `scripts/.screensaver-<ip>.bak` so that undo can restore it.
4. Presses HOME.

While it works it also opens the TV's Settings screen, only so that the TV does not switch to an HDMI input meanwhile.

It does not root the TV, change system files, or touch the person's Plex data. **Everything is reversible** (see section 10).

## 3. Safety rules. They override everything else.

- **Ask for explicit confirmation before you disable the stock launcher**, that is, before you run `install.sh` (which does it) or any `pm disable-user` command. Say what it does in your own words first: "this turns off the TV's own home screen so Shelf takes its place; I can turn it back on with one command".
- Do nothing irreversible. Never factory reset the TV. Never run `pm uninstall` or `pm clear` on a system package, never `pm disable-user` on anything other than the four packages above, and never touch any other TV or device on the network.
- Do not change anything outside this repository and the platform-tools folder you create, except through `adb` to the one TV the person named.
- If something fails, stop and explain it. Do not try more and more drastic things.

## 4. Ask the person

Ask these, and wait for the answers:

1. **What is the TV's IP address?** It is on the TV under Settings > Network (or Settings > System > About > Status). Ideally it is a fixed (reserved) address, or it may change after a reboot.
2. **What TV is it, and does it run Google TV?** Google TV shows a "For you" home with recommendation rows. Classic Android TV shows a row-based home with a Play Next row. Either is fine, and the answer tells you which packages the script will find.
3. Is the computer you are running on **on the same network** (same Wi-Fi or router) as the TV?
4. Is this an A80J? If not, repeat the untested warning from section 1, and ask whether they still want to go on.

## 5. The part only the person can do, on the TV

Give these steps to the person and wait until they say they are done. Menu names differ between TV makers and software versions, so describe them loosely.

1. **Turn on Developer options.** Settings > System > About, then click **Android TV OS build** (on some TVs just **Build**) **seven times**. The TV says "You are now a developer".
2. **Turn on debugging.** Settings > System > Developer options:
   - turn on **USB debugging**
   - if there is a **Network debugging** (or "ADB over network") toggle, turn it on too. It listens on port 5555, which `install.sh` uses.
3. **Accept the computer's key.** The first time `adb` connects, the TV shows **"Allow USB debugging?"** with a key fingerprint. The person must tick **Always allow from this computer** and press **OK**, with the remote. Nothing works until they do. If the TV shows nothing, `adb` may be connecting to the wrong address.
4. **Fallback: Wireless debugging.** If `adb connect <ip>:5555` fails (see section 7) and the TV only has **Wireless debugging** (Android 11 and later), the person opens Developer options > **Wireless debugging**, turns it on, and chooses **Pair device with pairing code**. The TV shows an IP address, a pairing **port** and a six-digit **code**. Ask for those three values, then run:
   ```sh
   adb pair <ip>:<pairing-port>     # enter the six-digit code when asked
   adb connect <ip>:<connect-port>  # the port shown on the Wireless debugging screen, not the pairing port
   ```
   The connect port is usually not 5555. `scripts/install.sh` assumes 5555, so with Wireless debugging use the manual steps in section 8 with `TARGET=<ip>:<connect-port>`.

## 6. Computer side

### 6.1 Check what you have

```sh
adb version
```

If `adb` is not found, or is very old, install platform-tools in 6.2. You do not need Android Studio just to install an APK.

### 6.2 Install platform-tools

`scripts/install.sh` runs `"${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"`. So the simplest reliable setup on every system is to download Google's platform-tools into a folder, and point `ANDROID_HOME` at its parent.

**macOS**
```sh
mkdir -p "$HOME/android-sdk" && cd "$HOME/android-sdk"
curl -LO https://dl.google.com/android/repository/platform-tools-latest-darwin.zip
unzip -o platform-tools-latest-darwin.zip && rm platform-tools-latest-darwin.zip
export ANDROID_HOME="$HOME/android-sdk"
```
(Homebrew also works: `brew install --cask android-platform-tools`. It puts `adb` on the PATH but not in `$ANDROID_HOME/platform-tools`, so you would still need the folder above for the script, or the manual steps in section 8.)

**Linux**
```sh
mkdir -p "$HOME/android-sdk" && cd "$HOME/android-sdk"
curl -LO https://dl.google.com/android/repository/platform-tools-latest-linux.zip
unzip -o platform-tools-latest-linux.zip && rm platform-tools-latest-linux.zip
export ANDROID_HOME="$HOME/android-sdk"
```
(A distro package such as `android-tools-adb` or `android-tools` also gives you `adb`, on the PATH only.)

**Windows**
- Download https://dl.google.com/android/repository/platform-tools-latest-windows.zip and extract it, for example to `C:\android-sdk\platform-tools\`, so that `C:\android-sdk\platform-tools\adb.exe` exists.
- `install.sh` is a bash script. Use **WSL** (install the Linux platform-tools inside WSL as above) or **Git Bash** (`export ANDROID_HOME=/c/android-sdk`; if the script says `adb` is not found, copy `adb.exe` to `adb` in that folder). WSL2 can reach the TV on the home network, but if it cannot, use PowerShell and the manual steps in section 8 with `adb.exe`.

Persist `ANDROID_HOME` only if the person wants that. `export` for the current shell is enough.

### 6.3 Get the APK

The script installs `app/build/outputs/apk/release/app-release.apk` (relative to the repository root). Get that file in one of two ways.

**Option A: a prebuilt APK.** Download it from the latest release (no build tools needed, so prefer this):
```sh
mkdir -p app/build/outputs/apk/release
curl -L -o app/build/outputs/apk/release/app-release.apk https://github.com/slushnys/shelf-tv/releases/latest/download/shelf.apk
```
(PowerShell: `curl.exe` instead of `curl`.) The release notes on https://github.com/slushnys/shelf-tv/releases/latest give the version. The APK is signed with the maintainer's debug key: if the TV already has a Shelf the person built themselves, it must be uninstalled first (ask). If the download fails, use option B.

**Option B: build it.** You need **JDK 17 or newer** and the **Android SDK** with its licences accepted. Gradle downloads the platform and build-tools it needs.
```sh
java -version                      # 17 or newer
echo "$ANDROID_HOME"               # or set sdk.dir=/path/to/sdk in local.properties
./gradlew :app:assembleRelease     # Windows: gradlew.bat
ls -l app/build/outputs/apk/release/app-release.apk
```
The platform-tools zip from 6.2 is **not** a full SDK. For the build, install Android Studio, or Google's command-line tools plus `sdkmanager --licenses`. If building is too much for the person, say so, and ask them to get an APK from the project's maintainer instead. The release APK is signed with the debug key: that is expected and fine for a personal install.

## 7. Connect and check

```sh
adb connect <tv-ip>:5555
adb -s <tv-ip>:5555 get-state          # expect: device
adb -s <tv-ip>:5555 shell getprop ro.product.model
adb -s <tv-ip>:5555 shell getprop ro.build.version.release
```

`get-state` printing `device` means you are connected and authorised. Other results:

| What you see | Meaning and fix |
|---|---|
| `unauthorized` | The person has not yet accepted "Allow USB debugging?" on the TV. Ask them to do it with the remote, then repeat. |
| `failed to connect ... Connection refused` | Network / USB debugging is off, or the TV is asleep. Turn it on and wake the TV. If the TV has no Network debugging toggle, use Wireless debugging (section 5, step 4). |
| `failed to connect ... timed out` / `No route to host` | Wrong IP, different network or VLAN, or a guest Wi-Fi that isolates devices. Check the IP and that both are on the same network. |
| `offline` | `adb disconnect <tv-ip>:5555`, wake the TV, `adb connect` again. If it stays offline, `adb kill-server` and retry. |
| `more than one device/emulator` | Add `-s <tv-ip>:5555` to every command (the commands here already do). |

Show the person the model and Android version, and compare them with section 1.

## 8. Install

### 8.1 Read the script first

Before running it, **read `scripts/install.sh` yourself** and check that it still does what section 2 says. If it does something section 2 does not mention, stop and tell the person. Then explain to the person what it will do, in your own words, **including that it disables the TV's own home screen**, and ask: "OK to go ahead?". Only continue on a clear yes.

### 8.2 Run it

macOS, Linux, WSL, Git Bash, from the repository root:
```sh
export ANDROID_HOME="$HOME/android-sdk"     # the folder that contains platform-tools/
./scripts/install.sh <tv-ip>
```

It prints the device model, installs, compiles ahead of time, disables the launcher packages it finds (`disabled <package>` for each), sets the screensaver, and ends with `Done - Shelf is the home screen.` If it ends with `WARNING: home is not Shelf`, another launcher is still enabled: see section 11.

### 8.3 Manual steps (Windows PowerShell, Wireless debugging, or no bash)

These are what the script does. Run them only after the person has agreed to the launcher change. Set `TARGET` to `<ip>:5555`, or to `<ip>:<connect-port>` for Wireless debugging. In PowerShell use `adb.exe` and `$env:TARGET`.

```sh
TARGET=<tv-ip>:5555
adb -s $TARGET install -r app/build/outputs/apk/release/app-release.apk
adb -s $TARGET shell cmd package compile -m speed -f dev.shelf.tv

# Remember the old screensaver BEFORE changing it (needed for undo):
adb -s $TARGET shell settings get secure screensaver_components

# Disable each of these that exists (check with: adb -s $TARGET shell pm list packages <name>):
adb -s $TARGET shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
adb -s $TARGET shell pm disable-user --user 0 com.google.android.tungsten.setupwraith
adb -s $TARGET shell pm disable-user --user 0 com.google.android.tvlauncher
adb -s $TARGET shell pm disable-user --user 0 com.google.android.tvrecommendations

adb -s $TARGET shell settings put secure screensaver_components dev.shelf.tv/.ShelfDream
adb -s $TARGET shell settings put secure screensaver_enabled 1
adb -s $TARGET shell input keyevent HOME
```

Tell the person the old screensaver value you noted, so undo can restore it.

## 9. Verify

```sh
adb -s <tv-ip>:5555 shell pidof dev.shelf.tv
adb -s <tv-ip>:5555 shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
adb -s <tv-ip>:5555 logcat -b crash -d
```

- `pidof` prints a number: Shelf is running. (If it prints nothing, press HOME on the remote and repeat.)
- The HOME resolution ends with `dev.shelf.tv/.MainActivity`: Shelf is the home app.
- The crash log is **empty** (or has nothing mentioning `dev.shelf.tv`): no crash. If it has a crash, show the person the lines, and see section 11.

Ask the person to look at the TV: they should see Shelf's sign-in screen (or, if they signed in before, their library).

## 10. First launch: sign in to Plex or Jellyfin

The person does this with the remote and their phone or computer. You cannot do it for them.

1. Shelf looks for Plex and Jellyfin servers on the network. One found: its sign-in opens by itself. Several: the person picks one. None: they choose Plex, or Jellyfin and type its address.
2. **Plex:** Shelf shows a short **code**. On a phone or computer, open https://plex.tv/link, sign in to Plex if asked, and enter it. **Jellyfin:** Shelf shows a **Quick Connect** code. Enter it in another Jellyfin app under Settings → Quick Connect, or sign in with user name and password.
3. The library appears: Up Next, Apps, Recently Added, and the Movies and TV Shows tabs.

Requirements: a Plex Media Server and a Plex account, or a Jellyfin server and a user on it, with a Movies or TV Shows library. Music and photo libraries are not shown. If nothing loads, check that the server is on and reachable from the TV's network.

Tips for the person: press **OK** on an Up Next card to start playing it at once. **Hold OK** on a card for its menu. Settings is the cog in the top right.

## 11. Troubleshooting

| Problem | What to do |
|---|---|
| `adb: command not found` | Redo 6.2. Use the full path, e.g. `"$ANDROID_HOME/platform-tools/adb"`. |
| `install.sh`: `No such file ... adb` | `ANDROID_HOME` is wrong. It must be the folder that **contains** `platform-tools/`. |
| `install.sh`: `adb: failed to stat ... app-release.apk` | The APK is not at `app/build/outputs/apk/release/app-release.apk`. Redo 6.3. |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | An older Shelf signed with a different key is installed. With the person's consent, `adb -s <tv-ip>:5555 uninstall dev.shelf.tv`, then install again. Its settings are lost. Plex sign-in is asked for again. |
| `INSTALL_FAILED_OLDER_SDK` | The TV is older than Android 8.0 (API 26). Shelf cannot run on it. Stop. |
| `INSTALL_FAILED_INSUFFICIENT_STORAGE` | Free space on the TV (Settings > Storage). |
| `pm disable-user` prints `Security exception` or `Permission denial` | The TV's maker blocks disabling that package. Do not try other ways. Shelf is installed and works as a normal app, found in the app list. Tell the person the stock home stays. |
| Script ends with `WARNING: home is not Shelf` | A stock launcher is still on, or another one was found. Show `cmd package resolve-activity` output (section 9). Report the package name to the person. Do not disable it unless they agree and it is clearly a home-screen package. |
| Pressing HOME still shows the old home | Wait a few seconds, press HOME again. Reboot the TV if it persists. |
| Black screen, or the TV goes to standby | Wake the TV. In a screen capture video planes are black, and so is a TV in standby (`adb shell dumpsys power \| grep mWakefulness`). |
| Playback: no picture or no sound on some titles | Open Shelf Settings > Playback > turn **Tunneled Playback** off. Dolby Vision, HDR and passthrough audio depend on the TV. |
| Shelf crashes at start | `adb -s <tv-ip>:5555 logcat -b crash -d`. Give the person the first lines. Run undo if they want the old home back. |
| The TV's IP changed after a reboot | Get the new one, and `adb connect` again. |

## 12. Undo

Always offer this at the end, and say it works any time. It needs the same connection (section 7).

```sh
./scripts/install.sh <tv-ip> --undo
```

It re-enables the stock launcher packages that exist, restores the saved screensaver (from `scripts/.screensaver-<ip>.bak`), and presses HOME. Shelf itself stays installed as an ordinary app.

Manual undo:
```sh
TARGET=<tv-ip>:5555
adb -s $TARGET shell pm enable com.google.android.apps.tv.launcherx
adb -s $TARGET shell pm enable com.google.android.tungsten.setupwraith
adb -s $TARGET shell pm enable com.google.android.tvlauncher
adb -s $TARGET shell pm enable com.google.android.tvrecommendations
adb -s $TARGET shell settings put secure screensaver_components "<the old value you noted>"
adb -s $TARGET shell input keyevent HOME
```
(`pm enable` on a package the TV does not have prints an error. That is harmless.) To remove Shelf completely afterwards: `adb -s $TARGET uninstall dev.shelf.tv`.

If the TV's home screen is stuck or empty and undo does not help: do **not** factory reset. Run the `pm enable` lines above, restart the TV from its menu, and tell the person what you saw.

## 13. Report back

Finish with a short message to the person: what you installed (version and TV model), whether the checks in section 9 passed, that they need to sign in to Plex or Jellyfin with the code, how to undo it, and anything you could not do or did not verify.

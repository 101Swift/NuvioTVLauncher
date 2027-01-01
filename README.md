# Home Launcher

A small home screen for the Fire TV Stick 4K Plus (Fire OS 8). One large main tile, Nuvio One by
default, five pinned apps, an All apps page, and a button back to Amazon's own home screen.

The whole app is six Kotlin files in `app/src/main/java/io/github/swift101/home/`.

It makes one network connection, and only during setup: to the stick's own ADB at `127.0.0.1`
(see `SelfSetup.kt`). Nothing leaves the device. Android requires the INTERNET permission even for
that, so the manifest asks for it.

## How the Home button works

Fire OS ignores a "default home app" choice and does not pass the Home key to apps. So the app
includes a small accessibility service, `HomeService`, that is told which window is in front.
When Amazon's home screen appears (Home button, startup, an app closing), it opens this launcher
on top. A black cover hides the moment in between.

The service cannot read the screen (`canRetrieveWindowContent` is false) and does not see remote
key presses.

Safety nets in `HomeService`:

- Fire TV Settings are never covered.
- **Fire TV home** in the launcher pauses the redirect until the launcher is opened again.
- If it redirects more than six times in fifteen seconds, it stops for two minutes.
- The black cover removes itself after two seconds and never takes key presses.

## Install without a computer

1. On the stick: Settings, My Fire TV, About, press Select on the device name seven times.
   Then Settings, My Fire TV, Developer options: turn **ADB debugging** on, and under
   **Install unknown apps** allow the app you will install from (Downloader, for example).
2. Install Nuvio One and `home-launcher.apk`.
3. Open Home Launcher and choose **Set up**. When the TV asks "Allow USB debugging?", tick
   "Always allow" and choose OK.
4. Turn ADB debugging off again.

The app connects to the stick's own ADB and gives itself the one permission it needs
(`WRITE_SECURE_SETTINGS`), the same thing the PC commands below do.

## Install from a PC

You need `adb` (Android platform tools) on the PC, and the stick on the same network.

1. On the stick: Settings, My Fire TV, About, press Select on the device name seven times.
   Then Settings, My Fire TV, Developer options, turn **ADB debugging** on.
2. Find the stick's IP address: Settings, My Fire TV, About, Network.
3. On the PC:

   ```
   adb connect <stick ip>:5555
   adb install -r home-launcher.apk
   adb shell pm grant io.github.swift101.home android.permission.WRITE_SECURE_SETTINGS
   adb shell am start -n io.github.swift101.home/.HomeActivity
   ```

   Accept the "Allow USB debugging" prompt on the TV after the first command.
4. The launcher opens and switches its Home button service on by itself. The bottom right corner
   shows **Home button: on** within a couple of seconds.
5. Turn ADB debugging off again.

The permission in step 3 lets the app switch its own service back on after a restart or an update.
Without it the Home button stops working whenever Fire OS switches the service off.

## Using it

- **OK** opens a tile.
- **Menu**, or holding OK, shows a tile's options: make it the main tile, move it, remove it.
- **All apps** lists everything installed. Menu on an app pins it or makes it the main tile.
- Menu on the main tile switches **Open on startup** on or off. When on, the stick goes straight
  into the main app after it starts, without showing this launcher first.
- Menu on the main tile also switches **Home button opens this screen**. It is off by default:
  the app then only acts at startup, and Home goes to Amazon's home screen as usual.
- **Fire TV home** opens Amazon's home screen and leaves the Home button alone until you open
  Home Launcher again from the apps row.

## If something goes wrong

- Watch what the service decides: `adb logcat -s HomeSvc HomeGuard`
- Switch the redirect off without uninstalling:

  ```
  adb shell pm revoke io.github.swift101.home android.permission.WRITE_SECURE_SETTINGS
  adb shell am force-stop io.github.swift101.home
  ```

  A force stop makes Fire OS switch the service off, and without the permission the app cannot
  switch it back on. Grant the permission again to bring it back.
- Remove it completely: `adb uninstall io.github.swift101.home`, or uninstall it from
  Settings, Applications, Manage Installed Applications. The Home button goes back to Amazon.

## Build

```
export HOME_KEYSTORE=/path/to/key.p12
export HOME_KEY_PASSWORD=...
gradle :app:assembleRelease
```

The GitHub workflow in `.github/workflows/build.yml` does the same with the repository secrets
`LIVETV_KEYSTORE_BASE64` and `LIVETV_KEY_PASSWORD`.

## Tested on

Fire TV Stick 4K (model AFTKM), Fire OS 8.1.8.6, on 28 December 2026: install, the service
switching itself on, Home button redirect, Fire TV Settings left uncovered, the Fire TV home pause,
All apps and tile options.

On this version the home screen is `com.amazon.tv.launcher/.ui.HomeActivity_vNext` and Settings is
`com.amazon.tv.launcher/.ui.MainSettingsActivity`.

Not yet tested: behaviour after a restart, and opening the main app on startup.

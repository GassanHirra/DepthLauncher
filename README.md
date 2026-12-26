# DepthLauncher

A calm home screen for Google TV and Android TV. The large clock stands *behind* the subject of your wallpaper: a castle, a mountain or a bowl of fruit covers part of the digits.

![The clock moves behind a castle](docs/depth/effect.gif)

It works with photos and with paintings:

| | |
|---|---|
| ![Lighthouse](docs/depth/lighthouse.jpg) | ![Snowy red mountains at sunrise](docs/depth/flatirons.jpg) |
| ![Painting of a lioness](docs/depth/lioness.jpg) | ![Painting of a stack of wheat](docs/depth/wheat.jpg) |
| ![Painting of a bowl of fruit](docs/depth/fruit.jpg) | ![Castle](docs/depth/castle.jpg) |

<sub>Drawn on a computer with the app's own model and clock rules. Pictures by Diliff, Gordon Leggett, Tyler Cipriani, Pierre Andrieu, Claude Monet and Juan de Zurbarán: see [the credits](WALLPAPER-CREDITS.md#pictures-on-the-github-page).</sub>

And the whole home screen, on a TV:

![Home screen](docs/home.png)

<sub>Photo: Stromboli by Carsten Steger, [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/).</sub>

The TV works out the depth effect itself, once per photo. No photo leaves the TV. Not every photo suits it: those where the time would be hard to read keep a plain clock.

## Features

**Home**
- Centred clock with the depth effect, and a soft light around it while a new photo is analysed (six styles)
- Dock with the apps you choose, a recent row, folders and hidden apps
- A Continue watching row with the shows your video apps share
- Give any app your own name and picture, or uninstall it, by holding OK
- Three layouts, tile styles, focus colours, light and dark themes
- After a while everything fades and leaves only the photo and the clock

**Wallpapers**
- Built-in nature photos, your own photos, public domain paintings, or online wallpapers
- Can keep to photos that suit the depth effect, and shows them all with the effect so you can exclude or remove any

**Everyday**
- Your phone as a remote: scan the QR code, nothing to install on the phone
- Weather, now playing, inputs with your own names, PIN lock for apps
- Press Back twice for the screensaver, and open an app when the TV starts
- Sleep timer, automatic screen off, and paused videos keep the TV awake
- Encrypted settings sync between TVs, using a code you enter on each one
- Checks for updates from Settings

![Settings](docs/settings.png)

## Install

You need Android 11 or newer and a TV that runs 32-bit ARM apps, which most Google TVs do. DepthLauncher has been tested on one Android 14 TV.

1. Download `DepthLauncher.apk` from [Releases](../../releases).
2. On the TV, turn on Developer options and network (ADB) debugging.
3. On a computer with [adb](https://developer.android.com/tools/releases/platform-tools), in this folder:

```bash
APK=~/Downloads/DepthLauncher.apk ./install.sh 192.168.1.50 --home
```

Use your TV's own address. If the Home button still opens the TV's own launcher, add `--only` to turn that one off. To turn it back on:

```bash
./install.sh 192.168.1.50 --undo
```

Do this **before** you uninstall DepthLauncher, or the TV may have no home screen.

## Settings

Hold OK on the gear button on the home screen. Hold OK on an app to move it, hide it or add it to the dock.

### Optional permissions

DepthLauncher works without these. Each one adds a feature:

| Feature | What it needs |
|---|---|
| Phone remote | Accessibility › DepthLauncher: phone remote |
| One-press Force stop | Accessibility › DepthLauncher: Force stop |
| Continue watching | TV listings: asked on the TV when you turn it on |
| Now playing, paused videos keep the TV awake | Notification access |
| Sleep timer | Device admin, limited to turning the screen off |
| Install updates | Install unknown apps › DepthLauncher |
| Tell a player from its app's menus | `adb shell appops set io.github.gassanhirra.depthlauncher GET_USAGE_STATS allow` |
| Turn the TV off after a time | `adb shell pm grant io.github.gassanhirra.depthlauncher android.permission.WRITE_SECURE_SETTINGS` |

Some TVs stop apps from starting in the background. If paused videos don't keep the TV awake, try:

```bash
adb shell appops set io.github.gassanhirra.depthlauncher AUTO_START allow
```

## Updates

Settings › System › **Check for updates** looks at this repository's newest release. It only checks when you press it. The TV asks before installing, and only accepts an update signed with the same key.

## Privacy

There is no account, no ads and no tracking. DepthLauncher goes online only for the features listed in [THIRD-PARTY.md](THIRD-PARTY.md). The phone remote and TV sync stay on your home network. The remote's page uses plain HTTP behind a secret link, so use it only on a network you trust.

## Build

You need JDK 17 and the Android SDK with `platforms;android-34` and `build-tools;34.0.0`.

```bash
ANDROID_HOME=~/Android/Sdk ./build.sh
```

There is no Gradle. In a fork, change `github_repo` in `res/values/config.xml` so that updates come from your repository. To publish an update, raise `versionCode` and `versionName` in `AndroidManifest.xml`, build it with your release key, and attach the APK to a release tagged with the version, such as `v1.1.0`.

## Credits

DepthLauncher started from a launcher by Mihir Gupta, published under the MIT licence. It is under the same [licence](LICENSE). Other parts are listed in [THIRD-PARTY.md](THIRD-PARTY.md) and [WALLPAPER-CREDITS.md](WALLPAPER-CREDITS.md).

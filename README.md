<div align="center">

<img src="docs/ipod/icon.png" alt="iPod 1G app icon" width="160" />

# iPod 1G for YouTube Music

**A first-generation iPod for Android, with your YouTube Music account as the music library.**

Click wheel, Chicago font, 160×128 grey LCD, backlight, clicker — and every song on YouTube Music.

<img src="docs/ipod/hero.png" alt="Main menu, Now Playing, Now Playing with the backlight on" width="100%" />

</div>

> [!NOTE]
> A fan project built on [Metrolist](https://github.com/MetrolistGroup/Metrolist). Not affiliated with, endorsed by or connected to Apple Inc. or Google. "iPod" is a trademark of Apple Inc.
>
> As with Metrolist itself, using a third-party client for YouTube Music may violate YouTube's Terms of Service. You use it at your own risk.

## Download

Grab the APK from [Releases](https://github.com/Marker284/ipod1g/releases/latest). It is a debug-signed build (package `com.metrolist.music.debug`), so it installs next to a regular Metrolist. Open **iPod** from the launcher and sign in under *Settings → YouTube Account*.

## What it is

The app adds an **iPod** launcher icon next to Metrolist. It opens a full-screen recreation of the 2001 iPod, driven by a touch click wheel. Underneath, Metrolist does the YouTube Music work: sign-in, library sync, stream extraction, caching and playback.

## Screenshots

| Main menu | Playlists | Playlist |
| :---: | :---: | :---: |
| <img src="docs/ipod/screens/main.png" width="260" /> | <img src="docs/ipod/screens/playlists.png" width="260" /> | <img src="docs/ipod/screens/playlist.png" width="260" /> |
| **Browse** | **Artists** | **Songs** |
| <img src="docs/ipod/screens/browse.png" width="260" /> | <img src="docs/ipod/screens/artists.png" width="260" /> | <img src="docs/ipod/screens/songs.png" width="260" /> |
| **Now Playing** | **Volume** | **Scrubbing** |
| <img src="docs/ipod/screens/now-playing.png" width="260" /> | <img src="docs/ipod/screens/volume.png" width="260" /> | <img src="docs/ipod/screens/scrub.png" width="260" /> |
| **Backlight** | **Settings** | **Cast** |
| <img src="docs/ipod/screens/backlight.png" width="260" /> | <img src="docs/ipod/screens/settings.png" width="260" /> | <img src="docs/ipod/screens/cast.png" width="260" /> |
| **About** | **Clock** | |
| <img src="docs/ipod/screens/about.png" width="260" /> | <img src="docs/ipod/screens/clock.png" width="260" /> | |

The screenshots use a built-in demo library (see [Development](#development)).

## Features

### The iPod

- **Menus of firmware 1.x:** Playlists, Browse (Artists, Albums, Songs), Extras, Settings, About, plus Now Playing once something is loaded. Pages slide in and out like the original.
- **Click wheel:** drag around the ring to scroll, tap the four buttons around it, press the centre to select. Hold ⏮ / ⏭ to scan through a song. Hold **menu** to toggle the backlight, as on the 1G.
- **Now Playing:** "N of M", title, artist and album. A grey progress bar with elapsed and remaining time. Turn the wheel for volume (the bar slides over, speakers at both ends). Press the centre for the scrub diamond.
- **Status bar:** play/pause glyph, a four-cell battery that animates with a lightning bolt while charging, and a cast glyph while playing on another device.
- **Pixel-exact rendering:** everything on the LCD sits on the panel's own pixel grid. Text uses the Chicago typeface and icons are drawn as pixel sprites. The glass has an LED backlight with the warm side-lit spots.
- **Clicker and haptics:** a synthesized piezo tick on every wheel step (can be turned off). Crisp haptic primitives on phones that support them, in four strengths.

### YouTube Music

- **Your library:** synced playlists (including Liked Music), artists, albums and songs from your account. Sign in from *Settings → YouTube Account*, which opens Metrolist's own login and settings.
- **Playback** is Metrolist's: background playback, the media notification and audio caching.

### Cast

*Cast* in the main menu lists everything on the network:

- **YouTube receivers** (TVs, and anything that YouTube Music's "cast to TV" finds). These are discovered over DIAL/SSDP and controlled with the YouTube Lounge protocol. The current queue is handed over from the same position. The wheel, buttons and Now Playing then control and show the receiver.
- **Google Cast, DLNA, Sonos and FCast** devices, through Metrolist's cast support.
- **This iPod** brings playback back to the phone.

### Settings

Shuffle, Repeat, Backlight Timer (Off, 1, 2, 3, 5 seconds, Always On), Clicker, **Screen Size** (Classic, Large, X-Large, Huge), **Haptics** (Off, Light, Medium, Strong), Sync Library, YouTube Account and Reset All Settings.

## How faithful is it?

The layout was checked against two references:

- Apple's [iPod (Original) User's Guide](https://cdsassets.apple.com/live/6GJYWVAV/user/ma518_ipod_originaluserguide.pdf) (August 2002). It has the real 1.x screens: menu tree, the Now Playing layout, the mid-grey progress fill of the 2-bit panel, the battery icon and the charging animation, and *hold Menu for backlight*.
- Apple's own web recreation of the first iPod on the Apple Music 404 page. It gives the colours of the LCD, ink and backlight, and the proportions of the screen.

Long titles are truncated with an ellipsis rather than scrolled, as on the 1G. Genres and Composers are left out of Browse because YouTube Music has no such metadata.

## Font

The LCD uses [Chicago Kare](https://github.com/KingDuane/Chicago-Kare) by Duane King (MIT), a pixel-faithful reproduction of Susan Kare's bitmap Chicago. Chicago never had Cyrillic, so this fork adds **64 Cyrillic letters plus Ё and №**. They are drawn pixel by pixel on the same 9-pixel cap height and 2-pixel stems, and letters that match Latin ones reuse the original glyphs. The script that builds the font is in [`scripts/ipod-font`](scripts/ipod-font).

## Building

Requirements are the same as Metrolist: **JDK 25** and the **Android SDK** (platform 37.1, build-tools 36). Clone with submodules:

```sh
git clone --recurse-submodules https://github.com/Marker284/ipod1g
cd ipod1g
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :androidApp:installDebug
```

The first build compiles all of Metrolist and takes a while. After that, changes to the iPod code rebuild in about a minute.

The iPod code lives in [`androidApp/src/main/kotlin/com/metrolist/android/ipod`](androidApp/src/main/kotlin/com/metrolist/android/ipod):

| File | Does |
| --- | --- |
| `IpodActivity.kt` | The device: case, LCD host, redraw scheduling |
| `IpodLcd.kt` | Renders the screen: menus, Now Playing, status bar, pixel sprites |
| `IpodController.kt` | Menu tree, wheel and button handling, settings |
| `ClickWheel.kt` | The touch click wheel |
| `LoungeCast.kt` | DIAL discovery and YouTube Lounge sender |
| `IpodHaptics.kt`, `IpodClicker.kt` | Haptics and the clicker sound |
| `IpodDemo.kt` | Demo library for screenshots |

## Development

Debug builds accept a few intent extras, used to take the screenshots above without touching a real library:

```sh
A=com.metrolist.music.debug/com.metrolist.android.ipod.IpodActivity
adb shell am start -n $A --ez demo true --es nav "0,1" --ei hl 2   # demo library, open Playlists → item 1, highlight row 2
adb shell am start -n $A --es np volume                            # Now Playing in volume mode (progress | volume | scrub)
adb shell am start -n $A --ez light true                           # toggle the backlight
```

## Credits and license

- [Metrolist](https://github.com/MetrolistGroup/Metrolist) and its contributors: the whole YouTube Music client this is built on. Its original README is kept in [`docs/METROLIST_README.md`](docs/METROLIST_README.md).
- [Chicago Kare](https://github.com/KingDuane/Chicago-Kare) by Duane King, MIT; [license](scripts/ipod-font/LICENSE-ChicagoKare).
- The original iPod design and Chicago typeface by Apple and Susan Kare.

Like Metrolist, this project is licensed under the **GNU General Public License v3.0**; see [LICENSE](LICENSE).

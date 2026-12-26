# JCIPTV

An IPTV player for Fire TV, Android TV, Android phones and Windows. Works with Xtream Codes logins and M3U playlists. It comes with no channels of its own, no ads and no tracking.

**[Get the newest version](https://github.com/youtoolapp/jciptv/releases/latest)**: `JCIPTV.apk` for Android and Fire TV, `JCIPTV-Setup.exe` for Windows. From 1.1.0 on, JCIPTV finds newer versions by itself and installs them when you say so.

## Put it on a Fire Stick

1. Install **Downloader** from the Amazon Appstore.
2. In Settings > My Fire TV > Developer options > Install unknown apps, turn on Downloader. If Developer options is missing, open About and press OK on the device name seven times.
3. In Downloader, open `github.com/youtoolapp/jciptv/releases/latest/download/JCIPTV.apk` and choose Install.
4. The first time JCIPTV updates itself, the Fire Stick asks you to allow JCIPTV under Install unknown apps too.

On an Android phone, open the APK file and allow the install when asked.

Needs Android 7 or newer. Fire Sticks on Fire OS 5 are too old; those on Vega OS can't run Android apps.

## Show only what you understand

The first time, choose **English only** or pick your own countries. The same screen is in Tidy, under Countries and languages. The choice covers channels, movies and series, and is applied again whenever the playlist updates. Multi-language titles and anything without a language label are kept.

## Find a match

Matches looks through your provider's guide for a team or competition and lists each game once, with every channel showing it. Follow a team and its games appear on Home. Reminders arrive as notifications on phones. On TVs and Windows they show while JCIPTV is open.

## Same setup on every device

Sign in on each device. On the one you've tidied, choose Settings > Copy to other devices. On the others, choose Copy from another device and type the code. They need to be on the same Wi-Fi. It never sends your login.

## One screen at a time

Before playing, JCIPTV asks your provider whether another device is already using your last screen, and warns you. You can turn this off in Settings.

## Use it on Windows

Run `JCIPTV-Setup.exe`. It installs for your Windows account only, so no administrator password is needed. To update, run a newer one over the top: your login and settings stay. Uninstalling asks whether to keep them.

The app isn't signed with a paid certificate, so Windows may warn the first time: choose More info, then Run anyway.

Right-click a channel for its options. While watching: F or a double-click for full screen, Esc to go back, Space to pause, up and down to change channel, left for the channel list.

## When your provider says no

If something was already playing, JCIPTV keeps reconnecting by itself for over two minutes. Settings > Playback record shows what happened.

Some providers accept only some VPN addresses. JCIPTV then says so and names the location that worked last. Reconnect Surfshark there, or try another location. Also check that nothing else is playing on your account.

## Build it

    ./gradlew :shared:desktopTest :androidApp:assembleRelease

Needs JDK 21 and the Android SDK (its folder goes in `local.properties`). On Windows add `-PshortBuild=C:/some/short/folder`.

Without a `keystore.properties` of your own (`file` and `password`, with a key named `jciptv`), the build is signed with a debug key.

**Keep the key file and `keystore.properties` somewhere safe and private.** An update installs over the old app only if it is signed with the same key, and JCIPTV only accepts updates that key has signed.

To release: raise `jciptv.version` in `gradle.properties`, build both apps, make `update.json` with `scripts/Release.java`, and attach it with `JCIPTV.apk` and `JCIPTV-Setup.exe` to a release tagged `v` and the version.

For Windows, put the contents of VideoLAN's `vlc-3.0.24-win64` zip (`libvlc.dll`, `libvlccore.dll`, `plugins`, `COPYING.txt`) in `desktopApp/vlc/windows-x64/vlc`, then:

    ./gradlew :desktopApp:test :desktopApp:createDistributable

The installer is made with Inno Setup 6; the command is at the top of `installer/jciptv.iss`. Raise the version there each time, and never change its id.

`node scripts/mock-server.mjs` runs a pretend provider for testing (login demo / demo).

## Layout

- `shared`: the library, playlist reading, search and all the screens
- `androidApp`: what is specific to Android, including video playback and VPN detection
- `desktopApp`: the same for Windows, using VLC for video

## Licences

JCIPTV is free software under the GNU General Public License, version 3: see `LICENSE`.

The FFmpeg sound decoder (`org.jellyfin.media3:media3-ffmpeg-decoder`) is GPL-3, and so is vlcj, which the Windows app uses to run VLC (itself LGPL and GPL). The fonts, Bricolage Grotesque and Figtree, use the SIL Open Font License.

# CheatCheck

Checks players' devices for Minecraft cheats when they join your server, with their agreement.

| Folder | What it is |
|---|---|
| `plugin` | Paper plugin, 1.20 or newer. It also runs the staff website and Discord alerts |
| `desktop` | Windows app |
| `android` | Android app, Android 7 or newer |
| `launcher` | Small Windows starter that packs the app into one `.exe` and uses the Java Minecraft installed |
| `core` | The scanner and cheat list, shared by both apps |

## Setup

### 1. Install the plugin

1. Ask your Minecraft host for one extra port, the same way as for the casino plugin.
2. Put the jar in `plugins` and restart.
3. In `plugins/CheatCheck/config.yml`, set `port`, `address` (like `play.example.com:8164`) and `discord-webhook`.
4. Type `/cheatcheck reload`, then `/cheatcheck panel` to get your login link for the website.

The browser shows a warning the first time, because the plugin makes its own certificate. That is expected.
The apps remember that certificate, so do not delete `certificate.p12`, or every player has to link again.

#### Networks with a lobby

Install CheatCheck on the lobby only. In `velocity.toml`, `try` should list just the lobby, or a player the lobby
turns away is sent to the next server instead. The app can still link for 30 minutes after a player leaves the lobby.

### 2. Build the apps

Open Actions, Build, Run workflow, and download the results. 

The apps read the server address from `core/resources/relay.txt` on the `main` branch each time a device links.
After changing your IP or port, edit that file. New links use it straight away, and nobody has to reinstall.

### 3. What a player does

1. Opens the app, ticks the box and taps **Link**. This is needed once.
2. Joins the server. The app finds them by itself, because both use the same internet connection.
3. On Windows, keeps the app in a permanent folder before linking, because it starts itself from there.
4. On Android, allows Downloads and adds the launcher folder (Zalith, Pojav).

If two unlinked players share one connection, or the app uses a VPN the game does not, the app asks for a code instead.
`/cheatcheck` shows it. A player who was linked to the wrong device types `/cheatcheck unlink`.

With Velocity, turn on player information forwarding. Without it the plugin sees Velocity's address for everyone
and nobody links by themselves.

## Letting players in without the app

`require-app: false` lets them join and tells staff. `require-app: true` blocks them until they link the app.
iPhone and console players can always join, because no app exists for them. To also require the app from Bedrock
players on Android and Windows, set `require-app-for-bedrock: true`. That needs Floodgate on the Paper server.

Java players on an iPhone launcher look like any other Java player, so add them to `exempt-players`.

## Reading results

- **Cheat found**: the cheat's own ID, package name or fingerprint was in the file.
- **Needs a look**: only a file name, folder or debatable mod matched. This can be innocent.

Look at each case before you ban. "Allow" in the panel hides a finding you have accepted.

## Limits

- A player can delete a cheat before joining, use another device, or fake the app's report. Keep a server-side anticheat too.
- Injected cheats that leave no files, and new or private clients, are not found until you add a rule.
- Android hides launcher data from other apps. Zalith's mods are only checked if the player adds the folder.
- Scans are automatic: within about 20 seconds of joining, and every 10 minutes while the PC or the phone's screen is on.
- Android shows a permanent notification while checks are on. Some phones (Xiaomi, Huawei, Oppo and others) close
  background apps. Players there should set CheatCheck's battery setting to "Unrestricted". If the phone still closes it,
  a backup check runs every 15 minutes at best.
- On an offline-mode server, names can be faked. Use a login plugin.
- The apps are not signed by a known publisher, so Windows and Android warn when installing.
  Each GitHub build of the Android app has a new signing key, so players must uninstall the old one before updating.
- Google Play rarely accepts the "all files" permission. Share the APK yourself.

## Privacy

Reports hold only suspicious file or app names, the general place, the file count and the device type.
Records are deleted 90 days after a player was last seen, and staff can delete one at any time.
Tell players about the checks in your rules. Some countries need a parent's consent for children's data.

# CheatCheck

Checks players' devices for Minecraft cheats when they join your server, with their agreement.

| Folder | What it is |
|---|---|
| `panel` | Staff website and Discord alerts |
| `plugin` | Paper plugin, 1.20 or newer |
| `desktop` | Windows app |
| `android` | Android app, Android 7 or newer |
| `launcher` | Small Windows starter that packs the app into one `.exe` and uses the Java Minecraft installed |
| `core` | The scanner and cheat list, shared by both apps |

## Setup

### 1. Run the panel

It needs any host with Node 18 or newer and an `https://` address. The apps refuse plain `http://`.
Copy the whole project there, then start it with these settings:

```
PLUGIN_KEY=<long random secret>  ADMIN_PASSWORD=<another long secret>
DISCORD_WEBHOOK=<webhook link of your staff channel>
TRUST_PROXY=1   # only when it runs behind a proxy such as Caddy or your host's own
node panel/server.js
```

It listens on `PORT` (8080 if unset) and saves to `panel/data.json`. If your host wipes files on restart,
set `DATA_FILE` to a path on permanent storage.

Never put the webhook link or the secrets in the apps or in GitHub files.

#### Free option: Render

Open `https://render.com/deploy?repo=https://github.com/Ftwhh/CheatCheck`, sign in, and enter a staff password
(12 characters or more) and your Discord webhook. `render.yaml` sets the rest. Copy `PLUGIN_KEY` from the service's
Environment page into the plugin config.

The free plan erases saved data whenever it restarts. Linked devices keep working and scan again by themselves, but
results, "Allow" choices, custom rules and staff unlinks are lost. Put rules you want to keep in
`core/resources/signatures.txt`. To unlink every device for good, change `PLUGIN_KEY`.

### 2. Build the apps and plugin

1. Put the contents of this folder at the top level of a GitHub repository, including the hidden `.github` folder.
2. In the repository, open Settings, Secrets and variables, Actions, Variables. Add `RELAY_URL` with your panel address.
3. Open Actions, Build, Run workflow. When it finishes, download the three results at the bottom of the run.

### 3. Install the plugin

Put the jar in `plugins`, restart, then edit `plugins/CheatCheck/config.yml` and run `/cheatcheck`.
Staff need the `cheatcheck.alerts` permission to see alerts in chat (ops have it).

### 4. What a player does

1. Joins the server and gets a code.
2. Opens the app, agrees, and enters the code. This is needed once.
3. On Windows, keeps the app in a permanent folder before linking, because it starts itself from there.
4. On Android, allows Downloads and adds the launcher folder (Zalith, Pojav).

## Letting players in without the app

`require-app: false` lets them join and tells staff. `require-app: true` blocks them until they link the app.
Bedrock players are let in either way unless you also set `require-app-for-bedrock: true`, because iPhones and consoles
cannot run the app.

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

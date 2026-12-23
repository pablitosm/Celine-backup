<p align="center"><img src="docs/banner.png" alt="Celine-backup. Go back to the world you had"></p>

<p align="center">
<a href="https://github.com/pablitosm/Celine-backup/releases/latest"><b>Download</b></a> ·
<a href="#install">Install</a> ·
<a href="#commands">Commands</a> ·
<a href="#settings">Settings</a> ·
<a href="#going-back">Going back</a> ·
<a href="#from-the-web">From the web</a> ·
<a href="#build-it">Build it</a>
</p>

**Backups of your Minecraft world, by themselves and whenever you ask.** Celine-backup is a Fabric mod for
servers. It works while people play, and going back to a backup is a single command. Your players install nothing.

> **Making a backup never stops the server.** Only going back to one restarts it.

## What it does

- **Backs up by itself**, every hour or as often as you like, and skips it when nobody has played.
- **Shows how it goes** in a bar at the top of the screen, like the one of a boss.
- **Keeps them where you choose**: another folder, another disk.
- **Cleans up after itself**: you decide how many stay, for how many days, or how much room they take.
- **Copies what you want**: leave out a dimension, or the files another mod can make again.
- **Checks every file** when going back, and never shows a backup that was cut halfway as a good one.
- **Never throws your world away**: when you go back, the one you had stays next to it.
- **Speaks your language**: English, Spanish, Portuguese, French or German.

## Install

You need a Fabric server for Minecraft 26.4.1 and Java 25. You do not need Fabric API.

1. [Download the mod](https://github.com/pablitosm/Celine-backup/releases/latest), put it in the `mods` folder and restart the server.
2. Choose where to keep the backups, better on another disk:

   ```
   /backup set folder E:/backups
   ```

That is all. It makes a backup every hour if somebody has played, and keeps the last 10.

Each backup is a zip with the whole world, so with those settings you need room for about 10 worlds. If there is
not enough, it makes no backup and says so in `/backup`.

## Commands

For operators and the console.

| | |
|---|---|
| `/backup` | What it is doing, when the next one is and what went wrong |
| `/backup start [note]` | Make a backup now. The note goes in its name |
| `/backup list` | The backups. In the chat, each one has its buttons |
| `/backup cancel` | Stop the backup, or stop going back while the server is still open |

These need the highest operator level (4):

| | |
|---|---|
| `/backup restore <backup>` | Go back to a backup |
| `/backup delete <backup>` | Delete a backup |
| `/backup set folder <path>` | Where they are kept. Those already made stay where they are |
| `/backup set interval <minutes>` | How often. With 0, only when you ask |
| `/backup set keep <n>`, `days <n>`, `gb <n>` | How many automatic ones stay, for how long, and how much room they take. With 0, no limit |
| `/backup set dimension <true\|false> <dimension>` | Copy a dimension or leave it out |
| `/backup set onlyifplayed <true\|false>` | Skip the backup if nobody has played |
| `/backup set language <en\|es\|pt\|fr\|de>` | What the mod speaks. English unless you change it |
| `/backup set bar <everyone\|operators\|nobody>` | Who sees the progress bar |
| `/backup set minfree <GB>` | How much of the disk is always left free |
| `/backup web` | A link to [manage the backups from the browser](#from-the-web) |
| `/backup web off` | Turn the web off |
| `/backup reload` | Read the settings file again |

## Settings

The commands write in `config/celine-backup.json`, and you can edit it too:

```json
{
  "language": "en",
  "intervalMinutes": 60,
  "onlyIfPlayed": true,
  "keep": 10,
  "maxDays": 0,
  "maxGB": 0,
  "folder": "backups",
  "minFreeGB": 5,
  "exclude": [],
  "compression": 1,
  "progressBar": "everyone",
  "startAgain": true,
  "dimensions": {
    "minecraft:overworld": true,
    "minecraft:the_end": true,
    "minecraft:the_nether": true
  }
}
```

| | |
|---|---|
| `language` | `en`, `es`, `pt`, `fr` or `de` |
| `intervalMinutes` | 0, or from 5 to 43200 (30 days) |
| `folder` | A full path, or one inside the server's folder. On Windows, write it with `/`. Each server needs its own |
| `exclude` | Files and folders of the world to leave out, such as `["data/map"]` |
| `compression` | From 0 to 9. The map is already compressed: more than 1 is slow and saves little |
| `progressBar` | Who sees the bar at the top of the screen: `everyone`, `operators` or `nobody` |
| `startAgain` | Whether the mod starts the server after going back. Only on Windows |

**The limits only delete automatic backups, and never the newest one.** Those you make by hand stay until you delete them.

Players and the data of the world are always copied, and so is any dimension that is not in the list.

If the file has a mistake, the mod says so, leaves it as it is, and makes no automatic backups until you fix it.

## Going back

```
/backup restore 2026-12-23_045900_manual_before-the-wither.zip
```

1. The mod opens the backup and checks it while people keep playing. It needs room for another world.
2. It tells the players, and 30 seconds later the server closes. The bar counts them down. Until then, `/backup cancel` stops it.
3. The backup takes the place of the world as the server starts.

On Windows the mod starts the server again by itself. If you opened it with a `.bat`, it opens that same `.bat`. On
Linux, start it yourself or let the panel of your host do it.

The world you had stays as `world-before-<date>`: delete it when you no longer need it. Anything that was not in the
backup, like a dimension you left out, stays as it is now.

**You do not need the mod to use a backup.** The `world` folder inside each zip is a normal world, without whatever you left out.

## From the web

Type `/backup web` and open the link. There is nothing to install or sign up for, and no port to open.

![The page of the backups: how often, how many, which dimensions, where they are kept, and the list](docs/panel.png)

<sub>Everything in this picture is made up.</sub>

- Each link works once, for 10 minutes, and keeps that browser in for 7 days. It only opens the backups of your server.
- **It is off until you use the command.** From then on your server tells `celine.hinata.es` the list of its backups, their
  notes, the settings and the path of the folder. The backups themselves never leave your machine.
- Whoever is in can do what `/backup` does, also delete a backup or go back to one, and nothing else.
- `/backup web off` stops it and forgets the key. The key is in `config/celine-backup-web.json`: do not share that file, nor
  copy it to another server.

### With your own Celine

If you run [Celine](https://github.com/pablitosm/Celine) yourself, the backups are also in its panel. They are two
separate mods, and each works without the other. Celine-backup connects by itself with the file that Celine already
uses, `config/celine-panel.json`:

```json
{"address": "127.0.0.1:8092", "key": "<what is in server.key, in the data folder of Celine>"}
```

Without that file, and without `/backup web`, it connects to nothing. Through this mod, the web can only use `/backup`.

## Build it

```sh
# a Fabric server that has been started once, and the bin folder of a JDK 25
sh build.sh <server folder> <jdk bin folder>      # out/celine-backup-0.1.4.jar

# the whole thing in a real server. It DELETES the world of that folder: never use it with yours
node test/server.mjs <test server folder> <java> out/celine-backup-0.1.4.jar
node test/bar.mjs <test server folder> <java> out/celine-backup-0.1.4.jar
```

It is plain Java with two small mixins and no dependencies. To add a language, copy a file of `res/celine-backup/words`
and put its code in `Words.java`: the build tells you if a text is missing.

---

<sub>[MIT License](LICENSE). Fonts Departure Mono and Hanken Grotesk (OFL). Celine-backup is not an official Minecraft product, and is not approved by or associated with Mojang or Microsoft.</sub>

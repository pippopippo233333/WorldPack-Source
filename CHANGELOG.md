# Changelog

## 0.5.4 - important fixes for deleting and importing

**Important fixes. Please update, especially if you run a server.**

**Files that could be lost or changed**

- On a Windows server, deleting a world written in another way, such as "WORLD", could delete the running
  world "world".
- Deleting a server world that had a linked folder inside (a Windows junction) also deleted the files the
  link points at. Now only the link goes.
- A modpack that brings its own version of a mod file changed that file in your other instances too.
- Two packs whose names differ only in special letters replaced each other. That includes accents, and
  names in scripts such as Chinese or Japanese.
- A modpack could write files outside the folders it may change, such as `options.txt`. It could not get
  outside the instance.

**Mods wrongly called impossible**

- WorldPack said some mods can't run on your NeoForge or Forge version when the loader does start them.
  Create: Ballast in Create+ was one. If you turned it off because of that, you can turn it back on.

**Importing**

- An import that broke off could leave half a mod file or half a world behind.
- A damaged pack file could crash the game.
- After an import, your own client-side mods were said to be kept in the pack but were not saved in it.

This version also has automatic tests for switching mods, fixing joins, importing and deleting.

## 0.5.4TC-2 - safer importing and deleting

- Fixed: on a Windows server, deleting a world as "WORLD" could delete the running world "world".
- Fixed: deleting a world with a linked folder inside (a Windows junction) also deleted the files the
  link points at. Now only the link goes.
- Fixed: a modpack's own files could be written outside the folders a modpack may change, but still
  inside the instance, with a path such as `config/../options.txt`.
- Fixed: a modpack that brings its own version of a mod file changed that file in your other instances too.
- Fixed: two packs whose names differ only in special letters, such as "Caffe" with two different
  accents, replaced each other.
- Fixed: an import that broke off could leave half a mod file or half a world behind, and a damaged
  file could crash the game.
- Fixed: "Kept your own client-side mods" was shown after an import, but they were not saved in the pack.
- For developers: automatic tests for importing packs and for everything that deletes files.

## 0.5.4TC-1 - no false alarm about loader versions, automatic tests

- Fixed: WorldPack said some mods can't run on your NeoForge or Forge version when the loader does
  start them. Create: Ballast in Create+ was one: it can stay on, with no other version installed.
- For developers: `gradlew build` now runs automatic tests of switching mods, fixing joins and loader
  versions.

## 0.5.3 - start your packs from the desktop

**The WorldPack window (Windows)**

- **Desktop icon**, at the top right of the pack list, puts a WorldPack icon on your desktop. It opens
  a window with the packs of all your WorldPack instances, Forge and NeoForge together.
- The last pack you played is on top: press Enter or **Play**. You can also search, or double-click any
  other pack.
- WorldPack starts Modrinth App minimized to log in, opens Minecraft in the pack, then closes the app.
  A launcher that was already open stays open, and a setting in the window always keeps it open.
- A pack's settings can also make an icon for just that pack.

**CurseForge instances**

- CurseForge instances with this version of WorldPack are in the window too. Modrinth App logs in for
  them, so nothing has to be changed in CurseForge. This needs a Modrinth instance with WorldPack.
- The first time, Minecraft asks before it restarts into that instance, and may download up to 1 GB.
- Without Modrinth App, CurseForge has to start the game itself. That needs its own Minecraft login
  and launch method, and hasn't been tested yet.

**Good to know**

- You still need Modrinth App or CurseForge installed and logged in. WorldPack never asks for your
  password and doesn't read your login from the launcher's files.
- Start each Modrinth instance once from the app after updating, so WorldPack can open it later.

## 0.5.3TC-5

- Fixed: an instance its own launcher never started with WorldPack asked "Restart into it" every time
  instead of only the first.

## 0.5.3TC-4 - CurseForge packs, logged in through Modrinth App

- The WorldPack window also lists CurseForge instances that have this version of WorldPack. Modrinth
  App logs in for them, so CurseForge needs no setting changed. Without a Modrinth instance,
  CurseForge starts them itself.
- An instance without packs is listed as "Open as it is".
- Fixed: going to another instance within a minute of starting could make its icon open the wrong one.

## 0.5.3TC-3 - the WorldPack window

- The **WorldPack** desktop icon now opens a window with the packs of all your instances, Forge and
  NeoForge together. The last pack you played is on top; press Enter or **Play** to start it.
- Search by typing, move with the arrow keys, double-click a pack to start it.
- A setting at the bottom keeps the launcher open after logging in.

## 0.5.3TC-2 - one icon for your last pack

- **Desktop icon** at the top right of the pack list makes a single **WorldPack** icon. It opens the
  pack you loaded last, in any instance started from its launcher at least once.
- Icon names keep characters such as `+` and accented letters.

## 0.5.3TC-1 - desktop icons (Windows, prototype)

- **Desktop icon** in a pack's settings puts that pack on your desktop. The icon starts your launcher
  in the background to log in, opens Minecraft in the pack, then closes the launcher. A launcher that
  was already open stays open.
- Works with Modrinth App. CurseForge needs its own Minecraft login and launch method switched on.

## 0.5.2 - Forge and NeoForge together, shared mods, clean-up

**Forge and NeoForge together**

- The pack list now shows packs from all your WorldPack instances, for both Forge 1.20.1 and NeoForge
  1.21.1. Open one and Minecraft restarts into it, still logged in.
- No instance for the other loader? WorldPack can set one up. The first time, it downloads up to 1 GB.
- Each instance keeps its own worlds, settings, resource packs and shaders.

**Shared mods**

- Instances of the same loader share their mod files, so the same file isn't stored twice. An instance
  on another drive keeps its own copies.
- The new **Shared mods** screen adds mods from your other instances without downloading them again.

**Clean up mods**

- See every mod file, its size and what needs it. You get a warning before removing one that's still
  needed.
- **Delete now** frees the space at once. **Keep 30 days** lets you put the files back from **Removed
  mods**.

**Servers**

- Each pack can run on its own NeoForge or Forge version. If the server doesn't come up on the new
  version, WorldPack goes back to the old one. This needs the WorldPack startup agent and doesn't work
  with every host.
- Clean up mods also works on servers, in the menu or with `/worldpack cleanup`.
- Searching Modrinth from a server no longer lists mods marked as not working on servers.

**Fixes**

- Fabric mods are now on only in packs that use Sinytra Connector.
- A pack that crashed a server could turn itself on again at a later start.
- A cancelled server switch could still happen at the next start.
- The server's chest menu could lose its Back button.

**Other**

- WorldPack has a new logo in the mod list.
- Each extra loader version takes about 33 MB less space.

## 0.5.2TC-11 - no client-only mods in a server's search

- Searching Modrinth from a server no longer lists mods that only work in a player's own game, such
  as Sodium.

## 0.5.2TC-10 - delete mods now, or keep them for 30 days

- Clean up mods now asks what to do with the files: **Delete now** frees the space at once, **Keep 30
  days** takes them out of the mods folder and lets you put them back. Each file has its own 30 days,
  counted from the day you removed it, and is then deleted by itself. The recycle bin is no longer used.
- New **Removed mods** screen: how many days each file has left, put back, delete now, open the folder.
- The same on servers, in the menu and with `/worldpack cleanup keep`, `delete`, `removed` and `restore`.

## 0.5.2TC-9 - loader versions and clean-up on servers

- **A server's packs can each run on their own NeoForge or Forge version.** Auto keeps the version
  your host starts while a pack's mods accept it. When they do not, the switch installs one they
  accept, and the server restarts on it. `/worldpack loader`, or a pack's Server settings in the menu.
- **It goes back by itself.** If the server does not come up on the new version, the next starts
  bring back the old version, mods and world. It needs the startup agent, and on hosts that always
  start their own version WorldPack says so and changes nothing.
- **Clean up mods on servers**: `/worldpack cleanup`, or Clean up mods in the menu. Mods no pack
  needs move to a folder, from where they can be put back or deleted for good.
- Fixed: after a pack crashed a server and its mods were put back, the start after that could turn
  the crashing pack on again.
- Fixed: cancelling a switch that was waiting for a restart could still make it at the next start.
- Fixed: in the chest menu, a pack's mod list had no way back when it had many buttons.

## 0.5.2TC-8 - Fabric mods only where they work

- Fixed: Fabric mods were on in every pack, so packs without Sinytra Connector started with a
  "is a Fabric mod and cannot be loaded" warning. They are now on only in packs that use Connector.

## 0.5.2TC-7 - one shared mods folder

- **Your instances share their mod files.** Each file is kept once in `WorldPack/mods`, and every
  instance has a link to it, which takes no extra space. Forge and NeoForge files are kept apart.
  Deleting an instance takes nothing from the others.
- **New: Shared mods**, in a pack's Get mods screen: mods from your other instances, added to the
  pack with what they need and without a download. A download of a file you already have is instant.
- **Clean up mods shows each file once.** It counts as unneeded only when no pack of any instance
  uses it.
- An instance on another drive keeps its own files.

## 0.5.2TC-6 - every instance in one list

- **The packs of all your WorldPack instances are in the pack list**, a row for each instance, of
  either loader. Opening one restarts into that instance with that pack.
- **Clean up mods can look further**: in this instance, all NeoForge ones, all Forge ones, or all of
  them. Each instance's files are judged by its own packs, and the confirmation names the instances.
  Another instance without any packs is left out.
- An instance that is open already is not opened a second time.

## 0.5.2TC-5 - clean up mods

- **New: Clean up mods**, at the top left of the pack list. It shows every mod file with its size and
  what needs it, the unneeded ones first. One button removes all the unneeded ones.
- Removing a mod something needs gives a warning first, with the packs and mods that need it.
- Files go to the recycle bin, and nothing is removed by itself.
- A loader version takes about 33 MB less: its installer and log are deleted after use, and
  Minecraft's own file is no longer stored twice. Installers kept by older versions are deleted at
  the next start.

## 0.5.2TC-4 - both loaders' packs in one list

- **New: the packs of your other loader show in the pack list**, in a row of their own. Opening one
  restarts straight into it, with its mods, configs, memory and loader version.
- **New: instances find each other.** The NeoForge button in Forge now opens the NeoForge instance you
  played last, instead of an empty game, and the other way round. Each instance adds itself to a
  shared list when the launcher starts it, so it usually starts with nothing to download. With
  several instances, the button's screen lets you choose.
- The separate game of TC-3 is still there, for when you have no instance of the other loader.
- The other game keeps the loader version it last ran on, instead of getting the newest.
- Changing account between two switches no longer starts the other game with the old name.
- Editing the other loader's packs from here is not possible yet: open them for that.

## 0.5.2TC-3 - restart into the other loader (prototype)

- **New: a NeoForge button in Forge, and a Forge button in NeoForge**, at the top right of the pack
  list. Minecraft closes and opens again as the other version, still logged in. The same button there
  brings you back.
- The other game has its own folder inside this instance, `worldpack-games`, so its mods, packs and
  worlds never mix with these. Language, volume, keys and video settings are copied the first time.
- The first time it downloads that Minecraft, its Java and the loader from Mojang and the loader's
  server, up to 1 GB, each file checked. Files the launcher already has are reused.
- The login token is never written to disk.
- Known limit: WorldPack for the other loader comes from Modrinth in the same version, so in a test
  build it has to be put in that folder's `mods` by hand.

## 0.5.2TC-2 - the logo shows different mods

- The logo is one block made of three modpacks: nature, machines and magic. The backpack of TC-1
  looked like a backpack mod.

## 0.5.2TC-1 - a logo in the mod list

- WorldPack has a picture in the game's Mods list and in its own mod editor: the grass block backpack
  that is also its icon on Modrinth.
- Requests to Modrinth name the public source repo, WorldPack-Source, instead of the old one.

## 0.5.1 - joining a server gets the server's version of a mod

- **Fixed: a mod copied from another instance could be the wrong version.** For a server on Farmer's
  Delight 1.3.4 it copied 1.2.9, then said the mod was still missing, every time. It now copies only
  the server's version, and downloads otherwise. Another version is copied only when no site has the
  mod.
- **Fixed on Forge: a mod both sides have, at different versions, was turned off** and listed as one
  the server does not have. It is now changed to the server's version, from the folder when it is
  there.
- **Fixed: `farmersdelight` downloaded an addon.** The project is called `farmers-delight`. Every
  spelling with one or two hyphens is now asked for first, in one request.
- The join screen names both versions: the one the server runs and the one you have.

## 0.5.0 - release

- The first build with a plain release number; test builds were `0.4.0TC-N`. It is the same code as
  0.4.0TC-153.
- The mod list shows the author as pippopippo233333, and a description of what the mod does now.
- The issue link goes to a real page: https://github.com/pippopippo233333/WorldPack-Issues/issues

## 0.4.0TC-153 - commands accept file names as they are, and every hint can be typed as shown

- `/worldpack config <pack> add|remove <file>` and `mods <pack> pin|unpin <jar>` take the file name
  without quotes. The command parser stopped at the `/` in `config/x.json5`. Quotes still work.
- Every command WorldPack prints now has quotes around a name that needs them. `/worldpack switch
  Optimized fps 1.21.1` failed when typed as shown.
- Tab completion offers pack, world and import file names with their quotes, and finds them by any
  part of the name.

## 0.4.0TC-152 - JSON configs can be edited in the menu, and giving a pack a file works

- `.json` and `.json5` configs open in the config menu and the pack's config screen like `.toml`
  ones. Only the characters of the changed value are replaced, so comments and layout survive.
  Lists, very long texts, repeated names and anything unusual are shown and left alone. Tried on 273
  real config files: 2,769 edits, each compared with Gson, none touched anything else.
- **Fixed: a server pack could never be given a config file.** The menu and
  `/worldpack config <pack> add` checked for the copy a pack only has after taking the file, so every
  file was refused, `.toml` too.
- Right click on a shared file gives it to the pack and opens its settings in one step.
- The hover text says, before clicking, when a file can only be changed in a text editor. A file that
  cannot be read says why.
- Security: the config editor and `config <pack> remove` look the file up among the ones the pack
  owns. Before, an operator's client could name a path outside the pack's folder.
- A `.toml` text in single quotes stays in single quotes, and an already escaped quote is not escaped
  twice.

## 0.4.0TC-151 - the full operator menu no longer needs the same version on both sides

- A client on TC-150 got the chest menu from a server on TC-148, although their menus were
  identical. The two sides now compare the menu format instead of the mod version: a layout number
  plus the menu's own lists of screens, icons and colours, so it changes by itself when it has to.
- When the formats really differ, the chest still opens, and one chat line per connection names both
  versions and says what to do.
- Both sides need this version once. An older client or server still gets the chest.

## 0.4.0TC-150 - the join pack keeps the builds you are running, and a refusal says why

"Turn off 27 mods" did nothing and said "nothing would change". The real answer was only in the
log: the join pack wanted NeoForge 21.1.268, which was not installed.

- It wanted it by accident. The pack copied which mods were on, not which build of each, and a
  folder shared by several packs holds several builds: twenty newer ones were swapped in, among them
  a Forgified Fabric API that needs 21.1.262. The join pack now pins the build that is running
  wherever the folder has more than one. On that instance: 50 jars off, none on, and the running
  NeoForge accepted by every mod.
- Essential and other starter jars that are off stay off in the join pack.
- A refused restart shows its own reason, and the same screens as a switch from the pack list:
  install the loader version, or turn off the mod in the way, then carry on to the server.
  "Nothing would change" is said only when that is true.
- "Just to join this server" makes a pack that is never saved, so the restart could not look up its
  loader version by name and would have used the running one. It is handed the pack now.

## 0.4.0TC-149 - a jar that carries a refused mod is turned off for the join

Create Aeronautics ships as one jar, `create-aeronautics-bundled`, declaring only
`aeronautics_bundled` - an id no server names - with aeronautics, offroad and simulated nested
inside it. A server refused those three; the join pack turned their ids off and kept the outer jar,
which loaded them anyway, so the pack could not start ("Create Aeronautics needs Create, which this
profile turns off") and the fix refused to restart.

A jar carrying any refused mod inside it is now refused as a whole, and its own id stays off so no
dependency turns it back on. Checked on the instance that hit it: with the server's real refusal
list the pack keeps the bundle off, no refused mod would load, and nothing blocks the start.

## 0.4.0TC-148 - joining servers works behind Norton and other antivirus web shields

Behind Norton's Web/Mail Shield every server join failed with "Failed to log in: The
authentication servers are currently not reachable". The shield re-signs HTTPS with its own root,
which Windows trusts and the game's Java does not, so Minecraft's session check failed with "PKIX
path building failed". WorldPack's own downloads already trusted the Windows list (`core.Tls`);
Minecraft's connections did not.

At startup, on Windows, WorldPack now makes that same list the game's default: Java's
certificates plus the system's, which is what the browser and the launcher already trust. Nothing
is trusted that the computer's owner did not trust, and host names are still checked. It is left
alone when the trust or key store was set by hand (`-Djavax.net.ssl.trustStore...`), and on other
systems. Verified: a plain Java request to sessionserver.mojang.com failed with PKIX behind Norton,
and answered normally after.

## 0.4.0TC-147 - the join fix no longer fetches what the server refuses, and no longer freezes

Joining a small server from a big Create pack, the fix turned off the 27 mods the server refused,
then its repair step downloaded three of them straight back (create, sable, flywheel), because
mods still in the pack required them. The result could not start (Sable beside Sodium) and the fix
refused to restart.

- The repair never fetches a mod the server refuses. A mod left in the pack that needs one is left
  out of the join pack instead, named on screen ("because they need mods this server refuses").
- The repair, its Modrinth lookups and downloads ran on the render thread after the build: the
  game froze for about ten seconds. They now run on the worker, for the build button and the build
  hunt alike.
- "Checking what these mods need" asked Modrinth about the server's mods one at a time with no
  progress shown. Four at a time now, with a count on screen: 8.2 s down to 1.0 s for a 15-mod
  server.
- A Modrinth answer of 429 (too many requests) is waited out and asked again (at most twice,
  for at most 30 s), instead of being read as "no such project".
- The class scan for undeclared dependencies reads several jars at once; same results, in the
  same order.

## 0.4.0TC-146 - per-pack server.properties, startup crashes, and a name search for missing mods

**Each server pack can carry its own server.properties settings**: `difficulty`, `gamemode`,
`view-distance`, `simulation-distance`, `pvp`, `hardcore`, `max-players` and `motd`. A setting that
is not set is left exactly as the server has it, so nothing changes for an existing pack.

- `/worldpack properties <pack>` lists them beside what the file says now;
  `/worldpack properties <pack> set <key> <value>` and `unset <key>`. Values are checked (a
  distance is 3-32, max-players 1-10000, a motd at most 256 characters), and no other key can be
  set: ports, online-mode, rcon and the whitelist are never touched.
- In the operator menu, a pack's mods screen has **Server settings**: left click steps through the
  values and back to not set, motd and max-players ask for a value, right click stops setting one.
  A right click on a row that asks for text no longer opens the text box in either renderer.
- They are written before the server reads the file: by a switch to the pack (in the plan, beside
  `level-name`), and for the pack already running, by the agent at every start. The running
  server writes its own copy as it stops, so the start is the moment an edit can land. Without the
  agent the command says so.

**A crash while the game was starting, with no crash report, is shown too.** Some crashes happen
before Minecraft can write a report - a mixin failing while classes are transformed, an error in
the launcher's own thread - and the crash screen used to say nothing. When there is no new report,
WorldPack now reads the previous run's log (`logs/<date>-<n>.log.gz`): a run that never stopped
normally, mentions no crash report, and ends on a stack trace counts as crashed. A game closed from
the task manager ends on an ordinary line and is not mistaken for one. The same checks run over it
(the mod a failed mixin belongs to, the loader naming a mod, the first mod frame), and the log's
last lines are saved as `crash-reports/startup-<log>.txt` so "Open the report" opens something
readable.

**Install missing mods (crash screen) searches Modrinth by name** when a mod id is not a project's
slug, with the same scoring the join screen uses: only a project whose file carries that id is
taken. `kotlinforforge` is found this way. The "Find builds that fit" lookup also searches with the
mod's own display name.

## 0.4.0TC-145 - a mod item picked as an icon is saved as it looks

Picking a mod item as a pack or world icon copied the item's texture file into the icon library.
That is the item only for flat items. Create's wrench is a 3D model, its texture is a sheet of the
model's faces, and the first square of that sheet - something like a door - became the icon once
the picker closed.

The item is now drawn exactly as the picker shows it, into an off-screen target 64 pixels square,
and that picture is saved (`<mod>_<item>_item.png`, so an older copied texture is not reused). Flat
items and 3D models alike. The Mods tab lists every mod item, not only those with a texture file of
their own name; an item that draws nothing is refused rather than saved as an empty square.

A pack already showing the wrong picture keeps it until the item is picked again.

## 0.4.0TC-144 - Essential and other starter jars can be turned off per pack

Essential's jar in `mods/` is not the mod itself: it has no mods.toml, calls itself a library in
its manifest, and hooks the loader's start to fetch the real mod. WorldPack treated it like every
jar with no mods.toml, as a library that stays on in every pack.

Such a jar - a ModLauncher startup hook (`ITransformationService`), no mods.toml and no mods nested
inside it - is now a mod the pack editor can switch, under an id made from its file name
(`jar:essential`, shown as "Essential"). Nothing can require it by that id, so turning it off breaks
no dependency.

- Every existing pack keeps it on: a pack that has never made a choice about a starter jar loads
  it, as before. The choice is recorded in the pack (`decided`) the first time it is switched, by
  the editor, Match loaded, or anything else, and travels in exported `.worldpack` files.
- A jar with mods inside `META-INF/jarjar/` is a wrapper whose identity is what it carries, so
  Sinytra Connector keeps its `connector` id and is unaffected.
- The jar scan cache format is bumped so starter jars are read again.

Checked on the NeoForge instance: Essential and CustomSkinLoader Universal are the starter jars
there; both stay on in all five existing packs, and turn off and back on in a copy of one.

## 0.4.0TC-143 - turn off the one mod that holds a pack on old loader versions

When one mod accepts only loader versions the rest of the pack refuses (Create: Ballast wants
NeoForge older than 21.1.227, ten other Create+ mods want 21.1.227 or newer), switching to the pack
now offers **Turn off and switch**. It names that mod, says why, and turns it off in the pack
together with anything that requires it (the dependents come from the same walk the crash screen
uses), then carries on with the same switch. Then the rest of the pack runs on a version it accepts,
usually the launcher's own, so nothing is installed.

It appears both where the switch is refused straight away and after the install screen has fetched
the version list and found nothing fits. No offer for read-only packs, protected jars, or conflicts
that are not one mod against the rest; those keep the sentence from TC-142.

## 0.4.0TC-142 - "no version fits" names the mods instead of listing ranges

When no NeoForge/Forge version runs every mod in a pack, the install screen used to print every
version range from every mod on one unwrapped line, wider than the screen. It now names the mod
holding the pack back and the mods that need versions it refuses, wrapped:

"Create: Ballast needs NeoForge older than 21.1.227, and 10 other mods need versions it refuses:
Quark, Neobeefix, zFastNoise, Create: Steam 'n' Rails, Sable and 5 more. No NeoForge version runs
both: turn off one side in the pack's mods."

The mod editor shows the same sentence. Ranges with a ceiling read "older than X" everywhere a
range is shown. The six files added in TC-140/141 are CRLF now, like the rest of the trees.

## 0.4.0TC-141 - packs run on the NeoForge/Forge version their mods accept

A pack whose mods refuse the launcher's loader version is no longer a dead end (Create: Ballast
wants NeoForge below 21.1.227; the launcher runs 21.1.249). A WorldPack restart now starts the pack
on a version that fits, installed once into `%APPDATA%\WorldPack\loaders` and shared by every
instance.

- **Pack Settings has a loader button**: Auto (the default), Launcher's, or any installed version.
  Auto keeps the launcher's version whenever every mod accepts it, so nothing changes for packs that
  already worked; otherwise it picks the newest version they all accept.
- **The mod editor says which version a pack runs on** instead of blocking: "Runs on NeoForge
  21.1.226 (this game runs 21.1.249)...". It still blocks when no version at all fits, or when a
  pack is pinned to one its mods refuse.
- **Switching to such a pack** asks once to install the version (about 120 MB, 20-40 s, the loader's
  own installer), then carries on with the switch. Without automatic relaunch the switch is refused:
  only a WorldPack restart can start another version.
- **Starting from the launcher afterwards still works.** While a pack runs on another version, a
  small guard process waits for the game to close and turns off just the mods that refuse the
  launcher's version, so the launcher's start cannot die in the loader's check. That start then
  restarts straight back into the pack on its version with them on: one extra restart. An exit that
  a WorldPack switch owns is left to the switch.
- The launcher's version travels through every WorldPack restart as `-Dworldpack.launcherLoader`,
  as the launcher's memory already did. New loader versions need nothing new: versions come from
  the loader's Maven list and every argument from the installed version's own file.
- A pack's worlds count as "loaded" only on the version the pack runs on, so a world is never
  opened under the wrong one.

Tested outside the game: the guard parks only the jars it is given, ignores names that leave
`mods/`, and does nothing when a switch owns the exit. The in-game path (install screen, restart onto
21.1.226, launcher start, resume) is still to be tried in the game.

## 0.4.0TC-140 - groundwork: install and start other NeoForge/Forge versions (not used yet)

The first half of per-pack loader versions, in `core` and not yet reachable from any screen:

- `LoaderVersions` lists a loader's versions for this Minecraft from its own Maven server and picks
  the newest that a set of mod ranges accepts (Ballast's `[21.0.0-beta,21.1.227)` gives 21.1.226).
- `LoaderInstall` installs one with the loader's own installer, headless (`--installClient`, the
  spelling Forge's installer knows; NeoForge's takes both), into a folder shared by every instance:
  `%APPDATA%\WorldPack\loaders`. The installer is checked against the SHA-1 published beside it and
  runs with this game's Java, trusting Windows' certificates too (an antivirus web shield otherwise
  breaks its downloads, the reason `Tls` exists). About 120 MB and 20-40 s per version.
- `LoaderLaunch.retarget` turns the command this game started with into the one for another
  installed version: the loader's libraries swapped on the classpath (by artifact and classifier, so
  any launcher's folder layout works), its JVM arguments and module path, its `--fml.*` arguments,
  its main class. All read from the installed version's own file, so future loader versions need
  nothing new here. The ignore list keeps the launcher's entries as well, or the launcher's copy of
  the game jar would load a second time.

Verified outside the game against Modrinth's own launch of NeoForge 21.1.249 and Forge 47.4.20,
started offline in scratch folders: retargeted to NeoForge 21.1.226 it boots with Create: Ballast
loaded; retargeted to Forge 47.4.16 it boots as "MinecraftForge v47.4.16". Both reach the title
screen.

## 0.4.0TC-139 - "Find builds that fit" for mods that refuse this loader version

A mod whose manifest rules out this loader version ("Create: Ballast needs NeoForge
[21.0.0-beta,21.1.227)") stopped the pack with only "change the NeoForge version in your launcher".
The mod editor now shows **Find builds that fit** beside Updates while such a mod is in the pack.
New `core.BuildFit` finds the jar's Modrinth project by hash, then reads each other build for this
game, newest first: from `mods/` when it is already there, otherwise downloaded hash-checked into
`config/worldpack/fit-check/`, read and deleted (at most 8 downloads per mod). Modrinth itself does
not record loader version ranges, so the jar is the only place to read them. The first build that
runs here is switched to and pinned with `ModUpdate.switchTo`, on a detached copy of the working pack
that replaces it on the render thread; Save still saves. The button's tooltip says what happened per
mod. Checked against Modrinth: Ballast has no build for NeoForge 21.1.249 (all three say
`[21.0.0-beta,21.1.227)`), and on 21.0.100 it finds 0.1.1. Other loader versions per pack are the
planned launcher's job, not something to work around inside a mod.

## 0.4.0TC-138 - faces ignore resource packs; Ungrouped only when used

- **Mob faces are cut from Minecraft's own textures.** A face is a rectangle at fixed coordinates of
  an entity texture, and a resource pack that redraws mobs with its own layouts (Fresh Animations)
  moved what sits there, so turning one on scrambled the faces. `Icons.vanilla` reads each texture
  once from the built-in pack (`getVanillaPackResources`) and registers it as a `DynamicTexture`
  under `worldpack:face/...`; the live texture is the fallback if that fails.
- **The Ungrouped row appears only when something is in it**, or when there is nothing anywhere (it
  then carries the "no packs"/"no worlds" text). A pack created or moved out of its group brings it
  back. Pack list and a pack's worlds alike.

## 0.4.0TC-137 - subgroups sit inside their group; the wheel keeps its target

**Nested groups are drawn nested.** "server/no" was its own row beside "server", titled
"server / no". It is now drawn inside "server": indented one step (`INDENT`), with a faint guide line
down its left, titled just "no". Folding "server" folds everything inside it, headers included
(`hidden`). `TileBoard.asTree` orders groups as a tree, so "server-x" no longer lands between
"server" and "server/no" ("-" sorts before "/"), and adds any parent that holds only subgroups, as a
header with no row of its own. Packs and worlds alike.

**One turn of the wheel keeps one target.** Scrolling the page carried a row under the mouse and the
rest of the turn scrolled that row; a row reaching its end mid-turn handed the rest to the page, which
jumped. Now whatever a turn starts on, page or row, keeps it until the wheel rests for 350 ms. Only a
fresh turn started on a row already at its end in that direction scrolls the page.

## 0.4.0TC-136 - crash screen: readable, and the whole fix

- A blank line between sections moved the next one up 5 pixels instead of down, so "Probably
  involved" was drawn over the error line. Blank lines are now half a line of space, and the text
  sits on a dark panel, which over 1.21's blurred world it needed.
- "Turn off" now turns off every loaded jar that carries the suspect. Xaero Lib ships inside both
  Xaero's World Map and Xaero's Minimap; turning off only the first left the second's copy loading,
  which is the same crash again.

## 0.4.0TC-135 - a crash report, read for you

After a crash, the next title screen opens on what the report says instead of leaving it in
`crash-reports/`: the time and the error, the mods the loader said were missing ("aeronautics needs
create 6.0.10 or above - not installed"), and the mod it points at.

New `core.CrashReader` reads a report, plain Java so it runs outside the game. Evidence, strongest
first: the loader's own per-mod sections (NeoForge `-- Mod loading issue for: x --`, Forge
`-- MOD x --`) with their "requires ... / Currently, ... is not installed" lines; "Name (id)
encountered an error during the <phase> event phase" and "has failed to load correctly"; "from mod x
failed" for mixins; and last, the first stack frame that leaves Minecraft, the loader and Java, by
NeoForge's `TRANSFORMER/modid@version/` or by the jar name. That last one is labelled "probably
involved", never "the cause". `withIds` turns a Forge frame's jar name into the jar's mod id.
Checked against all 18 reports on the two test instances: 17 name the right mod or missing mods;
the one left is a crash with no mod in its trace, and says so.

New `client.screen.CrashScreen` offers a fix where WorldPack can make one, in the pack that crashed:
missing mods are installed from Modrinth into the pack (mod id as the slug, then with `_` as `-`)
followed by a WorldPack restart; otherwise the named mod is turned off, with everything that
requires it (`CrashReader.needing`), after a confirmation, then a restart. Nothing is offered when
this launch is not running that pack (after a Rollback, or with a restart still owed), for a preset,
or for a protected jar. Plus Open report, Copy summary and Done.

Shown once per report: `config/worldpack/crash-seen.txt` holds the time of the last one shown. With
no such file only a report from the last 24 hours counts, so the first launch with this version does
not open on an old crash. Never shown when a world or server is about to open from a switch, and
also checked after mod loading ends, for a title screen that opened before it did.

## 0.4.0TC-134 - the mod list shows one version of each mod

The mods folder keeps every version some pack asked for, so a pack's mod list showed three JEIs and
three world maps, of which only one could ever load. It now shows one row per mod: the version this
pack loads, or for a mod it leaves off, the one it would load if switched on (`oneVersionEach`, by
identity id, loading first, then `LoadoutApplier.preference`, now public). A different version is
chosen from Updates > Versions, which installs and pins it. The "two versions of X" note per mod is
gone from the issues list for the same reason: exactly one loads.

## 0.4.0TC-133 - mod updates and installs show their progress

The update screen said "Updating 12 mods..." until the last one finished. It now shows which mod,
which file and how far: "3 of 12: Sodium - sodium-0.6.jar, 1.2 / 3.4 MB", with a bar for the whole
batch underneath; a single update and an install from the mod search show the same line.
`ModInstall.WATCH` is a thread-local `Watcher` that the install's download reports to (file name,
then bytes, through `Modrinth.download`'s existing byte callback). Only screens set it, on their own
worker threads, so servers and every other caller are unaffected. New `client.screen.DownloadProgress`
holds the volatile fields the render thread reads. The modpack update already counted its files.

## 0.4.0TC-132 - opening a big pack's mods no longer freezes

Timed on the 211-jar NeoForge instance: the first dependency check of a session took 2.1 s, nearly
all of it opening the jars packed inside other jars (JarJar), which were remembered in memory only.
They are now saved in `mod-scan-cache.txt` (format 4: a `B` line, then the bundled mods), and a
low-priority background thread reads any not yet known right after a scan, so the mod list rarely
waits for them even in the first session. Measured in a second run: the check went from 2102 ms to
183 ms, and resolve from 284 ms to 47 ms. `persist` is synchronized, and the disk map is published
only once filled, because the background thread writes it too.

## 0.4.0TC-131 - resource packs and shaders from Modrinth

A **Textures & shaders** button at the top left of the pack list opens `ContentBrowseScreen`: the
same rows-then-grid browser as the mod search, switching between resource packs and shaders.
`core.PackContent` holds what each kind searches by (`project_type` resourcepack with loader
`minecraft`; shader with loader `iris`, which Oculus on Forge reads too; OptiFine-only packs are left
out) and downloads one build, hash-checked, into a `.part` file that is moved into `resourcepacks/`
or `shaderpacks/` only once complete. File names from Modrinth must be one plain `.zip` name.

No restart: a resource pack is offered to be turned on at once (above the packs already on, under
any pinned to the top, through `Options.updateResourcePacks` as vanilla's Done does; a pack for
another version is left off). A shader pack opens the shader mod's own screen through Iris's public
API (`IrisApi.openMainIrisScreenObj`, by reflection, checked present in Iris 1.8.14), since only it can
switch shader packs. Without Iris or Oculus the screen says so.

## 0.4.0TC-130 - rows scroll with the wheel and keep going; clearer nested group titles

- **The wheel moves the row under the mouse.** Over a row's tiles it scrolls that row sideways
  (packs, worlds, the mod and modpack search rows); over a title or a gap it scrolls the page. A row
  already at its end passes the wheel on to the page, so the page never gets stuck behind it. Shift
  and a sideways wheel still work as before.
- **Search rows load more as they are scrolled.** `TileBoard.Listener.rowNearEnd` fires when a row is
  within three tiles of its end, and `ProjectGrid` fetches that row's next page, up to ten pages
  (about 200 projects). Duplicates between pages are dropped.
- **Nested group titles** read "pack2 / expansion" with the parents grey, instead of
  "pack2 › expansion", whose separator looked just like the fold arrow in front of it.

## 0.4.0TC-129 - tile tooltips break lines instead of showing an LF symbol

`TileBoard` drew a tooltip as one line, so the "\n" between a Modrinth project's name and its
description showed as an LF glyph. It is now split into lines (and wrapped at 260 px).

## 0.4.0TC-128 - Auto and Launcher RAM measured against the launcher, not the last pack

A restart copies the running game's JVM arguments, so after a pack given 8 GB every Auto pack kept
8 GB, and Launcher kept it too, until the next start from the launcher. Each WorldPack restart now
carries the launcher's own size as `-Dworldpack.launcherMb`, recorded from the first start's `-Xmx`.
Auto is the larger of its size and that; Launcher goes back to it. Only what WorldPack picks (Auto's
size, a size set by hand) is limited to three quarters of the computer; the launcher's own is left as
the player set it. Tested outside the game with a 2 GB launcher: 10 mods 2 GB, 60 mods 4 GB, 250 mods
6 GB, 400 mods 8 GB, Launcher 2 GB.

## 0.4.0TC-127 - Auto RAM, and the computer's limit at every restart

New `core.PackMemory`. A pack's RAM setting is now Auto (0, so every pack never set by hand gets
it), Launcher (-1, the launcher's own setting) or a size. Auto sizes from the pack's mod count: under
50 keeps the game's memory, 50 or more 4 GB, 200 or more 6 GB, 300 or more 8 GB. It never lowers
what the game already has. Every value is limited to three quarters of the computer's memory when
the restart happens, not only when the button is clicked, so a pack set to 8 GB elsewhere still
starts on a smaller laptop. The button reads "Auto: 6 GB", "RAM: Auto", "RAM: Launcher" or
"RAM: 8 GB", with a tooltip for each. The restart log line now gives the setting, mod count and
limit. Tested outside the game: 65536 MB on this 32 GB machine becomes 23919 MB.

## 0.4.0TC-126 - Pack Settings fits a small window

In a small window the Configs / Make preset row ran into Video / RAM, and the line of text explaining
the video button ran off both sides. That line is now the video button's tooltip. When the screen
is too short for two rows, the four buttons share one row, as wide as Save and Cancel, and the video
label shortens to "Video: set".

## 0.4.0TC-125 - RAM per pack, applied when WorldPack restarts the game

Pack Settings has a **RAM** button beside the video settings (whose label is shorter now to make
room): Default, or 2 GB up to three quarters of this computer's memory. `LoadoutProfile.memoryMb`
holds it; when WorldPack restarts the game into that pack (a switch, a restart, a server join),
`RelaunchCommand.build(memoryMb)` replaces `-Xmx` and drops an `-Xms` larger than it. The pack is read
from the plan just written (`LoadoutApplier.memoryFor`), so every restart path gets it the same way.
Starting the game from a launcher still uses the launcher's setting, as the button's tooltip says;
a running JVM's limit cannot change. Physical memory is read through the platform MBean rather than
`com.sun.management`. Tested outside the game: `4G`, `4096m` and plain byte counts parse to MB, and
this machine reads as 31892 MB.

## 0.4.0TC-124 - mob face icons with their snouts, noses, beaks, ears and hats

A face cut from the front of a mob's head left out everything modelled as a box of its own in front
of it, which is what makes most mobs recognisable. Each face now carries those parts, cut from their
own place in the texture and placed where the game's model puts them (positions read from the 1.21.1
models): the pig's snout, the chicken's beak and wattle, the wolf's muzzle and ears, the fox's nose
and ears, the villager, pillager, witch and iron golem noses, the piglin's snout and tusks, the
witch's hat, and the enderman's eye layer (its eyes are a separate glowing texture). Checked by
rendering every face outside the game.

## 0.4.0TC-123 - mod and modpack search open on rows, like the modpack page

Before anything is searched for, the mod search and the modpack search show labelled rows of tiles
that scroll sideways, as the modpack home page does: Popular, Recently updated, Newest, then one row
per category (no "library" row for mods). Clicking a row's title shows all of that row as a grid,
and Back returns to the rows. Typing a search, or choosing a category or an order, shows the matches
as a grid, as before. Rows are fetched four at a time and kept, so returning to them asks Modrinth
nothing (`ProjectGrid.showRows`). `TileBoard.Listener.headerClicked` lets a screen act on a click on a
row's title instead of folding it.

## 0.4.0TC-122 - modpack search as tiles too

The modpack search shows its results as the same grid of tiles as the mod search, and a modpack's
builds as wider tiles. Both screens now share one component (`client.screen.ProjectGrid`) instead of
keeping a copy each of the same list.

## 0.4.0TC-121 - packs, worlds and mod search as tiles; icons from blocks, items, mob faces and mods

**Packs and worlds look like the modpack home page.** The pack list and a pack's world list are
now rows of big tiles, one row per group, "Ungrouped" first (`client.screen.TileBoard`, shared by
every tile screen). Each row scrolls sideways on its own: Shift and the wheel, a sideways wheel, or
the `<` `>` on its header; the page scrolls up and down. Clicking a row's title folds it.
- **Drag a tile** to move it within its row, or into another row to change its group. The group is
  saved on the pack or world, as when typed in Settings; the order goes in a new
  `config/worldpack/order.json` (`core.TileOrder`), so losing that file loses only the arrangement.
  A modpack's own pack keeps its group (it is not ours to edit) and says so.
- While searching, one row of matches is shown and dragging is off.
- The group filter button is gone: every group is on screen at once.
- The old row lists (`PackListWidget`, `WorldListWidget`) are removed.

**Mod search shows a grid.** Results are tiles, as many as fit, with icon, downloads, name and
author; the description and any declared telemetry/ads are in the tooltip. A project's builds are
wider tiles. Clicking a result still opens its page; more results still load as you scroll down.

**Icons.**
- A pack with no icon shows the **grass block**; a world with none shows **its own screenshot**
  (the `icon.png` the game saves), as the vanilla list does. The picker's "No icon" is now "Default".
- The picker has tabs: your images, **mob faces** (just the front of the head, cut from the mob's
  texture, 24 mobs), **vanilla blocks**, **vanilla items**, and **your mods**, with a search box.
- A mod's texture is **copied into your images** when picked, so the icon stays after switching to
  a pack without that mod. An animated texture keeps its first frame.
- Block, item and face icons are stored as `item:<id>` / `face:<mob>` and need no file, so unlike
  image icons they survive export and import (`IconStore.isBuiltIn`).

## 0.4.0TC-120 - Modrinth through antivirus web shields; no false red in a modpack's mod list

**Modrinth "unreachable" from inside the game.** Antivirus web shields (here Norton Web/Mail Shield)
read HTTPS by re-signing every certificate with a root they install into Windows. Browsers and the
launcher use the Windows list; the game's Java has its own, without that root, so every WorldPack
request failed with "PKIX path building failed". New `core.Tls`: a certificate is accepted when
Java's list or, on Windows, the Windows list trusts it. Used by all four HTTP clients (Modrinth,
CurseForge, CurseForge lookup, icons). Host names are still checked: a certificate for the wrong
host is refused. Tested from this machine: Java's default fails, `Tls` gets 200.

**False "blocking" warnings in a pack's mods.** The Broken Script Immersed showed 65 red issues
while running fine. Two causes:
- The saved-content check ("this world was played with X") asked only the pack's own mod list,
  while the rest of the checker also counts mods bundled inside other jars. It now uses the same
  set of what will actually load. 65 to 13.
- Nested jars were read one level deep. Lamb Dynamic Lights carries a NeoForge jar that carries
  SpruceUI, Yumi and its API; The Broken Script carries Broken Core, which carries owo-lib and
  Extensible Enums. `ModFolderScanner` now follows nested jars three levels deep, buffering at most
  32 MB of nested jars per jar. 13 to 2.
- The last two (Essential, which downloads its real mod; CustomSkinLoader, which unpacks its own)
  are provided by no jar any scan can see. When no jar is known to provide a mod a world used, the
  issue is now a warning with its own text (`worldpack.issue.was_loaded_unseen`), not a blocking
  error. A jar that provides it and is switched off stays blocking.

## 0.4.0TC-119 - a world opened after a restart waits for mods to finish loading

**The crash.** Jumping into "Thai musk" (The Broken Script Immersed) crashed while the world started:
`IllegalStateException` in XaeroLib's `PermissionRegistry.getModIds`. That registry is frozen only
in XaeroLib's load-complete step, and the world had started before it ran. The pack ships Remove
Reloading Screen with `hideOverlays = "ALL"`, which hides the startup loading screen too, so the
title screen and the launcher's quick play arrived while mods were still loading. Not WorldPack's
switch and not The Broken Script's fake crash: the same world crashed with its own pack already on
disk. Setting `hideOverlays = "RELOADING"` in that instance's `config/rrls.toml` fixed the direct
launch.

**WorldPack's restart no longer depends on that setting.**
- A relaunch never carries the launcher's quick play (`--quickPlaySingleplayer`,
  `--quickPlayMultiplayer`, `--quickPlayRealms`, `--quickPlayPath`), see
  `RelaunchCommand.withoutQuickPlay`. Quick play opened the world too early, and after a switch it
  named whatever the launcher was asked for, not necessarily the world the switch was for.
- A Jump-in switch now writes the world into the plan, so WorldPack opens it itself after the restart.
- The title screen is no longer taken as proof that loading is over. If it appears while
  `ClientModLoader.isLoading()`, the waiting world or server opens from `ClientEvents.onClientTick`
  once loading has ended. Until something is waiting, that tick costs one boolean check.

Tested in the Modrinth App with `hideOverlays = "ALL"` put back on purpose: Jump in to a world of
another pack switched, restarted, and opened it only after XaeroLib finished, with no crash.

On Forge 1.20.1 (Modrinth App, Remove Reloading Screen 4.0.6.1 with `hideType = "ALL"`), Jump in to
a world of another pack switched, restarted and opened the world, twice, with no crash. There the
title screen came only after loading had ended, so the wait never had to run. The log now says when
it does: "The title screen opened before mods finished loading", then "Mods finished loading".

## 0.4.0TC-118 - a launcher's "Jump in" opens a world with its own pack; modpack updates from the console

**Jump in (client).** Launchers can start the game straight into a world: the Modrinth App's
"Jump in" list, or any launcher passing `--quickPlaySingleplayer <world>`. That skipped every
WorldPack screen, so the world opened with whatever pack was last on disk. A mod it does not have
could crash it on the way in, or it loaded and Minecraft dropped the blocks and items of the world's
own mods that were missing. It also wrote the wrong pack's mods into the world's `everLoadedMods`.

Now `ClientEvents.quickPlayIntoTheRightPack`, during client setup and so before quick play can open
anything, reads the launch arguments (`RelaunchCommand.launchArguments`). If the named world belongs
to a pack that is not on disk (`core.QuickPlayCheck`), it schedules the ordinary switch and quits.
The relaunch carries the launcher's own quick play argument, so it comes straight back into the
world with the right mods. One restart, the same as entering it from the pack list.

It stays out of the way when the world has no pack, when its pack is already on disk (mods only;
configs do not count), and **when this launch is itself the result of a switch, roll-back or late
apply** - a switch that could not land exactly would otherwise ask for itself on every launch. Without
automatic relaunch it only logs a warning and lets the world open, since the player asked for it.

**Tested live** with the Modrinth App: Jump in to "New World" (pack "Pack") with the Broken Script
pack on disk - the game closed during loading, switched, relaunched with 28 mods and joined the world.
Then Jump in to "Thai musk" - switched back to the Broken Script pack's 136 mods and opened it.

**`/worldpack modpack update <pack> [confirm]` (server).** The console cannot open the operator menu,
and nothing should be reachable only by clicking. Same rules as the menu: both now call one class,
`server.ModpackUpdates`, which owns the check / prepare / apply sequence, the world list and the
update waiting on a confirmation. Without `confirm`, an update that drops mods one of the pack's worlds
has loaded stops after downloading, names the worlds and mods, and offers the confirm command. Under
the same install lock as the menu.

**Tested** on the laptop server (NeoForge 21.1.249) against its Optimized fps pack, marked as from
3.1.19 and given a stand-in mod its world had loaded. The first run skipped 3.1.24 (needs 21.1.268),
took 3.1.23 and stopped on the stand-in. `confirm` applied it: 18 downloaded, 6 already present,
8 mods added, the stand-in removed, and the 9 client-only jars switched off and kept out of the pack.
A second run found nothing newer that runs there.

**Also:** the server's client-only log line read "Switched off X: it every dependency it
declares...". It now reads "Switched off X on this server, as client-only: <reason>."


## 0.4.0TC-117 - modpack updates on the server operator menu

TC-116 put modpack updates on the client only. The operator menu now has them too.

**Where:** a pack's **Updates and versions** screen. Not a new button on the pack screen: that
screen already lists more controls than a chest's bottom row has slots for. Opening Updates now also
asks Modrinth about the pack's modpack (only for a pack installed from one), and the screen leads with
a row saying the installed build and the newest, plus an **Update the modpack to X** control.

**How:** `UiActions.updateModpack` runs `ModpackUpdate` check / prepare / apply on a worker, with
`Side.SERVER`, under the same one-at-a-time install lock as a modpack install, so its progress shows
on the menu's status line. When the new build drops mods a world of the pack has loaded, it comes back
to the same screen naming the worlds and mods, with **Update the modpack anyway**. That second press
applies exactly what was downloaded and warned about (kept in `UiActions.WAITING`), rather than asking
Modrinth again. Mods it adds and removes, any client-only ones it switched off and the older-build
note go to chat. The update takes effect on the next switch, as any edit on a server does.

**Fix, servers: a client-only mod already parked could end up in a pack.** `Modpack.parkClientMods`
skipped jars that were already `.disabled`, so it did not report them, and the install - and now the
update - put them into the pack. The next switch turned them on and the server crashed at boot. It
happened whenever a modpack was installed into a server folder that already had its client-only jars
parked, such as a second install of the same modpack. They are now reported whether or not they were
already off. Reinstalling the same build over parked jars now reports 9 client-only mods for
`optimized-fps` 3.1.19; before this it reported none.

**Tested** in the harness with `Side.SERVER`: installed `optimized-fps` 3.1.19, built the updates
screen (offered 3.1.24, 5 newer builds), prepared against a world that had loaded the modpack's mods
(the "drops mods" row and the "anyway" control appeared), applied, and the rebuilt screen said up to
date. The menu has not been clicked through on a live server yet.


## 0.4.0TC-116 - modpack updates, in place

A pack installed from a Modrinth modpack can now be updated to a newer build of it without becoming
a second pack. Before this the only route was installing the new build again, which left two packs
and the worlds in the old one.

**Where:** pack Settings -> **Update modpack...**, shown only for a pack whose `source` is
`modrinth:<slug>` (the Save / Cancel row becomes three buttons). It opens `ModpackUpdateScreen`,
which goes back to the pack list rather than to Settings, because Settings holds its own copy of the
pack and would save it over the updated one.

**How (`core.ModpackUpdate`), three stages and nothing loads differently until the last:**

1. `check` - which builds are newer than the installed one, from Modrinth's version list. The
   installed build is the new `LoadoutProfile.sourceVersion` (recorded at install by `markSource`,
   now also on the server menu's install), or for older installs the number in the description
   ("From Modrinth (3.1.19)"). After a stable build only stable builds count.
2. `prepare` - `ModpackFit.fetchFrom` over only the newer builds, so the newest that runs on this
   loader is taken and the installed build or anything older never is. Then `Modpack.fetchAll`
   (the install's download loop, factored out) gets only the files that changed, parked, and
   `parkUnwanted` keeps the running set as it was. Works out which modpack mods the new build drops
   and which of the pack's worlds have them in `everLoadedMods`; when any do, the screen names the
   worlds and mods and asks "Update anyway" first.
3. `apply` - unpacks the new build's overrides (its configs replace the old ones, as a launcher's own
   update does) and rewrites the pack: the old modpack's pins go, the new jars are pinned, and the
   new `LoadoutProfile.modpackMods` set records what the modpack brought, so mods the player added
   stay and modpack mods the player switched off stay off. A pack installed before this field has an
   empty one, read as "everything in it was the modpack's".

When the updated pack is the one running, the screen offers **Restart now** (the guarded
`scheduleAndQuit`), otherwise it takes effect on the next switch.

**Tested** in a scratch instance against `optimized-fps`: installed 3.1.19 (24 mods), switched one
modpack mod off and added a mod by hand, then updated - the newer builds were 3.1.24 to 3.1.20, it
took 3.1.24, downloaded 20 jars with 4 already present, flagged the two dropped mods (Sodium Dynamic
Lights and e4mc's old id, replaced by LambDynamicLights and e4mc) against a world that had loaded
them, kept the added mod and the switched-off one, and a second check reported up to date. The
screen itself has not been run in game yet. Not on the server operator menu yet.


## 0.4.0TC-115 - modpack icons are kept small, and an oversized one is not fetched every frame

Modpack icons live only in memory: downloaded into a byte array, decoded, uploaded as a texture,
never written to disk. Up to `MAX_KEPT` (128) stay for the session and the oldest is released past
that. TC-114 let PNG icons through, and a PNG icon is often the full upload - Cobblemon's is
512x512, a megabyte of video memory, where Modrinth's WebP thumbnails are 96x96. `RemoteIcon.shrink`
now scales anything over 128 px down on the worker thread before upload (bilinear, alpha kept), so
128 icons stay around 8 MB at worst.

Found on the way: `upload` skipped anything over 512 px without marking it failed, and `get` asks
again for anything neither loaded nor failed - so an oversized icon was downloaded again on every
frame its tile was drawn. It is marked failed now, and with the shrink in front of it nothing
reaches that check in practice.


## 0.4.0TC-114 - PNG and GIF modpack icons show, instead of a letter

Some tiles on the modpack home page (and rows in the browsers) showed a coloured square with the
first letter of the name. `RemoteIcon.decode` said "PNG and JPEG go through the game's own reader"
and then handed every icon to the shaded WebP reader regardless, which rejects anything that is not
WebP. About one modpack in ten has a PNG or GIF icon - 9 PNG and 1 GIF in Modrinth's top 100
NeoForge 1.21.1 modpacks, Cobblemon's official pack among them - and every one of those fell back to
the letter. Now a file is sent to the WebP reader only when it starts with the `RIFF....WEBP`
header, and everything else goes through the JDK's `ImageIO`, which reads PNG, JPEG, GIF (first
frame) and BMP. Checked against Cobblemon's 512x512 PNG and BlockFront's GIF.

The letter still appears while an icon is loading, for a project with no icon, and for one over the
1 MB cap.


## 0.4.0TC-113 - single mods are fitted to the loader too

TC-112 fitted modpacks to the loader; a single mod could still arrive needing a newer one. Modrinth's
version list never says which loader *version* a build needs - only the jar's own manifest does -
so a mod built for NeoForge 21.1.262, installed on 21.1.249, was a launch that died on the loader's
check: refused by the TC-111 switch guard if it went through a switch, a crash if it did not.

`ModInstall.apply` now checks every jar it downloads (`DependencyChecker.jarNeeds`, the loader range
in the jar against the running loader) and, when it does not fit, deletes it - it was parked, so it
never loaded - and tries the next older build of the same project (stable only after a stable
build, at most 6). `ModrinthBrowse.Release` now carries its `projectId`, so dependencies get the
same treatment as the mod asked for. The rules:

- **The mod browser, its dependencies, and CurseForge-to-Modrinth substitutes** (`CurseForgeLookup`)
  take the newest build that fits, and say so ("Installed X instead of Y: that one needs NeoForge
  21.1.262 or newer, and this game runs 21.1.249.").
- **"Update" / "update all"** (`ModUpdate.switchTo` with `newest`) does the same but never goes back
  to the installed build or older (`Plan.allowingOlder(stopAt)`): when no newer build fits, the
  update says so and changes nothing. The pin is set on the file that actually arrived.
- **A build picked by name** is installed exactly or refused with the reason - a pin is not a
  suggestion, as `ModInstall.pick` already said.
- **Exact builds stay exact**: the join fix and modpack file lists install what the server or the
  modpack names, since an older build would no longer match. The TC-111 switch guard covers those.

An older build already on disk is used as it is rather than downloaded over it, which would leave
two jars declaring one mod id. Tested live with Forgified Fabric API on a stated NeoForge 21.1.249:
browser install takes 2.3.5 over 2.3.6; on a new enough NeoForge it takes 2.3.6; 2.3.6 named
explicitly is refused; an update starting from 2.3.5 reports that nothing newer fits. "or newer" is
now plain text rather than a translation key, since it ends up inside literal sentences.


## 0.4.0TC-112 - a modpack too new for this loader installs its newest build that fits

TC-111 stopped a modpack that needs a newer loader from being installed, and left the player with
"change the NeoForge version in your launcher" - exactly the kind of answer this mod exists to
avoid. WorldPack cannot change the loader itself: the launcher picks it before any mod runs, and
both launchers checked keep that choice where nothing else should write it (the Modrinth App in its
live SQLite database, `app.db`; the CurseForge app in `minecraftinstance.json` plus a master copy
under `agent/GameInstances`, both embedding CurseForge's own version recipe).

So the pack is fitted to the loader instead. New `core.ModpackFit` starts from the build that would
have been chosen (or the one picked), downloads its archive, reads the loader version from the
index, and on a refusal deletes it and tries the next older build - stable builds only when the
first choice was stable, at most 6 archives. Only the build that fits has its mods fetched, and the
result says what happened ("Installed 2.0.4-hotfix-start, the newest build that runs on NeoForge
21.1.249. 2.0.5-hotfix-QoL-UPDATE needs NeoForge 21.1.265 or newer."). Used by the client installer
(home page and list browser) and the server menu's install; when no build fits, the refusal is the
TC-111 one plus how many older builds were tried.

Tested live against The Broken Script Immersed: on 21.1.249 it skips both 2.0.5 builds and installs
2.0.4-hotfix-start; on a new enough NeoForge it takes 2.0.5 as before; on 21.1.100 it refuses after
the three stable builds. Refusal texts now say none of the *mods* were downloaded, since the small
archive is.


## 0.4.0TC-111 - a modpack that needs a newer loader is refused, not installed

A Modrinth modpack (The Broken Script Immersed) installed cleanly, switched, and then crashed on
every launch: it was built on NeoForge 21.1.265, the game ran 21.1.249, and its Fabric API ports
declare `neoforge [21.1.262,)`. A launch that dies on the loader's own version check never reaches
WorldPack, so `Rollback` - which counts launches that got as far as WorldPack - could not undo it.
Nothing in the mod had looked at the loader version at all: `DependencyChecker` skipped
`minecraft`, `forge` and `neoforge` as built in, and an install read only the file list.

Two checks now, both before anything can go wrong:

- **At install.** `Modpack.read` keeps the index's `dependencies` block (`Index.needs`), and
  `Modpack.cannotRunHere` refuses before a single file is fetched when the pack is for another
  loader (Fabric, Quilt, the other Forge) or names a newer version of this one. CurseForge modpacks
  get the same check, from `minecraft.modLoaders` (`neoforge-21.1.265`).
- **At every switch.** `DependencyChecker.platformIssues` checks each loading mod's required range
  on the loader against the running version - one BLOCKING issue per thing asked for, naming the
  first mod and how many others. It shows in the pack editor, the join fix and the server menu, and
  `LoadoutApplier.schedule` - the one place every switch passes through - refuses a pack with one,
  before `Rollback.arm` or the plan. `LoadoutApplier.lastRefusal` carries the reason to the pack
  screens (an alert instead of silently staying put) and to `/worldpack switch`.

**`minecraft` ranges are deliberately not checked.** JEI 19.64 and Iris 1.8.14 for 1.21.1 declare
`minecraft "[1.21, 1.21.1)"` and load on 1.21.1 without complaint, so a plain range check there
disagrees with the loader and would block working packs. Found by running the check against the real
185-mod pack before shipping it.


## 0.4.0TC-110 - big files show their megabytes, and a stalled download gives up

An install sat at "72 / 113 files" long enough to look frozen: it was fetching one large jar, and the
counter only moves between files. Files over 2 MB - and the modpack archive itself - now show their
own progress on the status line ("... - somemod.jar 12.4 / 40.1 MB"), from a byte callback on
`Modrinth.download` (`Modrinth.Bytes`, passed through `Modpack.Progress.file`).

Looking into it found a real gap behind the false alarm: `Modrinth.TIMEOUT` covers only the wait for a
response to begin. A connection that stopped sending mid-file would have left any download - an
install, a join fix, an update - waiting forever. A watchdog now interrupts a download that has
received nothing for 90 seconds (a stalled read is parked inside the HTTP client, and parking answers
an interrupt), clears the flag again, deletes the partial file and says plainly what happened.


## 0.4.0TC-109 - singleplayer modpack installs count their files

Installing a modpack from the home page, the list browser or Get from elsewhere showed "Getting X..."
and nothing else until the end, however many hundred files it fetched - a long install looked exactly
like a stuck one. The status line now counts: "downloading the modpack file", then
"Getting X... 37 / 154 files" as each file is checked or fetched. It is the per-file callback the
installer already had (`Modpack.Progress`, which the operator menu used); the singleplayer screens
simply never passed one. `ModpackInstaller.counter` turns it into status lines and drops repeats.

A CurseForge modpack zip through Get from elsewhere still has no counter: its installer takes no
callback yet.


## 0.4.0TC-108 - a modpack home page, chosen for you on your own machine

The Modpacks button now opens a home page instead of a search list: rows of big tiles - Recommended
for you, Because you played *X*, New this week, Recently updated, Popular right now, and one row per
favourite category. A tile opens the same details page as before, now with a "Why this?" line; the
search box and **Browse all** lead to the old list, and each plain row's **More >** opens it sorted
the same way. Pointing at a tile shows a like and a hide button.

**How it chooses (`core.Recommender`).** Playtime per pack, weighted down as it ages (half-life 45
days, logarithmic in hours); the mods a candidate shares with each installed pack, rare mods counting
for more than the libraries every pack carries, with a floor so a tiny performance pack cannot look
like a perfect match; the categories of packs played, liked, hidden, opened, and installed but barely
played for a week; a little freshness and popularity. Every score is a list of reasons with points,
so the page can say why.

**Where playtime comes from (`core.Playtime`).** Singleplayer: each world's own `minecraft:play_time`
statistic, summed per pack - free, exact, and it covers everything played before this existed.
Servers keep no statistics on the player's machine, so WorldPack times those sessions itself and
credits them to whichever pack is loaded (`ClientEvents.onTimeStart` / `onTimeStop`). Singleplayer is
deliberately not timed twice.

**Privacy.** What is asked of Modrinth (`core.ModrinthHome`) is the same for everyone on this loader
and version: newest, updated, popular and per-category modpacks, what a candidate modpack embeds
(Modrinth lists a modpack's mods as "embedded" dependencies of its version), and project ids to slugs.
The player's mod list, jar hashes, likes and playtime are never sent; the comparison happens here.
`config/worldpack/home.json` holds what is about the player, `home-cache.json` holds public modpack
facts, and either can be deleted to start fresh.

Also: a pack installed from a Modrinth modpack now remembers it (`LoadoutProfile.source`,
`modrinth:<slug>`), so its playtime counts toward that modpack's categories and it is not recommended
back; installing moved to `client.screen.ModpackInstaller`, shared by the home page and the list; the
list browser can open on a sort and category, or straight on one project's builds.


## 0.4.0TC-107 - the TwelveMonkeys licence ships in the jar

WorldPack bundles TwelveMonkeys ImageIO's WebP decoder (BSD 3-Clause, Harald Kuhr) to show
Modrinth's icons, and the jar carried no copy of its licence - which BSD 3-Clause asks for in every
binary redistribution, and which TwelveMonkeys' own jars do not include either. It is now at
`META-INF/licenses/TwelveMonkeys-LICENSE.txt` in both jars, verbatim from the project's repository.
WorldPack's own licence is unaffected: BSD 3-Clause asks only that the notice travel with the code.


## 0.4.0TC-106 - the details page in the singleplayer browsers too

The project page from TC-105 now also opens from the **singleplayer mod browser and modpack
browser** (the ones reached from Minecraft's own menus). A click on a result opens it; its *Install
newest build* and *Choose a version* buttons do exactly what the screen's own two buttons do for
that result, and Back returns to the list.

- `ProjectDetailsScreen` takes its picture, lines and two actions from whoever opens it
  (`forRow` for the operator menu, `forProject` for the browsers) instead of from an operator row.
- Going back to a browser runs its `init` again, which rebuilds the list - and the page's buttons
  act on the list's selection. So each browser remembers the result whose page was opened and the
  scroll position, and restores both on the way back (`ResultList.select`); without that, Install on
  the page would have done nothing.


## 0.4.0TC-105 - a details page for Modrinth results in the operator menu

Confirmed on the test server: TC-104's after-join message stayed quiet for a server whose extra mods
add nothing to show.

**Clicking a mod or modpack in the operator menu's Modrinth search now opens its page** instead of
installing straight away: a 96px picture beside the title, author and downloads; categories,
loaders, the Minecraft versions it has builds for, license, followers, last update, whether client
and server need it, and its source link; and the full description, scrollable (wheel, arrows,
PgUp/PgDn). Its buttons are the row's own gestures - *Get/Install newest build*, *Choose a version*,
*Back* - so the server receives exactly the click it always did. Right click still goes straight to
the versions. The chest menu is unchanged.

- `UiModel.Row.details` (a project slug; `withDetails`), appended to the wire format, so
  `WorldPackNet.PROTOCOL` is now "4".
- `ModrinthBrowse.details(slug)` reads `/v2/project/{slug}`, asked by the client like the row's
  picture already was. `ModrinthBrowse.plainText` turns the page's Markdown and HTML into game text:
  pictures dropped, links keep their words, heading and emphasis marks and emoji removed. Checked on
  Visualsmaxxing and Sodium. `LicenseRef-` ids read as names ("All Rights Reserved").
- `client.screen.ProjectDetailsScreen`, drawing only; per tree only in `mouseScrolled`.


## 0.4.0TC-104 - no "things will look wrong" for mods that show nothing

Confirmed on the test server: a join to Optimized fps from a client set up for another pack was
refused once, the server's mod list came back ("11 mods and 29 channels"), three extras were fixed in
one go, one restart, in.

Then chat said the server runs 6 mods the client does not have - Lithium, CIT Resewn, No Chat
Reports, Konkrete, FerriteCore, ModernFix - and that "things from those mods will look wrong". None of
them adds anything to show. Once the player is in the world the loader has already checked blocks,
items and entities, so a server mod with any of those that the client lacked would have stopped the
join. The message now names only missing mods with an entry in a registry this client received from
the server, and says nothing in chat when there are none (logged; `/worldpackfix` still lists them).


## 0.4.0TC-103 - one restart to join a WorldPack server on NeoForge

NeoForge refuses a join in rounds: the client's extra channels first, and what it is missing only on
the next try. Each round was a fix and a restart, so a client both over and under the server's mods
paid two restarts. Forge 1.20.1 puts the server's mod list in the server list ping, which already
showed both halves at once; a NeoForge server sends nothing.

- **A WorldPack server now answers a mod-list question on the game port** (`server.ModListQuery`):
  every mod with its version and every network channel with whether it is optional. The question is
  4 bytes no Minecraft client ever starts a connection with (a zero-length packet), so a handler at
  the front of each connection looks once and steps aside for everything else. The status ping and
  joins are untouched - checked on the test server: the question got 8 mods and 55 channels, a
  normal ping its usual answer. Nothing in it is secret; it is what every Forge server publishes.
- **On a refusal the client asks before opening the fix screen**, and `ServerCheck.compare` applies
  NeoForge's own channel rule in both directions: required on one side and absent on the other is a
  refusal. That replaces the loader's round as the fix's input, versions included, so extras and
  missing mods are fixed together. On the test server the required channels came to exactly
  Waystones, Comforts and SpectreLib, the round-two list from before. A server without WorldPack (or
  an older one) closes the connection on the question, and the loader's list is used as before.
- The refusal screen's "WorldPack: fix this" and the automatic open both take this path, on both
  loaders: Forge asks its ping the same way, so the fix no longer waits on a "check server" press.
- `net.ModListing` is the per-tree half: NeoForge reads `NetworkRegistry.PAYLOAD_REGISTRATIONS`,
  Forge `getServerNonVanillaNetworkMods()`.


## 0.4.0TC-102 - a join fix no longer switches on mods nobody asked for

A join on the test server took three restarts. The first refusal named two client extras (Better
Combat, Ritchie's Projectile Lib) and the fix took them off - and also turned *on* ComputerCraft,
Create Crafts & Additions and Sable, "something this pack runs calls its code", which pulled Create,
Curios, Numismatics and Corpse in after them. The server had none of those, so the rejoin was
refused again for extras, a restart that should never have happened. The third round (Waystones,
Comforts, SpectreLib, the server's mods the client was missing) is NeoForge's own staging: it names
what is missing only once there are no extras.

The cause: `addUndeclaredDependencies` read the classes of every jar in the pack, including jars the
game was already running. Those have already proved they start without anything parked, so what
they name is optional compat code, not a dependency. Now only jars the build switches on are read
(`MixinLinks.undeclared(running, roots, jars)`). The case the scan exists for - a mod the server
asked for whose undeclared library is parked - is still caught, because that mod is one of them.


## 0.4.0TC-101 - the rejoin after a restart waits for the menu

The automatic rejoin started on the first title screen, while the game was still finishing its
start-up. Whatever opened once loading ended replaced the connecting screen - and that screen is the
only thing ticking the connection. So the join carried on unseen: the server refused it (the second
NeoForge round, the missing mods), the refusal was never read, and the player was left on the menu
with nothing on screen and nothing in the log. Seen on the test server: the server logged "lost
connection: Incompatible client!", the client logged nothing after "Connecting to".

The rejoin now waits until loading has finished and the same screen has stayed up for a second
(`ClientEvents.whenSettled`), giving up after a minute.


## 0.4.0TC-100 - a refused join goes straight to the fix, and the rejoin fixes itself

- **A refused join opens WorldPack's fix screen by itself**, instead of leaving the player on the
  loader's list of channels with a button to find. Once per refusal screen, so Back still returns
  to it and from there to the server list. Same for the "Invalid player data" disconnect when the
  server's mod list is on file.
- **The automatic rejoin applies no-download fixes by itself.** NeoForge refuses in rounds - the
  client's extra mods first, what it is missing only after - so the rejoin after a fix often meets a
  second refusal. When that refusal's fix needs nothing downloaded (switch to a pack, or build one
  from jars already here), it is applied without a press: the player already asked, with the press
  that started the chain. A fix that needs downloads opens the screen and waits. A join the player
  starts themselves never auto-applies anything.
- **The chain stops after three** unattended fixes for one server without getting in
  (`config/worldpack/auto-fixes.txt`, cleared by a join that works), so a fix that does not fix
  cannot restart the game for ever.


## 0.4.0TC-99 - Connector is no longer on in every pack, and lists scroll instead of paging

### A wrapped mod was treated as an always-on library

A jar with no mods.toml counted as a library and stayed on in every pack. That is right for Kotlin
For Forge and wrong for Sinytra Connector, which ships the same way - a jar with no mods.toml and the
real mod in `META-INF/jarjar/`. Once a modpack had put Connector in the folder, every pack got it, so
a pack holding CIT Resewn (which declares Connector incompatible) said "Cannot be used" - Optimized
fps on the test server. Now a wrapper is always-on only when its manifest says
`FMLModType: LIBRARY` (or `LANGPROVIDER`/`GAMELIBRARY`), or it carries no mod at all
(`ModFolderScanner.declaresLibrary`). Checked on the real jars: Kotlin For Forge always-on,
Connector not.

### No more pages

The Modrinth mod and modpack searches - in the operator menu and in the singleplayer browsers - no
longer have Previous/Next. Reaching the end of the list fetches the next batch and adds it on; the
list keeps its place, and the count beside it says how many of how many are showing. Batches went
from 10 to 20. The chest menu keeps its arrows: a chest cannot scroll.


## 0.4.0TC-98 - a better operator menu, a key for it, and modpack installs you can follow

### The menu (a client with WorldPack on a server with WorldPack)

- **K opens it** (`MenuKey`), rebindable under Controls > WorldPack. It sends `/worldpack menu`, so
  the server decides permission exactly as before.
- **Rows are two lines tall** with a 32px picture: the mod's logo from the server's jar, the
  modpack's or mod's picture from Modrinth, or the same item the chest menu shows. The first line
  of hover text sits under the title.
- **Mouse-wheel scrolling** with a scrollbar, Page Up/Down and Home/End, instead of page buttons.
  A refreshed screen (a mod switched on in a long list) keeps its scroll position and filter.
- **Back and Close in the header**, the other controls wrapped into rows at the bottom, and a
  count of what is showing next to the filter.
- **A live status bar** with a progress bar: what the server is busy with, pushed by the server
  twice a second while it changes (`ServerTasks`, a `STATUS` screen kind that never opens anything).

Modrinth pictures are fetched by the client from `https://cdn.modrinth.com/` only, checked on both
ends, so a server cannot make operators' clients fetch from anywhere else.

### Modpack installs

- **Progress**: `Modpack.install` reports each file; the status bar shows "Installing 'x': 12 / 35
  files (34%)" on every screen, so leaving the install screen no longer loses track of it.
- **One at a time**: a second Install while one runs is refused, instead of a second download into
  the same folder.
- **Not twice**: a build already installed as a pack is refused, with the pack shown.
- The modpack screen's error row shows the actual problem, not a fixed "Could not ask Modrinth".

`WorldPackNet.PROTOCOL` went to 3 (screens carry a status line): client and server must both be on
this build for the real screen; anything else gets the chest.


## 0.4.0TC-97 - a modpack's libraries are no longer "not in your mods folder"

Installing a modpack that ships a wrapper jar - Kotlin For Forge, Sinytra Connector, anything whose
mod ids live in `META-INF/jarjar/` - left the new pack reading "Fzzy Config needs kotlinforforge,
which is not in your mods folder" while the jar sat right there. The scan cache reused the lazy
reader of a jar's bundled mods after the jar was renamed, and that reader still pointed at the old
name: the install parks `x.jar` as `x.jar.disabled` seconds after downloading it, so the read failed,
came back empty, and was remembered until the next restart. A renamed jar now gets a reader for its
new path. Reproduced and verified with the real Kotlin For Forge jar: provides `kotlinforforge`
after parking now, did not before.


## 0.4.0TC-96 - a refused join no longer ends in "Connection reset"

### The second rejection was thrown away on the wire

NeoForge checks channels in two rounds: first the client's extra mods, and only when there are none,
the server's mods the client is missing. So a join fix that removes the extras is followed by a
second refusal naming what to download. That refusal never arrived. The server sends the reasons,
stops reading and closes; whatever the client sent in the meantime is left unread, so the Linux
kernel closes with a reset, and a Windows client that receives a reset discards what it had not
read yet - the reasons and the disconnect. The player saw "Internal Exception: Connection reset",
WorldPack saw nothing to fix, and the automatic rejoin just stopped there. On a LAN it lost five
joins out of six.

- **Server** (`server.GracefulClose`): a server running WorldPack now half-closes: FIN after the last
  byte, keeps reading and dropping, closes when the client hangs up or after 3 seconds. The close
  promise still completes at once, so nothing waiting on it blocks.
- **Client** (`JoinFix.isDroppedMidJoin`, `ClientEvents.retryDroppedJoin`): a join that dies on the
  socket before reaching the world is tried again up to 4 times, a second apart, for servers that do
  not run WorldPack. A connection that reached the world never counts, so a crashed server is not
  reconnected to in a loop.


## 0.4.0TC-95 - a modpack install no longer switches every mod on

### Installing a modpack switched on every one of its mods on top of the running pack

`LoadoutApplier.parkUnwanted` is what keeps an install from changing the running mod set: the
modpack's jars should arrive switched off and come on only when somebody switches to its pack. It
decided "what is running" from `appliedProfile` - which is only set on the launch straight after a
switch. On every other launch it was empty, the fallback treated the instance as unclaimed, and
every downloaded jar stayed on. The next restart loaded the running pack plus the whole modpack: a
broken client, or a server that dies in loading before WorldPack can say a word.

Modrinth (`Modpack.install`) and CurseForge (`CurseForgeModpack.install`) installs now record the
enabled jars before writing anything, and that set is what stays on. Only an instance with no mods
of its own switched on keeps the arrivals on. Verified with a real install of Optimized fps 3.1.24
into a folder that already had mods: the 4 jars that were on stayed on, the 20 new ones arrived
`.disabled`.

### A modpack jar that was already here, switched off, was downloaded again

The "already here" check looked only for `x.jar`. A matching `x.jar.disabled` was ignored, so the
install fetched a second copy beside it - two copies of one mod, both named by the pack. The parked
copy now counts when its hash matches.

### Smaller fixes

- The modpack browser kept `busy` set for good when a search or page change happened during an
  install, leaving every button dead until the screen was closed.
- The client's rollback tried to restore `level-name` into a `server.properties` that a client does
  not have, reported that as a failed rollback, and the failure then blocked the automatic rejoin.
  It is only written where the file exists.


## 0.4.0TC-94 - a restart that changes nothing is no longer offered, and "restart once more" restarts

### The join fix that went round forever

A fix for a rejected join could schedule a switch with nothing in it - "0 jar(s) to rename" - when
the mods it asked for were exactly the ones already running. The game restarted, rejoined, met the
identical rejection, and offered the identical button. It happened on a real server
(play.8char.me, NeoForge) and nothing stopped a player pressing it indefinitely.

`LoadoutApplier.scheduleAndRejoin` now refuses when the disk already matches the pack (no renames,
no config changes) **and** the running game is already running that disk. Both halves matter: after
a late-applied plan, a parked download or a hand-renamed jar, a plan with no renames is still a
restart that changes something, and that one is never withheld. Any doubt answers "restart". The
join screen says why instead of restarting.

### "Restart once more" now actually restarts

When the helper could not run and the plan was applied at the next startup, the world screen asked
for one more restart - and its button called `Minecraft.stop()`, which closes the game and starts
nothing. The player had to find the launcher, and the server the fix was for was forgotten.

The button now goes through the helper with an empty plan (`LoadoutApplier.restartOnly`), so the
game comes back on its own, and the late-applied plan's server or world is carried over to it. A
restart-only plan whose helper never ran is consumed at the next start instead of lingering, and
its server or world is still honoured.

### create_bb, and the comments that were mangled

The unfinished `create_bb` lookup (Create: Blocks & Bogies) is finished and verified live against
Modrinth: `create_bb-1.0.8-1.21.1.jar` is found. The same uncommitted change had re-encoded every
em dash in `Modrinth.java`'s comments as mojibake; repaired in both trees.


## 0.4.0TC-21 - a server's pack, with your own mods still in it

A pack imported from a server lists the server's mods, which is correct and is also not a pack
anybody wants to play: no shaders, no minimap, none of the client-side things that were never the
server's business. Switching to it meant putting all of them back by hand, every time.

So the import now adds them back. The test is the loader's own - each mod is asked its
`DisplayTest` against *no* server version, which is exactly the "this server does not have it"
situation, and is the same rule that decides the icon on the server list. A mod that passes has said
it does not mind. A mod that wants the server to have it too is left out, because putting one of
those into a server pack is how a client ends up connected to a server without it.

Done on the import **screen**, not in `PackTransfer.importFrom`. The same import runs on a dedicated
server, where adding client mods to a pack is not a convenience but a crash at boot.

Mods with no display test at all are left out too. Forge does not count them when it decides the
server list icon either, and "no opinion" is not "safe" - the direction to be wrong in here is
leaving a mod off a pack, which costs one visit to the pack editor, rather than putting one on,
which costs a crash on connect.

NeoForge 1.21.1 has no `DisplayTest` to ask, so that side falls back to `ClientSide` and only trusts
`CLIENT_DECLARED` - never the `CLIENT_LIKELY` guess, for the same reason.

### Click the line that names the file

The green "Written to config/worldpack/exports/..." line on the export screen opens that folder in
the file manager. It underlines itself while the pointer is over it, so it says it is a link without
having to be a different colour from the message it is carrying.

`Util.getPlatform().openFile` does the opening - the game's own opener, the one vanilla uses for
"Open Resource Pack Folder" - so Windows, macOS and Linux are handled by code that already works on
them, and an OS it does not recognise logs a line instead of throwing. That is the whole reason not
to shell out to `explorer.exe`.

The folder, not the file: `.worldpack` is an extension nothing is registered to open, so asking the
desktop to open the file itself gets a "how do you want to open this" dialog on Windows and silence
elsewhere. Opening the directory shows the file, which is what was wanted.

### Deleting a preset, on the server too

The client's pack list has allowed it for a while, on the grounds that an *edit* to a preset would be
undone by the next modpack update where a *deletion* is somebody clearing out their own instance. The
server's menu never caught up: `Delete this pack` was inside an `if (!pack.readOnly)`, so a preset
imported from a `.worldpack` could be made and never removed. It is offered now, with the one line
that is genuinely different on the confirmation - a modpack update can put it back.

### The filter box no longer sits over the question

`buildFilterBox()` ran before the "is a row asking for text?" check, so naming a world or a copy left
the operator menu's filter floating in the corner with a cursor in it. Two edit boxes on screen at
once is two things the keyboard could mean.

### A right click that means nothing now does nothing

`click()` checked that a row was clickable at all and then sent whichever button was pressed. A row
offering only a left click therefore received right clicks too, with `secondary` set - so the server
was asked to act on a gesture the row never advertised. Both directions are checked now.



## 0.4.0TC-20 - your CurseForge key, and a server that can hand you its pack file

### CurseForge, with a key that is yours

A mod that is not on Modrinth could not be fetched at all, and most of those are on CurseForge.
Their API needs a key issued per application, and shipping one was never an option: `strings` finds
it in the jar in a second, it would sit in this repository's history for good, and the key holder is
the party bound by the terms and the party whose rate limit is spent - so every user's traffic would
be attributed to, and revocable against, the author.

So `curseforgeApiKey` in `worldpack-client.toml` is blank, and every method refuses to act without
one. Anyone who never sets a key is exactly where they were: told which mods to go and fetch.

Modrinth is still tried first, and not out of preference. It answers by **file hash**, which names
one exact file; CurseForge's equivalent is a fingerprint this does not compute, so its lookups are by
identity - a slug that squashes to the same string as the mod id, equality rather than prefix, which
is what stops `sodium` resolving to `sodium-extra`.

Both ways an author can opt out of third-party downloads are honoured - `allowModDistribution: false`
on the project, a null `downloadUrl` on the file - and a file CurseForge publishes no SHA-1 for is
refused rather than written unverified. The CDN request carries no key: a host with no use for a
credential should not receive one.

### A server can hand you its whole pack file

Until now the rule was absolute - a server names files and Modrinth supplies them - and the cost of
that rule was a pack containing one jar nobody indexes being unjoinable by any automatic route.

`/worldpack share <pack>` takes a **snapshot**: the export is built, hashed and recorded, and that
exact file is what anybody gets. Editing the pack afterwards changes nothing until it is shared
again, so "what am I handing out" has an answer. There is no allow-sharing switch, because a switch
is answered once and forgotten, and what it would turn on is putting executable code on other
people's machines.

A player runs `/worldpack getpack`. What arrives first is **text**: the pack's name, its size, its
hash, and *every mod id inside*. That is the whole argument for moving the file rather than a list of
things to install - you can see what is in it, and afterwards you have the file to look at. Nothing
is requested until a second press, behind a warning that names the server as the source in so many
words.

What lands is a file in `exports/`. Not a mod, not an install - an archive, which becomes a pack only
through the ordinary import screen that lists everything before adding any of it.

The bounds are the design:

- the offer is checked for sanity before a byte is asked for;
- chunks are 256 KiB, and a chunk header claiming more is refused rather than allocated;
- the client asks for bursts, so a slow client cannot make the server buffer a file in netty's
  outbound queue, and one that stops asking simply stops receiving;
- bytes go to a `.part` and are moved into place only when the SHA-1 matches the offer that was
  accepted - so an abandoned transfer leaves something obviously unfinished rather than a
  `.worldpack` that looks importable and is half a file.

None of that makes the mods inside safe. They are somebody else's programs and they run with full
access to the machine, which the screen says twice.

### Not a protocol bump

Three new messages, and `PROTOCOL` stays at `1` deliberately. Bumping it locks out every client that
has not updated, because a channel present on both sides with different versions is a refused
connection. New indices need no bump: an old client never sends a take and therefore never receives a
chunk, and no existing message changed shape.

## 0.4.0TC-19 - the join that was never refused

### The crash

A client joined a server, connected fine, and died four seconds later:

```
18:25:51  Registering POI for ResourceKey[minecraft:block / recruits:recruit_block]
18:26:00  Client has mods that are missing on server: [jei, recruits, workers]
18:26:04  Injecting existing registry data into this CLIENT instance
18:26:05  NullPointerException: Registry Object not present: recruits:recruit_block
```

Nothing failed to load. `GameData.injectSnapshot` rebuilds the client's registries out of the
server's, so every registry object belonging to a mod the server does not have goes null, and the
first code to touch one - a creative tab build, which JEI triggers on connect - takes the client
down.

### Why WorldPack never got a look in

The line at 18:26:00 is `INFO`. The loader only *refuses* a connection over a required network
channel, and a content mod usually registers none, so Forge notes the disagreement and connects
anyway. WorldPack's only entry point was a button on the refusal screen. The mods that break a join
hardest were exactly the ones that never produced one.

That is also why fixing a rejection twice never removed them: `JoinPlan.buildFor` keeps every
enabled mod the rejection did not name, and the rejection named only the channel mods. Right data,
wrong question - it answered "what does this server refuse" when the question is "what does this
server run".

### Asking instead of waiting to be told

Forge already knows. It advertises its whole mod list in the **server list ping**, and
`ForgeHooksClient.processForgeListPingData` reads it, reduces it to the red or green icon, and
throws the list away. `ServerStatusPing` is public and so is its codec, so `ServerCheck` asks the
server the same question itself: a plain status ping, the `forgeData` block back through Forge's own
codec, and a mod list.

The verdict is then Forge's, not ours. Each mod is asked its own `IExtensionPoint.DisplayTest`
against the version the server advertised - `null` when it does not have it at all - which is what
decides the icon on the server list. A mod that declares itself client-only passes with the server
having nothing; a mod that adds blocks does not. That is the distinction that matters, and
reimplementing it would have meant two answers to one question.

The result becomes an ordinary `JoinPlan.Rejection`, so every tier, button and warning already
written works unchanged.

**No mixin.** WorldPack turns other mods on and off, and a mod manager that injects into the loader
it is managing is a much harder thing to reason about when a pack will not boot. All public API.

### Two buttons

- **On the multiplayer screen** - before Join, which is the only moment any of this is cheap.
- **On the refusal screen** - because what the loader hands us there is only the channel mods, and
  a fix built from that leaves the rest on.

Neither pings anything until it is pressed.

### One thing this loader cannot do

NeoForge 1.21.1 does not put a mod list in the ping at all: `ExtendedServerListData` is still in
21.1.248 and nothing constructs it. There is nothing on the wire to read, so the NeoForge side keeps
the API and the button and says plainly that the server sent no list. A mixin would find nothing
either.

### The exit dump now catches the thread in the act

A leaked pool thread parks in `DelayedWorkQueue.take`, and that stack is pure JDK - it names the
thread and never its owner. But a pool is usually leaked with a *periodic* task still scheduled, so
the watchdog now spends its grace period sampling every 250 ms instead of sleeping, and keeps the
outermost non-JDK frame it ever sees on each non-daemon thread:

```
'pool-8-thread-1' was seen running <frame> while we waited. THAT is the mod to report this to.
```

Nothing is caught if the pool is genuinely idle, and that is reported honestly rather than guessed
at.

## 0.4.0TC-18 - choosing which version of a mod a pack uses

Two copies of Embeddium in `mods/`, a pack that names `embeddium`, and both rows showed a tick
while exactly one of them loaded. The engine was right and the screen was lying about it.

`LoadoutApplier.resolve` has always let one jar per mod id through, ordered pinned, then newest
version, then file name. `LoadoutProfile.jarFor` has always been the pin. What was missing is that
**nothing but an import ever wrote a pin**, so from the screen there was no way to ask for the older
copy - and the newest one is exactly the copy that might be incompatible with the rest of the pack.

- **`[~]` in gold** for a jar the pack asks for that another copy beats. The row says which:
  *"another version is used - right-click to use this one"*.
- **Right-click pins** that jar for every id it provides; right-click again lets go, back to
  newest-wins. Only offered where two installed jars share an id, because a pin on a mod installed
  once is invisible until a second copy appears and then silently decides something nobody
  remembers setting.
- Pinned by **file name**, since the file is what gets renamed. A pin whose jar has since been
  deleted matches nothing and newest-wins takes over again, which needs no explaining to somebody
  who tidied their mods folder.

`resolve` and `ambiguous` are computed once per edit rather than per row, because every row asks and
both walk the whole jar list.

## 0.4.0TC-17 - the dependency nobody declared, and a dump that says which thread

### A pack that boots

TC-16 said WorldPack could not know that parking TaCZ breaks `recruitstacz`. That was true of
`mods.toml` and false of the jar. A mixin has to name its target class, and the name survives
compilation as a plain string in the constant pool:

```
recruitstacz.mixins.json  ->  package "com.logic.recruitstacz.mixin"
  3 of its 7 mixin classes contain the bytes  com/tacz/guns/
  com/tacz/guns  is owned by exactly one jar: tacz
```

So `MixinLinks` recovers the half of the dependency graph that was never written down:

1. every jar's **owned packages** come from its class entry names - read from the zip directory,
   nothing decompressed;
2. a package owned by more than one jar is **discarded**, so shared roots like `com/mojang` can
   never implicate anybody;
3. for a jar that is staying on, only the classes under its own **mixin package** are decompressed,
   and only searched for the package paths of the jars that are going.

That last restriction is what makes it cheap enough for a button press. A compat jar's mixin package
is a handful of small classes; every class in every jar is hundreds of megabytes on a real modpack.

`JoinPlan.collateral` asks it, `buildFor` removes what it finds, and the screen **names every one**,
because these come off on this instance's own judgement rather than because the server asked.

The direction of the error is deliberate. A hit is evidence, not proof - a constant-pool string
could be a coincidence, and a mixin behind `@Restriction` might survive its target's absence. Being
wrong means a mod is switched off that would have been fine: recoverable, and visible. The failure
it prevents is an instance that will not boot, which cannot be recovered from inside the game at
all. Nothing is ever switched *on* because of what this found, and protected jars are never
candidates.

### The exit dump now says which thread

A real 24-thread dump from a wedged shutdown, and the answer was in it invisibly. `ThreadInfo` does
not carry daemon status - and that single fact decides the whole question, because a daemon thread
cannot keep a JVM alive. Twenty-two of those stacks were noise.

The report now:

- reads daemon status from live `Thread` objects, the only place it exists;
- prints **non-daemon first**, tagged `[NON-DAEMON]` / `[daemon]`;
- opens with a sentence naming them: *"1 non-daemon thread(s) are keeping this JVM alive:
  pool-8-thread-1"*;
- says whether the `Server thread` is still there, which separates "the shutdown wedged" from "a
  thread leaked" before anybody reads a stack;
- calls out default names. `pool-8-thread-1` and `Thread-0` are what `Executors.defaultThreadFactory()`
  and a bare `new Thread()` produce, and both are non-daemon by default - so a name in that shape is
  the likely culprit *and* a hint at the bug.

### And it stops waiting for something that cannot happen

The 180-second timeout exists because a slow save is indistinguishable from a hang. The moment the
**server thread has gone**, that stops being true: the world is written, the shutdown returned, and
whatever is left will still be there in three minutes. The deadline now collapses to 15 seconds when
that happens, so the common case costs half a minute instead of three.

## 0.4.0TC-16 - keep the pack, or just get on the server

The build tier writes a pack. TC-15 always saved it, which is the wrong default for somebody trying
a server once: a pack list that fills up with "Server pack 4" every time a player looks at a server
is a pack list nobody opens.

So there are two buttons now, and the difference between them is one line of code:

- **...and keep it** - written to the pack list, there next time.
- **Just to join this server - do not keep a pack** - not written at all.

Both restart into exactly the same jars. Whether a pack exists in the list has nothing to do with
which mods the next launch runs: the pending plan on disk carries the renames, and it does not care
whether anything named it. The cost of not keeping it is that afterwards no saved pack matches the
disk, so the pack list shows nothing as loaded until the player picks one. That is true, and better
said than hidden.

### What this does not fix, and cannot

Trimming `tacz` out of a pack left `recruitstacz` - a tacz/recruits bridge - switched on, and the
game died in mixin application:

```
@Mixin target com.tacz.guns.api.entity.IGunOperator was not found
```

That is not something WorldPack can know. `recruitstacz`'s `mods.toml` is an unedited template: it
declares dependencies on `forge` and `minecraft` and **names neither tacz nor recruits**, while its
mixins reach directly into `com.tacz.guns`. Forge cannot catch it either - which is why it crashed
during mixin application instead of being refused cleanly at load with a readable message.

Metadata is the only thing a pack manager gets to read, and a mod that declares nothing gives it
nothing. Mixin targets live in annotations inside the class files, not in any manifest. Noted here
rather than papered over with a guess.

## 0.4.0TC-15 - which way round the rejection was

TC-14 could read the mod ids a server refused a player over. It could not tell which **direction**
the refusal went, and there are two.

### The bug, in one file

A rejection means one of two opposite things:

- **the server has mods you do not** - go and get them;
- **you have mods the server does not** - those have to come off.

TC-14 treated every rejection as the first. On a real join it hit the second, built a pack out of
precisely the three mods that needed removing, parked everything else, and handed the loader a mod
whose dependencies it had just switched off. The result was a client that would not start:

```
Mod village_recruits requires recruits 1.14.2.3 or above
    Currently, recruits is not installed
```

The pack it wrote said exactly what it had been told, faithfully and backwards:

```json
"enabledMods": [ "village_recruits", "tacz", "simplebedrockmodel", "worldpack" ]
```

### Where the direction actually lives

The two loaders record it in completely different places, and neither of them is the field name.

**Forge 1.20.1** keeps one direction per rejection, in a boolean beside the data:
`mismatchedDataFromServer`. Its `missingModData` field means "one side does not have these" - and
which side is entirely that boolean's business. `NetworkRegistry.validateChannels` iterates the
**local** side's registered channels and looks each one up in what the remote sent, so the check the
client runs produces *the client's* extra mods. The field name reads exactly backwards from what it
contains, which is how this got written wrong in the first place. Without the boolean the ids are
now dropped rather than assigned a direction by hope.

**NeoForge 1.21.1** records it per entry, as a translation key inside the failure component:
`...failure.missing.client.server` is "present on the client, missing on the server" and
`...failure.missing.server.client` is the reverse. Those components are wrapped in `failure.mod`
twice over - once by the negotiator, once by the screen's constructor - so the key that carries the
direction is an argument of an argument, and the keys are gathered from the whole tree.

Both loaders return at the first disagreement they find, so only one direction arrives per attempt.
That is fine, and it is now written down rather than papered over: each round is correct, and a
player with problems in both directions is told about the second one on the next attempt.

### A tier that costs nothing

"You have mods the server does not" needs no network at all, so it is the cheapest fix there is and
it now has its own shape:

| Tier | Costs | Offered when |
|---|---|---|
| Switch to a pack you have | one restart | some pack lists every mod wanted and none refused |
| Build a pack from your disk | one restart, **no download** | the jars are here, or the fix is only to remove some |
| Download from Modrinth | the network, and two presses | some jars genuinely are not here |

Tier 1 is now skipped entirely when there is nothing to add. With an empty want-list every pack that
happens to omit the offending mods "qualifies" - an empty vanilla pack most of all - and offering to
switch somebody to vanilla in order to drop three mods is a worse answer than the minimal edit tier
2 makes.

### The built pack is an edit, not a replacement

`JoinPlan.buildFor` used to write a pack containing the server's list and nothing else, which threw
away every client-only mod the player had running. It now starts from **what is enabled right now**,
removes what the server refused, adds what it wants, and keeps whatever is protected. Shaders,
minimaps and the rest survive a join fix, because a fix for one server has no business stripping an
instance back to the bone.

Protected mods survive even a rejection naming them: a pack that parks the loader is a pack that
does not boot, and a player who cannot start the game is worse off than one who cannot join a
server.

### The screen updates itself now

After a download the offer was recomputed nowhere, so the screen went on offering to fetch files it
had just fetched - the fix only appeared after closing and reopening the menu. `rebuild()` now
re-asks `JoinFix.offer()` before redrawing, which is what turns "download three mods" into "build a
pack from what you have" the moment the last jar lands.

Also from the same session's screenshots: the screen paints an opaque background before anything
else. On 1.20.1 `Screen.render` does not clear the frame, and with no world behind it nothing else
does either, so the rejection screen showed through and this screen's own text smeared over itself.
The body is wrapped once in `init()` and the buttons are placed below however many lines that came
to, rather than at a fixed height that landed on top of the prose. The button injected into the
loader's own screen moved to the top-left corner, out of the centre column where the loader stacks
its buttons and where it had been sitting on "Back to Server List".

## 0.4.0TC-14 - packs that travel, and a way past a server that turned you away

Four things, and the order matters: each one is the thing the next one needed.

### A server can hand out a pack, and take one in

`.worldpack` already worked - manifest, per-mod SHA-1, zip-slip checks, the lot - but only from
client screens. So the half of the audience with packs worth sharing, server operators on a panel
console, could not reach any of it.

`/worldpack export <pack> [withworld]` writes to `config/worldpack/exports/`, which every panel's
file manager can download from. `/worldpack import <file>` reads the manifest and reports who
stamped it, writing nothing; `confirm` does the work.

Exporting the **live** world is refused rather than attempted - copying a save the server is writing
to produces a torn one, and that only fails later, once somebody is playing it. Instance config is
left out: a server's config folder holds op lists and host-specific settings nobody meant to share.

### A security audit

Most of the surface held. Action payloads are length-bounded at the wire, enum ordinals go through
`pick()` rather than indexing an array with a number off the network, and `UiActions.act()` re-checks
permission per action rather than trusting the moment the menu opened.

Two fixes. `validWorldName` now rejects **every ISO control character**: a world name becomes
`level-name` in `server.properties`, and `java.util.Properties` treats CR as a line terminator, so
`world\ronline-mode` would write a second line setting a property nobody typed to the empty string -
which for a boolean parses as `false`. And every extraction from a `.worldpack` is now bounded by a
32 GB budget, because a zip's declared sizes are written by whoever built it and a few hundred
kilobytes of zeroes expands without limit.

### Mods come from Modrinth, never from the server

The join-a-server flow needs a client to obtain mods it does not have. The obvious way - the server
sends the jars - is remote code execution with a warning label on it.

So the server names files and Modrinth supplies them. A hostile server can ask for anything and
cannot deliver it; what arrives is checked against a hash; and **a mod that is not on Modrinth cannot
be installed this way at all**. That is the safety property, not a gap: it is exactly the set of
files that could only have come from the server.

### A way out of the rejection screen

The loader closes the connection during its own handshake, so by the time WorldPack runs, all that
survives is the rejection screen - which holds the exact set of ids it refused over. `JoinFix` reads
those, and `JoinPlan` picks the cheapest thing that would work:

| Tier | Costs | Offered when |
|---|---|---|
| Switch to a pack you have | one restart | some pack already lists every mod |
| Build a pack from your disk | one restart, **no download** | the jars are here, parked or loose |
| Download from Modrinth | the network, and two presses | some jars genuinely are not here |

The order is not cosmetic: each tier is strictly more expensive and more dangerous than the one
above, so a player only reaches a download when the harmless options do not apply. A **parked** jar
counts as present, because parked is a state and not an absence.

### What testing changed

- **Search does not return archived, withheld or unlisted projects.** Asking for the slug directly
  does, and their files download normally. So the slug is tried first - search-first would have
  consigned every archived mod to the "find this yourself" list while it sat there downloadable, and
  modpacks are full of archived mods.
- **Search answers confidently and wrongly.** Asked for `ftbquests` it returns
  `ftb-quests-precision-localizer`, an unrelated addon. A result must now equal the mod id once
  punctuation is stripped, which also rejects `create`/`create-fabric` and `sodium`/`sodium-extra` -
  and equality rather than prefix, because in every one of those the wanted id is a strict prefix of
  the wrong slug.

### The honest limits

- After a kick there is no manifest, so mods are found **by id**, which finds *a* build of the right
  mod rather than *the* build the server runs. A pinned server can reject you a second time. The
  exact path is importing the operator's `.worldpack`, which carries hashes.
- Mods that are on neither route are **listed by name** with a search term, so they can be looked up
  on CurseForge. WorldPack will not query CurseForge itself: the API needs a per-application key, and
  an open-source mod cannot ship one without putting a credential in the jar for anyone to lift.
- Reading the rejection screen is reflection into the loader's internals, by an **allow-list of field
  names** - never a sweep by type, which would pick up Forge's `presentModData` and claim the player
  is missing mods they are running. Every failure is silent: no ids, no button, the ordinary screen.

## 0.4.0TC-13 - a new world you could not boot into

The menu could always pick a world - the worlds screen marks the live one, marks the one the pack
plays, and a click changes it. What neither the menu nor the command could do was *act* on that
choice, and both of them then gave advice that could not be followed.

`/worldpack world <pack> use <name>` said "it loads on the next switch to this pack", and then
`/worldpack switch <pack>` answered **"is already what this server is running. Nothing to do."** So an
operator who made a world for the pack they were currently playing had recorded the choice and had no
way on earth to act on it.

The guard asked the wrong question. `LoadoutApplier.matchesDisk` answers *"are these the loaded
mods"* - which is right for "which pack is loaded" and wrong for "is there anything to switch". A
pack given a new world has exactly the right jars and the wrong world, and a switch is precisely what
fixes that.

`ServerWorlds.isLive` now answers the second question - mods **and** world - and the two switch
guards, the command and the chest/menu action, both use it. Nothing else changed: `PendingPlan` has
counted a level-only change as a real plan since packs learned to own worlds, so a switch with no
renames already worked end to end. It was only ever unreachable.

A world-only switch says so, because "switching modpack" over an unchanged mod set reads like a bug:

```
Same mods, different world: no jar is renamed, the server just restarts into 'marconi2'.
```

And neither renderer gives advice that cannot be followed any more. When the pack is the loaded
one, `/worldpack world <pack> use` names the command that boots into the world and the worlds screen
names the gesture - "go back and click it to restart into 'marconi2'" - instead of both pointing at a
switch that would have been refused.

## 0.4.0TC-12 - a jar cannot install itself any more

Stop the server, drop a jar into `mods/`, start it again. WorldPack was not involved at any point:
no plan was written, so the agent had nothing to apply and the loader simply loaded whatever was
enabled. That is the path a **client-only jar** takes onto a dedicated server, and the result is a
crash at boot naming a mod nobody chose to install there.

Now a jar WorldPack has never seen does not get to load until somebody says so. Nothing is deleted -
it is renamed to `.jar.disabled`, the same reversible thing a pack switch does.

### The premain is the only moment that exists

On a server the fix has to happen **before the loader scans `mods/`**, which means the `-javaagent`
and nothing else. So the work is split down the middle:

| Half | Where it runs | What it does |
|---|---|---|
| `core.NewJars` | in the game, with the real scanner and the real pack files | decides what is known and writes it down |
| `loader.JarLedger` | in the premain, on a bare classpath | lists a directory, compares strings, renames |

`config/worldpack/known-jars.txt` is the whole interface: known file names, known mod ids, and the
on/off switch, because the premain has no JSON parser to read `server-settings.json` with.

### Three rules, each of which is a disaster it avoids

- **No ledger means park nothing.** On the first start after installing WorldPack every jar is
  new, and acting on that would disable the entire modpack.
- **A jar with no `mods.toml` is never parked.** Measured against the real packs in this repo's
  testing, the jars with no manifest are `kotlinforforge`, `ScalableCatsForce`, `JCPlugin` and
  `lazyyyyy` - language providers and coremod plugins, every one of them load-bearing. An id-based
  rule with no exemption removes them all.
- **A known mod id keeps a new file name.** `create-0.5.1.jar` becoming `create-0.5.2.jar` is an
  update, not an arrival. Identity is the mod id, exactly as it is inside a pack.

### `/worldpack adopt`

Bare, it lists what was parked; `confirm` turns it back on. Two steps because reading the names *is*
the feature - `/worldpack clientmods` will say what it can about whether they belong on a server.
Set `parkNewJars` to false in `server-settings.json` for a server whose mods are managed by
something else entirely.

### The client gets the same thing one launch later, and this is honest about why

A client has no agent. By the time any mod code runs, the loader has already scanned `mods/`, already
loaded the new jar, and on Windows is holding the file open - a rename fails outright. So a jar added
to a client is **active for the single session in which it is first seen**, and disabled from the
next launch, applied on the way out by the same helper process a pack switch uses.

Add mods, start the game once, restart: they are off, and you can put them in a pack. On a client
that one session is cosmetic; the crash it prevents was only ever a server problem.

## 0.4.0TC-11 - client-only mod detection, and a heuristic thrown away for being wrong

A client-only mod in a dedicated server's `mods/` is a crash at boot, and a `.worldpack` exported
from a client is full of them. Parking one was never the hard part - that is the jar rename WorldPack
already does. Knowing **which** is the hard part, and it turns out to be a question about evidence.

`/worldpack clientmods` lists them, and both menus mark them on the row.

### Knowing versus guessing, said in the wording

Four verdicts, not a boolean, because presenting a fact and a guess the same way is how somebody
parks a mod their server needed:

| Verdict | Means |
|---|---|
| `[known]` | The mod declares `clientSideOnly = true`. The loader's own answer. |
| `[suspected]` | Every dependency it declares is `side="CLIENT"` and none is two-sided. |
| two-sided | It declares a dependency that applies on a server, so it expects to run on one. |
| unknown | Nothing declared. **Not the same as server-safe.** |

The command prints no "server-safe" list at all, and that omission is deliberate. Most mods declare
nothing; saying they are safe would be the most damaging thing it could do.

### The first heuristic was measured, and thrown away

Tier 1 alone is nearly useless: across **573 real 1.20.1 jars, exactly six** declare `clientSideOnly`
- and Embeddium, the mod anybody would name first, is not one of them.

The planned tier 2 was "a mixin config with only a client block". It was written, run over those 573
jars, and **deleted**: it flagged 63 of them, including Jade, Psi, CodeChickenLib and
HostileNeuralNetworks. None of those are client-only - plenty of two-sided mods simply have no
server-side mixins. Shipping it would have taught operators to ignore the warning, which is worse
than having no warning.

What replaced it is the **sides of the dependencies the mod declares**, which mods fill in far more
often and much more honestly. Embeddium declares every dependency `side="CLIENT"`; JEI declares
`side="BOTH"` for Forge and Minecraft. Measured on the same corpora it flags 16 of 573 on Forge and
18 of 244 on NeoForge - Sodium, Iris, Controlling, ImmediatelyFast, BetterAdvancements, entity
texture/model features and so on. The only arguable one is AppleSkin, which does genuinely declare
its single dependency as `side="CLIENT"`, so the report is repeating the mod rather than inventing
anything.

**It catches Embeddium. It does not flag JEI.** Those were the two to get right.

### What it still cannot do

It reads what is declared, so a mod that declares nothing is invisible to it, and no cleverness in
this file changes that. The only fully reliable tier remains the one that observes instead of
predicting - boot, read the crash, park the mod it names, remember it
and still wants a retry cap before it is built.

On NeoForge there is no `clientSideOnly` key at all: a mod's own dist lives only in the
`@Mod(dist = ...)` annotation, which cannot be read from a jar the loader has not loaded. So that
tree gets the dependency tier only, and the code says so rather than quietly doing less.

### It reports, it does not act

Nothing is parked automatically. Parking is still a pack edit and still takes effect on the next
switch. This adds the information that was missing, and leaves the decision where it was.

## 0.4.0TC-10 - many worlds in a pack, deleting one, and saying what is loaded

### A pack holds as many worlds as you like

It always could, and nothing said so. Ownership lives in each save's own record - which is what makes
it survive being copied to another server - and `serverWorld` is only **which of them boots**. Binding
a second world to a pack never unbound the first, so packs with several worlds already existed; there
was just no way to see them, and every message said "the world" as though there were one.

So the distinction is now made properly everywhere: a pack **owns** worlds and **plays** one of them.

- `/worldpack world <pack>` lists them all, marks the one it plays and the one that is live, and
  says how many mods each has booted with.
- `use` picks which to play. It takes effect on the next restart, exactly like a pack switch,
  because it *is* the same restart - `level-name` is read once at startup.
- `new` adds another instead of replacing anything.
- Both menus group the list: this pack's worlds first, everything else on the server after.

Two worlds in one pack is a useful shape. The same mods, one world for the season and one to
experiment in, and moving between them costs a restart and no mod changes at all.

### Deleting a world

The one thing here that destroys something unrecoverable, so it is the most guarded code in the mod.
`/worldpack world <pack> delete <name>` prints what the world is and what it has booted with and
changes nothing; adding `confirm` does it. In either menu it is a right click on the world, and then
a confirmation screen that names the mods it has run.

What it refuses, before any confirmation is even offered:

- **the live world**, outright and with no override - the server has it open and is still writing to
  it;
- anything whose resolved path is not a directory sitting **directly in the server folder**, whatever
  the name looked like;
- a **symlink**, because deleting one would really delete whatever it points at. The walk that does
  the deleting does not follow links either;
- anything that does not look like a world at all.

Afterwards, every pack that played it is unpointed and falls back to another world it owns, or to
none - so a delete can never leave a pack aimed at a folder that is not there, which would have
turned one deleted world into a pack that fails to switch without saying why.

Nothing deletes a world as a side effect. Not an empty one, not an unclaimed one, and not as cleanup
when a pack is removed. It happens because somebody named that world, twice.

### `/worldpack` and `/worldpack list` say what is running

The obvious omission, now that there is more than one of everything:

```
Loaded pack    pack2
Loaded world   world_creative

3 pack(s):
  pack1    8 mod(s)   world1
* pack2    10 mod(s)  world_creative +1 more
  vanilla  2 mod(s)   no world
```

"Loaded pack" is not the pack we last switched to - that is a plan, and a plan can fail. It compares
each pack's mod set against the jars in `mods/` as they are **now**, which stays true after a switch
that half-applied or after somebody edited the folder by hand. It is the same test the menu uses to
draw its live marker, so the two cannot disagree.

## 0.4.0TC-9 - a switch waits long enough that the panel will actually restart the server

Switching two packs back to back left the server **offline**:

```
[Pterodactyl Daemon]: ---------- Detected server process in a crashed state! ----------
[Pterodactyl Daemon]: Exit code: 0
[Pterodactyl Daemon]: Out of memory: false
[Pterodactyl Daemon]: Aborting automatic restart, last crash occurred less than 60 seconds ago
```

Nothing crashed - the exit code is 0, which is the clean stop WorldPack asked for. But a panel did
not ask for that exit, so it counts it as a crash, and every panel has crash-loop protection.
Pterodactyl's refuses an automatic restart when the previous exit was under 60 seconds ago. So two
switches close together do not buy two restarts; they buy one restart and then a server that stays
down until somebody presses Start.

**This is the whole switch mechanism turned against itself.** WorldPack's switch is "stop cleanly and
let the supervisor bring you back" - the four-decisions design says so - and it depends entirely on
the supervisor being willing.

### The empty-server case was the one that hit it

`switchCountdownSeconds` was already skipped when nobody is online: no players means nobody to warn,
and a countdown would only delay the operator. That is right for what it was for, and it removed the
only gap there was - on an empty server two switches could exit seconds apart. An empty server is
also exactly when an operator is trying packs back to back, so the case that most needed a delay had
none.

### `switchCooldownSeconds`, default 90

A switch now holds the stop until the process has been up long enough for the panel to treat the exit
as an isolated one. 90 seconds, comfortably clear of the 60 that trips Pterodactyl, with room for a
slow boot. `0` turns it off, for a supervisor with no crash-loop protection at all.

Measured from **JVM start**, via `RuntimeMXBean.getUptime()`, rather than from the last switch. It is
the earliest moment this process can know about, it is conservative (the real gap between exits also
includes the restart delay and the boot), and it makes the guard hold across restarts without storing
a timestamp anywhere - the next JVM starts its own clock, which is the clock that matters.

It is not silent. The console is told what is happening and why, because "why is this taking 78
seconds" is a question worth answering before it is asked:

> Holding the switch for 78s: this server has only been up 12s, and a panel that sees two exits close
> together refuses to restart the second one - Pterodactyl aborts an automatic restart when the last
> exit was under 60s ago. /worldpack cancel to stop waiting.

Players are not told any of that - it broadcasts only the ordinary countdown. The panel is the
operator's problem, not theirs.

## 0.4.0TC-8 - a switch that stops the server makes sure it actually stops

A pack switch is a restart, and every part of it depends on the process **ending**. A shutdown that
wedges does not make the switch slow - it strands the machine. The panel still reads "running",
whatever normally restarts the server never does, and the operator's only move is to kill it by hand,
which is exactly the state that makes a switch impossible to test.

That happened on a real server, twice, and neither time was it WorldPack's own bug:

```
ThreadedAnvilChunkStorage: All dimensions are saved
[VR DEBUG] World unload -> reset totale sistemi   (x3)
<nothing, forever>
```

The missing next line is the diagnosis. Forge logs `Unloading configs type SERVER` immediately after
the level-close loop, so a log that stops **before** it means the server thread is still inside
`stopServer()` - parked in `ServerLevel.close()`, which blocks on the chunk-IO mailbox draining -
rather than a stray thread keeping an otherwise-finished JVM alive. Those two look identical from
outside and want completely different fixes, and the one log line tells them apart.

### `ExitWatchdog`

So when WorldPack stops a server itself, it now arms a timer. If the process is still alive
`forceExitAfterSeconds` later (default **180**, `0` disables it), it logs every thread still running
and halts.

Three things keep this from being a blunt instrument:

- **It is only ever armed for a switch WorldPack started.** An ordinary `/stop` is never touched. A
  slow save on a big world is normal, and a mod that force-exits somebody else's shutdown is worse
  than one that occasionally hangs.
- **The timer thread is a daemon**, which is the whole safety argument: if the shutdown finishes
  normally the JVM exits and the thread dies with it, silently, having done nothing. It can only run
  in a process that has already refused to end.
- **It says why, every time.** Before halting it dumps the stack of every thread still alive, locks
  included. A `Server thread` parked inside `close()` means the shutdown wedged; a non-daemon thread
  elsewhere means a mod left a pool open. A hang that force-exits silently is a hang nobody ever
  fixes - this way the next one arrives already diagnosed, in the server's own log, with no need to
  catch it live with `jstack`.

The comparison to make is not "halt versus a clean exit". It is "halt after a stated timeout, with a
thread dump" versus "an operator killing it by hand at a moment nobody chose, with nothing recorded".

Both branches were tested directly: a clean exit is unaffected and instant, and a deliberately wedged
non-daemon `Server thread` produces the dump naming the exact frame it is parked in, then halts.

## 0.4.0TC-7 - a real menu for a matching client, and two crashes from the first live switch

### The menu picks its renderer

`/worldpack menu` now looks at who is asking. A client running the same build of WorldPack gets a
real screen - a scrolling list, a filter box that matches mod ids as well as names, tooltips, and a
proper text field for naming things. Everybody else gets the chest, exactly as before, including a
client with nothing installed at all.

Neither is a reimplementation of the other. `server.ui.UiModel` describes a screen as plain data,
`UiBuilder` produces it and `UiActions` decides what a click means; `ChestUi` and `OperatorScreen`
only draw. Every rule - permission, protected jars, read-only presets, a blocked switch, a pack whose
mods no longer match disk - is checked in `UiActions`, on the server, after re-reading the disk, on
every single action. A greyed-out row is a courtesy to the human, not a control: the client can name
any pack, any jar and any verb, on a screen it was never shown, and gets the same answer either way.

### The channel version is not the mod version, and that is the whole design

The obvious way to do this is to register the network channel at the mod's version and let the loader
sort out who matches. **That is a lockout, on both loaders.** An optional channel is only forgiven
when it is *missing* from one side; when both sides have it and the versions differ, negotiation
fails and the connection is **refused**. NeoForge collects that into `failureReasons`;
Forge 1.20.1's `acceptMissingOr(v)` is `versionCheck.or(ABSENT).or(ACCEPTVANILLA)`, and a different
version is in none of those.

So updating WorldPack on a server would have kicked every player still on the old build - much worse
than the chest menu they would otherwise have got. Instead the channel carries a `PROTOCOL` number
that changes only when the wire format does, registered optional so a client without WorldPack joins
normally, and the mod versions are compared inside our own `hello`, where a mismatch quietly means
"chest menu for this player".

A player who has not answered `hello` yet gets the chest. That is a real race - the greeting is a
round trip and a player can open the menu the instant they join - and the chest is the right thing to
lose it to, because it always works.

### The agent could not load a class it needed

**A switch on a live server silently did nothing.** The premain died with

```
[WorldPack agent] failed, so no jars were switched:
java.lang.NoClassDefFoundError: com/example/worldpack/core/ServerProperties
```

so the plan stayed on disk, the mod applied it late, noticed the disk was ahead of the running JVM
and refused to start - which is the designed fallback doing its job, several steps after the thing
that actually broke.

0.4.0TC-6 gave `PendingPlan` a reference to `core.ServerProperties` to write `level-name`, but the
`agentJar` task packages only `agent/**` and `loader/**`. `core.TomlDocument` had been missing the
same way for longer and simply had not been reached yet. Both are now packaged - named one at a time,
never by a `core/**` wildcard, because most of `core` touches Minecraft and none of that may go on
the system class path.

The list is hand-written, so it will go stale again. `agentJar` now reads the finished jar back and
fails the build if any class in it names a WorldPack class the jar does not contain. It reads
constant pools rather than import lines, so transitive references count too. It was confirmed to
catch exactly the bug that shipped.

### The step that protected the save was the step killing it

```
A single server tick took 60.00 seconds (should be max 0.05)
Considering it to be crashed, server will forcibly shutdown.
    at com.example.worldpack.server.PackSwitcher.finish(PackSwitcher.java:155)
```

`finish` called `server.saveEverything(true, true, true)` before stopping, on the server thread,
inside a tick. On a real world that takes longer than the watchdog's 60 seconds - and the watchdog's
response is `System.exit(1)` with a `Runtime.halt(1)` ten seconds behind it, in the middle of the
save it was waiting on.

The call is gone. `halt()` sets `running = false` first and `ServerWatchdog`'s loop is
`while (server.isRunning())`, so the ordinary shutdown that follows is not watched at all - which is
why a vanilla server may take minutes to stop without being killed. That shutdown is also a strictly
better save than the one removed: it saves the player list, drains outstanding chunk work in a loop,
calls `saveAllChunks` with flush, and then `close()`s every level. Players are still kicked first,
with a reason naming the pack, so nobody reads "Server closed" and wonders.

## 0.4.0TC-6 - a pack owns its world (ServerPack, phase 5)

A dedicated server serves **one** world. `level-name` in `server.properties` picks it, read once at
startup, so "change world" and "restart" are the same sentence - and a pack switch is already a
restart. So on a server a pack now owns a world, and switching pack switches world on that same
restart.

### A world is built out of the mods it was made with

That sentence is the whole design. A save's chunks hold their blocks and its entities hold their
data, and the mod that defined them is the only thing that can read them back. Load it under a pack
missing that mod and the content does not come back when the mod does - the server has already
rewritten those chunks without it.

So the binding is deliberate in both directions:

- **A pack with no world refuses to be switched to.** Inheriting whatever world happens to be loaded
  would hand a save to a mod set nobody chose for it, which is the one outcome worth refusing over.
- **Taking a world from another pack has to be confirmed**, with the mods that world has actually
  booted with (`everLoadedMods`) named first. Not counted - named.
- **A copy of a pack gets no world.** Two packs pointing at one folder is the exact accident the
  field exists to prevent.
- **The first pack made on a server adopts the world that is running**, so it is not born unable to
  be used. Every pack after that starts with none.
- **Nothing anywhere deletes a world.** Not an empty one, and not as cleanup.

`/worldpack world` lists the folders and who claims them; `world <pack> new <name>` makes an empty
folder and gives it to the pack (empty is all it takes - the server generates into it); `world <pack>
use <name> [confirm]` moves one. In the menu it is a screen beside the mod list, because "which mods"
and "which world" are two halves of one decision.

### `core` stops assuming `saves/<id>`

The last client-shaped assumption in `core`, and a quiet one: `Storage` read every world record from
`saves/<levelId>` and wrote it back there. A server has no `saves/` folder at all - its world sits in
the server root under whatever name `server.properties` gives it. So on a server the records were
read from a folder that does not exist and written to one that never would, failing silently in both
directions.

`CoreConfig.installWorldFolder` is how it is fixed, and it follows the rule the rest of `CoreConfig`
already enforces: `core` is **told** where worlds live by whichever entrypoint is running, rather
than asking which side it is on.

### The running server cannot be the one to write `level-name`

A dedicated server saves `server.properties` as it shuts down, so anything the game writes there
during a switch is liable to be overwritten on the way out. The world name therefore travels **in
the plan**, and the agent applies it in the next JVM - after the old server is gone and before the
new one has read anything. The one moment that file belongs to nobody else.

`ServerProperties` edits one key and leaves every other byte alone, because that file is the server
owner's and is usually commented by hand; `java.util.Properties` would reformat the lot. It is plain
Java with no logger, because the agent runs it before Minecraft exists.

It also refuses a list of keys outright, whoever asks: `online-mode`, `server-port`, `server-ip`,
the RCON and query settings, the permission levels, the whitelist. A pack is a set of mods. A pack
that could set `online-mode=false` is a pack that turns off authentication for everyone.

### Smaller things

- A missing world folder **stops** the switch rather than being created. A server points at a name
  that is not there by generating a brand new empty world under it, which looks exactly like the old
  one having been deleted.
- World names are **validated, not sanitised**. Quietly correcting a name would point the server at
  a different folder, and see above for what happens then.

## 0.4.0TC-5 - an operator menu you can click (ServerPack, phase 4)

Everything `/worldpack` could do, in a chest.

### Why a chest, and not a screen

A `Screen` is client code. A custom `MenuType` is an id a vanilla client has never heard of. A
custom packet needs a mod on the other end. An operator menu that required every operator to install
a matching build would be a worse answer than the commands it replaced.

A **chest** is the one rich interface a vanilla client already knows how to draw. `GENERIC_9x6` is
54 slots of item icons with hover text, opened by the server, clicked by anybody - Bedrock clients
through a proxy included. The items are labels, not items: `WorldPackMenu.clicked` never calls
`super`, so nothing is ever picked up, moved or lost.

Text entry was the hole in that, and an **anvil** is the way out - the only vanilla container with a
text field. Every keystroke arrives as the ordinary `ServerboundRenameItemPacket`, so `NameMenu`
reads a typed name without a mod, a packet or a screen of its own.

### What is in it

Packs as a grid: ender chest for the live one, chest for one you can switch to, barrier for one that
would not work. Left click switches (through a confirmation), right click opens its mods. The mod
screen is a jar per slot, lime for in and grey for out, bedrock for one nothing may ever park;
clicking edits the pack and renames nothing. New pack, copy, rename and delete are all in there, and
all of them are commands too.

### Fixed, from the first live test

- **WorldPack itself could be switched off.** The mod screen was asking `LoadoutProfile.pinned`,
  which is *version* pinning - "this pack wants that jar file for this id" - where it meant
  `LoadoutApplier.isProtected`, "nothing may ever park this". They read alike and mean opposite
  kinds of thing.
- **Clicked items stuck to the cursor**, and pages did not redraw. The resync was being sent to the
  menu the click arrived on, and opening a new screen had already replaced it; a packet with a stale
  container id is dropped. It has to target whatever the player is holding *now*.
- **The anvil minted a real named book.** Vanilla moves the result onto the cursor before `onTake`
  runs, and a cursor item is handed to the player when the screen closes. The fix is to intercept the
  click entirely rather than to clean up after it.

### The agent installs itself

`/worldpack agent install confirm` writes the argfile, and the first version of that wrote one
reconstructed from `java.class.path` and `sun.java.command` - which put a real server into a crash
loop on `Could not find or load main class cpw.mods.bootstraplauncher.BootstrapLauncher`. **A running
JVM cannot see the command that started it.** `getInputArguments()` omits whatever the launcher
consumed, `java.class.path` omits the module path, and neither shows an expanded argfile.

The version that works does not reconstruct anything: it copies the argfile the loader's own
installer generated at `libraries/<vendor>/<version>/unix_args.txt`, prepends `-javaagent:`, and
**refuses** when it cannot find one. Guessing a start command is not a thing to be clever about.

## 0.4.0TC-4 - /worldpack (ServerPack, phase 3)

A server can now be driven without touching a file by hand. `/worldpack` from the console or from in
game: list packs, inspect one, make one from what is loaded, switch, cancel, and set who is allowed
to do any of it.

### Switching, with the players treated as people

`/worldpack switch <pack>` announces it, counts down (30s by default), writes the plan, saves the
world, kicks everyone with a message naming the pack, and stops the server cleanly. The supervisor
brings it back and the agent applies the switch before the loader looks at `mods/`.

The order of those steps is the design:

- **The plan is written before anyone is kicked**, so a plan that cannot be written aborts a switch
  that has not yet cost anybody anything.
- **The save finishes before the stop.** Losing chunks would be far worse than any inconvenience a
  countdown causes.
- **`halt`, never `System.exit`** - halting runs the ordinary shutdown; exiting skips all of it.

A switch to the pack already on disk is refused, and so is one whose dependency check comes back
BLOCKING - taking the server down and bringing it back broken, with players kicked for nothing, is
the outcome that check exists to prevent.

### Access control

Three modes, all editable in game and all stored in `config/worldpack/server-settings.json`:
`console_only`, `operators` (the default), and `allowlist`. The console is never restricted.

`allowlist` deliberately means *only* the listed players, even if they are operators - that is the
only thing it offers over `operators`. Turning it on with an empty list says so rather than looking
broken.

### Fixed: every server command crashed on the client config

The first `/worldpack info` on a real server died with **"Cannot get config value before config is
loaded"**. Four places in `core` read `WPConfig` directly, and that is a `ModConfig.Type.CLIENT`
spec - a dedicated server never loads one.

This is the rule `Side` was introduced to enforce, and `Side` could not catch it: the code was not
*asking* which side it was on, it was quietly *assuming*. So the rule now has a second half, and
`core.CoreConfig` is how it is kept: one-sided values arrive from whichever entrypoint is running,
as suppliers so a config edit still takes effect at once. The defaults are the safe answers rather
than the client's - a side that forgets to install its values gets a mod that does less than it
should, not one that renames jars it should not have touched.

Worth noting where it surfaced: not at startup, where anyone would have found it, but the first time
an operator used the mod.

### The agent jar stopped being versioned

`worldpack-agent-forge-1.20.1-0.4.0TC-3.jar` became `worldpack-agent-forge-1.20.1.jar`. The version
was never a decision - it was Gradle's default `archiveVersion`, and the comment on the task says
what actually mattered about that name, which was the *loader* in it.

It had to go, because that file name is typed into `user_jvm_args.txt`: a file the mod cannot edit,
that most panels show as one text box, and that nobody thinks about again after the first time. A
name that changed every release would mean every update quietly breaking the start command - and a
`-javaagent:` path pointing at a file that is gone does not degrade gracefully. The JVM refuses to
start at all:

```
Error occurred during initialization of VM
agent library failed to init: instrument
```

Which arrives with no mention of WorldPack, Minecraft, or mods. Updating is now "replace the jar",
and the start command is written once.

The cost is that a stale agent is now possible and invisible, so the agent reads its own
`Implementation-Version` and publishes it as the value of the `worldpack.agent` property instead of
a bare `1`. The mod compares it at startup and warns, naming the exact file to replace. A warning
rather than a refusal - the versions differing is not proof of a problem, and taking a server down
over a usually-harmless mismatch would be worse than the bug it guards against.

### Also

- `DependencyChecker.check` takes a `Side`, and `ModDependency.appliesTo(Side)` replaces
  `appliesToClient()`. A CLIENT-side dependency cannot break a server, and reporting one would be a
  false alarm on every graphics library in the pack.
- `LoadoutApplier.schedule(..., spawnHelper, after)` lets a server write a plan without starting the
  client's helper process, which on a server would fight its supervisor.
- `ServerSettings.protectedMods` - the server's answer to the client's protected list. A server needs
  it more: the jar keeping it reachable at all, a permissions mod or a proxy bridge, is exactly the
  one a pack built on a client would not have listed.
- The NeoForge tree gained a `-PnoAgent` switch and both gained a `server` run config.

### Verified

Driven over RCON against a live dedicated server, because Gradle does not forward stdin to
`runServer`: status, list, create, info, switch, cancel and every access sub-command, plus the
refusal paths (unknown pack, duplicate name, switching to what is already loaded).

The full loop end to end: `switch` announced and halted the server, the restart's agent renamed
`wp-beta.jar` to `.disabled` before the loader ran, and `info` then reported the new pack as the one
on disk and the old one as needing a switch.

## 0.4.0TC-3 - a server can switch packs (ServerPack, phase 2)

The agent. A second, tiny jar that runs on the JVM's `-javaagent` flag, applies a pending plan
before the loader has looked at `mods/`, and gets out of the way.

Nothing on a server *creates* a plan yet - that is phase 3. What exists now is the mechanism that
makes a switch possible at all, and the honest fallback for when it is not installed.

### Why an agent and not the helper the client uses

The client writes a plan, spawns a helper process, and quits; the helper waits for the game's PID to
die, renames the jars, and starts the game again. That is safe on a client because nothing else is
trying to start the game.

A server always has something else trying to start it - `start.sh`, systemd, Docker, a panel. A
detached helper there would detach the server from its supervisor (the panel reads "offline", the
console loses stdin and with it every command an operator has), collide with a restart-on-exit
wrapper, and worst of all **race** it: the wrapper can bring the server back up while the renames
are still running, which is the half-applied rename set this mod exists to avoid.

`premain` removes the race instead of narrowing it. It runs before BootstrapLauncher - so before
`mods/` is scanned or a jar is held open - in the JVM that is about to use the result. No second
process, nothing to synchronise with, and the server just stops and lets whatever normally restarts
it do so.

### Installing it without touching the startup command

Most hosts do not let you edit the java command, and that turns out not to matter. Forge and
NeoForge servers launch through a **Java argfile** - `@user_jvm_args.txt`, or `@unix_args.txt` on
panel-generated startups - which is a plain text file of JVM options that the launcher expands as
though they had been typed. Any host with a file manager can add:

```
-javaagent:worldpack-agent-<loader>-<mc>-<version>.jar
```

Verified rather than assumed: `java @argfile` carrying that line runs the agent and applies a plan.

### When it is not installed

The switch still happens, and costs one more restart. The mod applies the plan late, sees that the
disk is now ahead of the JVM that already scanned `mods/`, and **refuses to start** - because the
alternative is letting players into a world running the mod set the switch was meant to replace,
which is how a save loses the content of a mod that is no longer loaded. The next start comes up
correctly, and it cannot loop: the plan is consumed before the refusal.

The startup warning names the exact line to add, and says which file to put it in.

### Fixed before it shipped: the two agent jars had the same name

Both trees emitted `worldpack-agent-<version>.jar`. They are not interchangeable - they are compiled
for different Java versions - and the wrong one stops a server with an `UnsupportedClassVersionError`
raised by the class loader, before the agent's own error handling exists to catch it. They are now
named per loader, like the mod jars.

### Verified

- Agent present, plan pending: the agent's banner prints **above every loader line**, the jar is
  renamed, the plan is consumed, and the mod logs `WorldPack agent is active`. Server reaches
  `Done`.
- `java @argfile` with the flag: agent runs, plan applied.
- Agent absent (`gradlew runServer -PnoAgent`): the warning names the fix, the plan is applied late,
  and the server refuses to start with a message saying to start it again. It does.
- The agent jar contains four entries and **references no Minecraft, NeoForge or ModLauncher class
  at all**, checked by disassembling every class in it.

## 0.4.0TC-2 - the mod loads on a dedicated server (ServerPack, phase 1)

Groundwork, not a feature. WorldPack is no longer client-only: a dedicated server loads it, logs
one line saying it manages nothing yet, and carries on. Nothing about the client changes.

This is the first phase of **ServerPack** - WorldPack for servers, the same packs and worlds driven
from a console and an operator menu.

### What changed

`clientSideOnly=true` is gone from the Forge manifest and `dist = Dist.CLIENT` from the NeoForge
`@Mod`. Both dependencies moved from `side="CLIENT"` to `side="BOTH"`.

`displayTest="IGNORE_ALL_VERSION"` **stayed**, and the manifests now say why in a comment: it is not
leftover client-only plumbing, it is what stops a server refusing a client over a mod-list mismatch.
Dropping it as cleanup would lock players out of servers they can join today.

The client wiring moved into a new `client.WorldPackClient`, and the startup work that touches no
client class stayed behind in `WorldPackMod.bootClientSide()`.

### Why that is a new class and not an `if`

Naming a client-only class in the body of a method a dedicated server executes is enough for the
JVM verifier to resolve it, and the mod dies at boot with a `NoClassDefFoundError` on a class the
server was never going to call. So `if (dist == CLIENT) WorldPackClient.init(ctx)` is the bug, not
the fix - the guard has to put a class boundary between the two.

The two loaders get there differently, and it is not a style choice:

- **Forge 1.20.1** has no `dist()` on `@Mod`, so it uses `DistExecutor.unsafeRunWhenOn`, whose
  `Supplier<Runnable>` keeps the class name inside a lambda a server never builds. Verified with
  `javap -c`: `WorldPackClient` appears only in `lambda$new$0`, never in the constructor.
- **NeoForge 1.21.1** has removed `DistExecutor` entirely, and instead lets a mod have several
  `@Mod` entrypoints. `WorldPackClient` carries `dist = Dist.CLIENT` and is simply not constructed
  on a server.

The CLIENT config registration moved with it. A dedicated server never loads a
`ModConfig.Type.CLIENT` spec, so leaving that in the common entrypoint would have made every later
`WPConfig` read throw on a server instead of returning a default.

### Verified

Both dedicated servers reach `Done (…)! For help, type "help"` with WorldPack loaded and no
`NoClassDefFoundError`; the NeoForge server log never mentions `WorldPackClient` at all. Both
clients still log `WorldPack ready (N mod(s) loaded)` followed by the automatic-relaunch check,
which only runs if the config was registered and the setup listener fired.

The NeoForge tree gained a `server` run config, which it had never had. "It compiles" is not
evidence a two-sided mod loads.

## 0.4.0TC-1 - folders, a reload button, worlds in the file, and settings you can actually edit

Five things, four of which existed only as "edit the JSON by hand" and one of which existed only as
"quit and use your launcher".

### Fixed: nesting was reachable and invisible

The "use / to nest" hint existed only in `GroupEditScreen`, which nothing in the mod opens. The two
screens that actually set a group showed a bare **Group** label, which gives nobody a reason to type
a slash into it - so the feature shipped and could not be found.

Both now say `(use / to nest)` beside the label, and the **Pick** button has a tooltip spelling out
an example. Beside the label rather than under the box, because on both screens the row under the
group field is a button - which is what the last stray line of text on that screen collided with.

### Fixed: the world settings screen drew on top of itself

The video summary line - `render 12  sim 12  fov 70  graphics fancy` - was placed at y=156 to sit
under a row at y=148, which is to say on top of the Icon button. The two halves of that screen were
measured from opposite edges and only lined up at one window height.

The line is gone rather than moved. It dates from when the only control was an on/off toggle and the
numbers were otherwise invisible; the editor now lists all eleven with their names, so the summary
said less than the button that opens it. The icon preview moves up beside its button, the way the
pack settings screen was already rearranged for this same collision, and the remaining hint is
anchored to the button row instead of to a fixed Y.

### Reload a pack without the launcher

`Reload` on the pack list, next to Open / Mods / Settings.

It re-applies the selected pack to whatever is in `mods/` **right now** and restarts the game, using
the same helper process a pack switch uses - write the plan, spawn the helper, quit, helper waits for
the process to die, renames, starts the game again.

The case it exists for is the one nothing else in the mod could answer: you updated a mod, or added
one by hand, or a launcher re-synced the folder, and this session is running one set of jars while
the disk holds another. Every other check in the mod compares the pack to the disk, and both of
those have moved on together, so the pack still reports "loaded now" while the game is demonstrably
running something else.

So Reload deliberately does not ask whether a switch is needed. An unchanged pack produces a plan
with no renames in it and the helper still relaunches, which is the other half of what the button is
for. Nothing here toggles mods without a restart - it *is* the restart, moved inside the game.

### Groups inside groups inside groups

A `/` in a group name now nests: `Modded/Magic/Ars` is a group inside a group inside a group. This
works at both levels, packs and worlds, because groups always did.

- **The lists are trees.** A folder row shows an arrow, its name and how many things are under it at
  any depth; clicking opens or shuts it. Collapsed state is per session and deliberately not saved -
  it is where you were looking a minute ago, not a setting.
- **The filter walks the tree**, one level per press, and keeps everything beneath what it lands on.
  Stopping at `Modded` and getting everything modded is the entire point of nesting.
- **The Pick button offers parent folders too**, via `Groups.expand`. Without that there would be no
  way to file something directly in a folder that so far holds nothing but other folders.
- **Searching flattens it.** A search asks for the rows that match, and burying them three folders
  deep - one of which may be collapsed, hiding the very row that matched - is not an answer.
- **Nothing about the storage format changed.** An old one-level group is a path of length one, so
  no file needs migrating. Values are normalised on the way in, so `Modded / Magic ` and
  `Modded/Magic` are one folder rather than two that look alike.

Nesting sorts the list and does nothing else. In particular a child group inherits nothing from its
parent: a group has never decided which mods load, and the folder metaphor is not an invitation to
change that.

### Worlds travel in a `.worldpack`

The export screen now lists every save under the packs, with what each one weighs, and a running
total of what has been ticked. The whole save folder goes into the file (bar `session.lock`, which
belongs to whoever has the world open) and is unpacked into `saves/` on the other side.

- **Ticked one at a time, and off by default.** Everything else in the file is measured in mods; a
  save is measured in gigabytes, and one abandoned superflat can outweigh the modpack around it.
- **The world keeps its record**: its group, its video settings, and `everLoadedMods` - which is the
  one thing that cannot be worked out again later, and the thing the mod's strongest warning runs on.
- **It lands in the right pack.** A world stores its pack by name, and an imported pack may have been
  renamed on the way in to avoid a clash, so the import maps old name to new. A world whose pack was
  not in the file arrives unassigned rather than pointing at a pack that does not exist.
- **The folder name is taken if free, otherwise a free one is used.** The name you see lives in
  `level.dat`, not in the folder name, so a renamed folder still shows up under the right name and
  no NBT is touched at all.
- **A world that fails halfway is removed.** A partial save folder is not a partial world; it is one
  that crashes on open or silently loses the chunks that did not arrive, and it looks perfectly
  normal in the list.
- **Every path is checked before a byte is written.** A world is the widest hole in the format - it
  legitimately carries a whole tree of arbitrarily named files - so `escapes()` now validates each
  level id and each file inside it against `saves/`.

**Format version 1 -> 2.** A breaking bump rather than an additive one, on purpose: an older reader
would import such a file, report success, and quietly leave every world behind. Files at version 1
still import here exactly as before.

### Editing a pack instead of copying one

`Settings` on a pack now edits every field of its JSON that a player could want to change.

- **Description** has an editor at last. It was previously settable only by opening
  `profiles/<name>.json` in a text editor - which is a fine way to lose a pack to a misplaced comma,
  and not available at all to somebody playing a modpack they did not build. It is searched by the
  pack list, so it is worth having.
- **Video settings are edited field by field** in a new screen, reached from both the pack settings
  and the world settings. Capture is still there and still the fastest way to seed a set - it is now
  one button among several rather than the only thing on offer.

The old control was a toggle: one click captured every live video setting, a second threw them all
away. That is hopeless for changing one number - to lower a pack's render distance by two you had to
leave, change your own settings, come back, capture, then put your own settings back - and it is
all-or-nothing, so a pack that only wanted to pin the framerate limit ended up owning ten settings it
had no opinion about.

Each of the eleven fields is now separately editable and separately **ownable**. "Not set" is a real
state shown as such: it is the `null` that `OptionsBridge.apply` leaves alone, and it is what stops a
pack quietly taking charge of a setting nobody gave it. That is what the boxed fields have always
meant; this is the first screen that lets a player see it rather than only be subject to it.

Numbers are clamped rather than refused - typing 64 into render distance means "as far as it goes",
and an error message is a pedantic way to say 32. Booleans and choices cycle on click. An unset
number picks up the live value when you first touch it, because "what I have now, then adjust" is
what starting to manage a setting almost always means.

### Deleting a preset

Presets were exempt from Delete on the grounds that they belong to the modpack author. That holds for
*editing* one - an edit is silently undone by the next modpack update - but not for deleting:
importing three `.worldpack` files leaves a list of presets nobody wants, and "you may not tidy up
your own instance" is not a defensible position.

It now works exactly like deleting a pack: the worlds in it are released rather than deleted, and the
configs it adopted go with it, because a switch consults every pack folder on disk and an orphan
would carry on voting about the packs still in use.

**Packs copied from it are untouched.** That is not an accident of implementation: duplicating writes
a whole second file and `PackConfigs.copyPack` takes a real copy of the configs, so a copy shares
nothing with its original but a family resemblance. Which is what makes "copy the preset, then tidy
the preset away" a safe thing to do. The confirmation says the one thing that is genuinely different
about a preset: a modpack update can put it back.


## 0.3.1 - a claim the tutorial could not back up

The saved-content page ended on "No launcher can tell you this. Only a mod that was running
alongside the world knows what the world used." Removed: some launchers do track what an instance
ran, and a claim that a user can disprove in one reply costs more than the sentence was worth.

The page keeps what is true and checkable - the world records what it booted with, and switching one
of those off warns you by name - and stops there.


## 0.3.0 - WorldPack Basics

This mod is hard to explain and easy to show. "Each world has its own mods" reads as "instances",
which everybody already has, and the difference only lands once somebody watches a pack switch
happen. So it now explains itself, in six pages, three of them moving.

- **A `?` on the pack list**, top right - the button grid below is three rows of three with nothing
  to spare, and it is all about the selected pack, which this is not.
- **It opens by itself once**, on the first launch that ever reaches the pack list, and never again.
  Almost nobody clicks a question mark unprompted. The marker is
  `config/worldpack/tutorial-seen.txt`; delete it to watch again.
- Arrow keys page through it.

The pages that can be a recording are one - switching, exporting, importing. The pages that are a
fact are text: what a pack is, the saved-content warning, and that nothing is ever deleted.

### Playing a video in a game that has no video

Minecraft's texture pipeline reads PNG and nothing else, so each recording ships as a **grid of
frames on one PNG** and the screen blits a single cell at a time.

- **Duplicate frames are collapsed** and their time folded into the frame that stays, so playback
  walks a table of durations rather than assuming a frame rate. A UI recording is still for most of
  its length; without this the tutorial would be several times its size.
- **Sheets are capped at 4096px**, the smallest maximum texture size OpenGL 3.2 guarantees, and a
  clip too long for one sheet is split across several. A tutorial that renders as a black rectangle
  on older hardware is worse than one extra file.
- **Playback is on wall-clock time**, not ticks, so a clip runs at the speed it was recorded even on
  a machine busy loading something else.
- Everything fails soft: a missing or malformed sheet leaves the page showing its text without a
  picture. The tutorial is the last thing that should be able to throw on a first launch.

`tools/mksheets.py` builds the sheets from the source recordings. The jar goes from 251KB to 7.3MB,
which is the honest price of a tutorial that works offline and needs no website.

| | frames kept | sheet | size |
|---|---|---|---|
| hero | 145 of 171 | 3834x3840 | 2.85 MB |
| export | 138 of 183 | 3834x3840 | 2.01 MB |
| import | 99 of 211 | 3834x2640 | 1.92 MB |


## 0.2.14 - offering the gigabyte back

Importing never reclaims space, it only ever adds. Measured on the ATM9 export:

| | |
|---|---|
| `ATM9.worldpack` | 1114.8 MB |
| unpacked into the instance | 1269.5 MB |
| keeping both | **2384.3 MB** |

An export is 95% jars and a jar is already a compressed archive, so re-deflating it buys 11%.
Configs and shaders compress properly - to 82% and 34% - but they are the small half. The file is
very nearly the size of what it holds, and the import is slightly *larger* than the file.

- **A successful import now offers to delete the file**, naming it and its size in MB.
- Asked at that moment because that is when the copy becomes redundant, and because someone who has
  just watched a gigabyte land is already thinking about disk space.
- **Not automatic.** The file may be the only copy of a pack that no longer exists where it came
  from, or the player may still want to pass it on. The wording says both.

Two screen-flow details worth recording, because both were wrong first:

- The import ran inside a confirmation callback that then set the screen itself, so the cleanup
  question was replaced the instant it appeared. `runImport` now owns the next screen in every
  branch, and its caller sets one only when it declines to run.
- Returning to the import screen does not rebuild it: `Screen.init` runs once, guarded by
  `initialized`, so the file list would still have shown the file that had just been deleted. It is
  rebuilt explicitly with `rebuildWidgets`, which also keeps the import report on show - a fresh
  `ImportScreen` would have thrown it away.


## 0.2.13 - a forged name no longer buys silence

0.2.12 let an import skip its confirmation when the file's author matched the player's own account.
That was wrong, and it was wrong in the one direction that matters.

A profile name and id are **public** - any name lookup site hands both over. So "made by you" is the
easiest field in the file to forge, and forging it was the one thing that made WorldPack stop asking.
The rule written down alongside that feature said no code path may skip a safety step because a name
matched; the code then did exactly that.

- **Every import asks now.** Nothing about the author changes whether the question appears.
- The author still changes the *wording*. A file claiming your own account gets its own message
  saying so, and saying why that is worth no more than any other claim: if you did not export it
  yourself, treat it as a stranger's.
- Offline-derived names keep their own message whether or not they match yours. An offline id is
  computed from the name, so a "match" there only means somebody typed your name in.

The author is allowed to change what the player is told. It is not allowed to change what the player
is asked.


## 0.2.12 - exports say who built them

A `.worldpack` now records the player who made it, and the import screen says so before anything is
written.

- **Every row in the import list shows "Made by ..."**, read from the manifest alone - the jars are
  never opened for it.
- **Importing a file that is not yours asks first**, and the question comes before a single byte
  lands in `mods/`. A caution shown after the jars are installed is not a caution, it is a receipt.
- **Old exports still import.** They have no author, so they read "Made by unknown (exported by an
  older version)" and go through the same confirmation. Absent is a normal state, not a corrupt one.

### Online and offline accounts are not worth the same

An offline account's name is typed in, not signed in, so "Made by Notch" from one means nothing at
all. WorldPack can tell the difference, and does not take the file's word for it:

- An offline profile id is not issued by anybody - it is
  `UUID.nameUUIDFromBytes("OfflinePlayer:" + name)`, computed on the spot. Recomputing it from the
  name in the manifest proves the case outright, and version-3 ids are caught even when the name
  beside them has been edited by hand.
- So the offline row reads **"Made by X (offline account - anyone can use that name)"**, and the
  confirmation says the same in longer words.
- **This proves offline, never online.** A launcher can report a random id next to any name it
  likes, and nothing on this side of the network can tell that from a real Mojang profile. Nothing
  in the code claims a name is verified, because nothing here can verify one.

An export that matches your own online account imports without a prompt. That is the only case that
skips it - and even a name identical to yours prompts when the id says offline, because "this one is
yours" is the single most misleading thing that screen could say.

### What is recorded

The Minecraft profile name and id, and nothing else. They are the player's public identity, the one
every server they join already sees. `User` also holds the session access token, and an export is a
file made to be handed to other people.

**None of this makes an imported jar safe, and it is not a permission check.** No code skips a step
because a name matched; the only thing the name changes is what the player is told before deciding.
The last line of the warning is the honest one: a jar can contain anything, and no check here can
tell you otherwise.


## 0.2.11 - three ways an import went wrong, found in one screenshot

Importing ATM9 into a Modrinth instance produced a pack that said "needs a restart" after a restart,
and a mod list full of errors that contradicted the same screen a line above them. Three separate
bugs, all real.

**The export carried WorldPack itself.** A pack lists every mod it runs and this mod is one of them,
so `ATM9.worldpack` shipped `worldpack-0.2.6.jar` straight into an instance that already had a newer
one. Two jars declaring `worldpack` is a duplicate Forge will not start with, and it is also what
kept the pack list asking for a restart: the pack genuinely did not match disk, because one of the
two had to go.

- Exports no longer include this mod. The importing instance's own copy is the right one by
  definition - it is the one doing the importing.
- Imports skip it too, for the `.worldpack` files already made.

**Kotlin For Forge was loaded twice and could not be switched off.** It ships as a wrapper whose only
`mods.toml` lives inside `META-INF/jarjar/`, so it declares no mod id. WorldPack read that as "a
library, always on" - correct - but a jar with no ids cannot collide with anything, so 4.11.0 and
4.12.0 sat side by side, both marked always on, and no pack could name either to stop it.

- **A jar that declares nothing of its own is now identified by what it carries.** Two versions of a
  wrapper collide like any other duplicate and the newer one wins. Bundled ids are still kept out of
  the picture for jars that do declare their own, which is what stops a library embedded in a dozen
  unrelated jars making all of them collide.
- Version comparison falls back the same way, or two wrappers compare equal and the choice comes
  down to which file name sorts first - which is how 4.11.0 beat 4.12.0.

**"Better F2P needs kotlinforforge, which this profile turns off"** - about a jar the same screen
labelled "always on". The dependency checker built its picture of what will load by asking
`profile.wants`, which is false for every jar a pack cannot name: libraries, language providers,
anything protected. So their mods did not count as present, while the "do you have it?" question
underneath still found them. Two questions, two different answers, one contradiction on screen.

- The checker now asks `LoadoutApplier.resolve` - the code that actually decides what runs.

Not a bug: **"Artifacts needs expandability, which is not in your mods folder"** is true. ExpandAbility
is not in the source instance either, so no export could have brought it. Artifacts would not be
loading there now.


## 0.2.10 - the scan survives the session

0.2.7 gave the mod folder scan a memory cache and turned 626ms into 4ms - from the *second* open
onwards. The first press of Singleplayer in a session still read all 519 jars, and that was most of
the 416ms a rebuild was measured at afterwards.

Nothing inside a jar can change without the file changing, so there was no reason that answer had to
die with the JVM.

- **`config/worldpack/mod-scan-cache.txt`** now holds what each jar declared, keyed exactly as the
  memory cache keys it: enabled file name, size and modification time. A jar that has been updated,
  rebuilt or replaced has a different key and is read again; one that has merely been parked keeps
  its entry, because the key uses the enabled name.
- **Written only when a jar actually had to be read.** The usual case is a folder untouched since
  the last launch, and rewriting an identical 100KB file on every visit to the pack list would spend
  on disk what the cache exists to save. Written whole, through a temp file and a move, so a jar
  deleted from `mods/` leaves the file at the same moment.
- **Nested JarJar jars are still not cached, and still not read.** They stayed lazy in 0.2.8 and the
  dependency screens are still the only thing that opens them.
- A tab-separated text file rather than JSON: it is read before the first screen appears, and it is
  the sort of file a player gets told to delete when something looks wrong. Anything unparseable in
  it is dropped silently and the jar is read again - a cache must never be able to break a launch.

Measured against the reported instance's 519 jars (522 mods, 1515 dependency entries, 100KB file):

| | |
|---|---|
| reading the jars (0.2.7, cold) | 114 ms |
| reading the cache file, cold JVM | 18 ms |
| reading the cache file, warm | 3 ms |


## 0.2.9 - the alias table stops being asked a million questions

The timing line added in 0.2.8 did its job on the first report: **3496ms, 4 packs, 519 jars**, and
consistently so rather than only on the first open. Neither of the things fixed in 0.2.6 to 0.2.8 was
the remaining cost.

`LoadoutProfile.wants` asked whether a jar belongs to a pack by comparing every id the pack wants
with every id the jar declares. For a 400-mod pack against a 519-jar folder that is two hundred
thousand comparisons per pack, and each one went through the alias table, which **stat-ed
`aliases.txt` on every single lookup** - two filesystem calls each, roughly a million per rebuild.

- **The pack's ids are now reduced to their alias groups once per pass**, turning each jar into a
  couple of set lookups instead of a scan of the whole wanted list.
- **The alias table is trusted for two seconds between checks.** The file is hand-written, perhaps
  once in the life of a modpack; noticing an edit a second late costs nothing, and asking the
  filesystem whether it changed was costing everything.
- The protected-mod list is read once per pass too, rather than per jar.

Measured on the reported instance's shape - 519 jars, 400 wanted ids, 4 packs:

| | |
|---|---|
| 0.2.8 | 5198 ms |
| 0.2.9 | 0 ms |


## 0.2.8 - the pack list stops paying for an answer it never asks for

Opening the pack list read every jar in the folder, including opening each nested JarJar jar inside
them. On a 519-jar instance that is 626ms against 114ms for the mod metadata alone - and the pack
list has no use for the nested ones. Only the dependency checks ever ask what a jar carries inside
itself.

- **Nested jars are now read the first time something asks**, and remembered afterwards. Pressing
  Singleplayer pays 114ms once per session instead of 626ms; the mod editor and the missing-mod check
  pay the rest, once, on a screen where the question is the reason for being there.
- The jar is reopened at that point rather than the open one held. A scan opens every jar in the
  folder, and keeping 519 of them open against a question nobody may ask is the wrong trade.
- **The pack list now reports its own rebuild time** when it exceeds 100ms. This screen has been the
  source of three separate performance problems in as many releases, every one of them found by
  measuring rather than reasoning about it, and the next one should not need a benchmark written from
  scratch to find.

Measured on the reported instance, cumulative across 0.2.6 to 0.2.8:

| | before | after |
|---|---|---|
| pack list, per frame, per row | full disk comparison | cached value |
| mods folder scan, first open | 626 ms | 114 ms |
| mods folder scan, later opens | 626 ms | 4 ms |


## 0.2.7 - a pack's folder is the pack's, and the scan stops re-reading 519 jars

- **The mods folder was being fully re-read every time the pack list was rebuilt.** Measured on a
  519-jar instance: reading only `mods.toml` takes 114ms, but reading the manifest and opening the 81
  nested JarJar jars as well - both added in 0.2.2 - takes **626ms**. Results are now kept, keyed by
  each jar's name, size and modification time, which brings a repeat scan to **4ms**. A jar that
  changes has a different key and is read again; parking one does not re-read it, since renaming a
  jar changes nothing inside it. Entries are also enumerated rather than collected into a list, as
  most jars carry no nested jars at all.
- **A file one pack introduced stayed in effect under every other pack.** Handing a file back with no
  original to hand back to did nothing, because the restore had nothing to copy - so a config, script
  or datapack that a pack was the first to bring in simply stayed. It is now preserved into `base/`
  and taken away, so a pack that wants it can still get it back and one that does not is not quietly
  running it.
- **Folders the game reads as a set are now made to match the pack.** Every script in `kubejs/` runs
  and every button in `packmenu/` is drawn - nothing is looked up by name - so a leftover file is not
  overridden, it is simply also in effect. Reported as a doubled main menu after importing All the
  Mods 9: its buttons live in `packmenu/resources/assets/atm/`, while PackMenu had already written
  its own defaults to `.../assets/packmenu/` in the receiving instance, and both were drawn on top of
  each other. Twelve files, none of them missing - twelve too many. Such folders are now swept when a
  pack that uses them is switched to, preserving what it removes.
  `config/` and `defaultconfigs/` are deliberately exempt: a mod reads its own file there by name and
  ignores the rest, so files nobody owns are legitimately shared.
- Only folders a pack actually uses are swept. A pack owning nothing in `kubejs/` is not making a
  statement about it, and emptying it would be a strange reading of silence.


## 0.2.6 - the pack list stops guessing, and stops crawling

All three symptoms came from one screen, reported after importing All the Mods 9 into another
instance: a laggy pack list, a pack that claimed to need a restart just after being switched to, and
a menu that arrived looking like vanilla.

- **The pack list ran a full disk comparison for every row, sixty times a second.** `statusTag` is
  called from `render`, and it called `matchesDisk`, which walked and read every file the pack owns.
  With a 1266-file import that is what made the screen crawl while the game itself was fine. The
  answer is now worked out once per refresh and read from a cache thereafter.
- **"Needs a restart" could never be satisfied.** It was decided by comparing each stored file with
  the live one, and mods rewrite their configs as they load: of ATM9's 1266 files, four differed the
  moment the game finished loading - key order, stripped comments, and one value the mod refused
  outright. Restarting could not fix any of them, and the next launch reproduced them. Which pack's
  files are on disk is now **recorded when they are put there** and read back, with a fingerprint of
  the pack's stored files so that editing or adopting one still asks for the restart it really needs.
  The old file-by-file comparison has been deleted rather than kept: no amount of format-specific
  cleverness makes it able to answer that question.
- **A modpack's custom main menu now travels.** ATM9 keeps its background and buttons in a top-level
  `packmenu/` folder - 444 files, a resource pack in all but name - which no export was carrying.
  Added, along with `patchouli_books` and `global_packs`, and the folder walk is no longer capped at
  a depth that a config folder never reached but a menu does.
- **`blueprints/` is deliberately not included**, despite looking the part: MineColonies files a
  player's own saved schematics there under their username, and a pack owning that folder would swap
  one player's work out for another's on every switch.
- **New config option `extraPackRoots`** for modpacks that keep their content somewhere nobody
  anticipated, so a missing folder does not mean waiting for a release.

Note for existing instances: nothing has recorded which configs are applied yet, so a pack that owns
files will say it needs a restart once. Switching to it writes the record and settles it.


## 0.2.5 - a pack is more than its config folder

A scripted modpack keeps almost none of its behaviour in `config/`. CraftTweaker puts it in
`scripts/`, KubeJS in `kubejs/`, and until now an export carried neither - the same gap 0.2.1 closed
for configs, one folder over.

**A pack can own files anywhere a modpack keeps its behaviour.** `config`, `defaultconfigs`,
`scripts`, `kubejs`, `openloader`, `paxi` and `datapacks`. All are read at startup, so all are
restart-scoped, which is the only reason a pack can own them at all - the same argument that made
configs work. They are adopted, swapped and restored by the machinery that already existed.

**Resource packs and shader packs travel too, but are not owned.** They are live rather than
restart-scoped, several coexist happily, and they are large; swapping them on every switch would be
expensive and pointless. They are copied in once, like the jars, and never overwrite one already
there.

**A managed file is now named from the instance folder**, root included, so
`config/village_recruits/general.toml` and `scripts/recipes.zs` are both simply names. Existing
instances are migrated on first launch, driven by a marker file rather than by guessing from the
names - a mod with a `config/scripts/` folder would be indistinguishable otherwise, and guessing
wrong would move a player's settings somewhere they would never find them. A switch queued by the
older version is rewritten as well. Verified on a copy of a real instance: 576 files, none lost, each
exactly where expected.

**Large exports no longer read files whole into memory.** Jars, configs and resource packs are
streamed into the archive. A folder resource pack can be bigger than every jar put together, and the
old form would have failed on exactly the packs most worth exporting.


## 0.2.4 - an import can only write where an import should

- **A crafted `.worldpack` could write files anywhere the player can.** Every path in the archive -
  each jar's file name and each config file's relative path - came from whoever built it and was
  resolved straight against `mods/` or the pack's config folder. A manifest naming its jar
  `../../../evil.jar` walked out of the instance entirely, which is enough to drop a file into a
  startup folder or overwrite something already installed. Found by auditing the import path rather
  than in the field.
- The whole manifest is now checked before a single byte is written, and an archive naming anything
  outside those folders is refused entire. Checking as it goes would leave the instance holding part
  of an import that had already proved hostile. The same containment check guards each write as
  well.
- Jar names may not contain a path separator at all, since a jar belongs directly in `mods/`. Config
  paths may have subfolders, which real mods need, but must still resolve inside the pack's own
  folder. Verified against `../../../evil.jar`, `..\..\evil.jar`, `C:\Windows\...`, `/etc/passwd`,
  `a/../../../b.jar` and `..`, all refused, while ordinary names and nested config paths are
  unaffected.
- **This does not make an imported mod safe to run, and nothing can.** A `.worldpack` carries real
  jars, which are programs. What it now guarantees is that importing one only puts files where an
  import is supposed to put them, and that everything arrives switched off, so running it stays a
  decision the player makes.


## 0.2.3 - automatic relaunch works under the Modrinth App

Automatic relaunch had only ever been proven under CurseForge, which launches Forge directly and
injects nothing of its own. The Modrinth App does both, and the relaunch failed there in two separate
ways - silently, because the helper discarded everything it knew.

**A failed relaunch now says why.** The helper waits to see whether the game survived, and records
the exit code and error output for the game to report at the next launch. The session token is still
never written down: the helper holds the command, so it redacts that exact value rather than guessing
at what a secret looks like. Both bugs below were found with this and nothing else.

**The relaunch no longer inherits the launcher's scaffolding.** The Modrinth App attaches itself as a
`-javaagent` and starts the game through its own wrapper class, both from a jar in the system temp
folder which it deletes on exit - precisely when the relaunch runs. Agents are now dropped, alongside
the debugger arguments that already were, and the relaunch starts Forge's own declared entry point
rather than whatever class happened to start this process.

Verified on both launchers: the Modrinth App relaunches, and CurseForge still does.

A relaunch counts as failed only when the new process exits with a **non-zero** code. Staying alive
was the wrong test on its own: it called a working relaunch a failure the first time someone closed
the relaunched game inside the watch window, which is precisely what testing a switch looks like. An
orderly exit means the game started. Both real failures found this way exited with 1.

Known cost: a launcher that tracks its game through an agent will not show the relaunched game as
running. The game is unaffected, and writes its own log as normal.


## 0.2.3TC-3 - relaunch Forge, not the launcher's wrapper

- **Second layer of the Modrinth relaunch failure.** With the agent dropped, the relaunch got one
  step further and died on
  `ClassNotFoundException: com.modrinth.theseus.MinecraftLaunch`.
- **Cause:** the Modrinth App does not start Forge directly. It starts its own wrapper class, from
  the same temp jar it deletes on exit, and that wrapper then hands over to Forge. The main class was
  taken from `sun.java.command`, so the relaunch recovered the wrapper rather than the game.
- The relaunch now prefers Forge's declared entry point,
  `cpw.mods.bootstraplauncher.BootstrapLauncher`, whenever it can be resolved, falling back to
  `sun.java.command` when it cannot. Verified against the launcher's own version manifest: the entry
  point arrives on the module path with `--add-modules ALL-MODULE-PATH`, from the permanent library
  folder rather than temp, and those arguments are carried through unchanged. The program arguments
  need no adjustment, because they come from ModLauncher and are already the ones a wrapper would
  have passed on.


## 0.2.3TC-2 - the relaunch survives a launcher that cleans up after itself

- **Automatic relaunch never happened under the Modrinth App.** The switch itself was fine
  throughout: 64 arguments recovered, helper started, jars renamed, `applied.txt` written. Only the
  restart failed, and it failed silently.
- **Cause:** the Modrinth App injects itself into the game as a Java agent, from a jar it extracts
  into the system temp folder and deletes when the game exits. The relaunch copies the JVM arguments
  through verbatim, so the new JVM was told to load an agent that had just been deleted and refused
  to start at all - `Error opening zip file or JAR manifest missing`, exit code 1, before a single
  line of game log. CurseForge injects no agent, which is why this went unseen.
- `-javaagent` now joins `-agentlib:jdwp` and `-agentpath`, which were already dropped for the same
  reason: an agent belongs to the session the launcher set up, not to the game. Testing the file for
  existence would not have worked - it is still there while the command is being built.
- **Known cost:** a launcher that watches its game through an agent will not show the relaunched
  game as running. The game itself is unaffected.

## 0.2.3TC-1 - a failed relaunch says so

- **A relaunch that failed was completely silent.** `PlanRunner.start` discarded the process output
  and swallowed every exception, so three unrelated failures - the command not starting, the command
  starting and dying at once, and the command working - were indistinguishable from outside. The
  Modrinth report above could not be diagnosed at all until this existed.
- The helper now waits 20 seconds to see whether the game survived, and on failure records the exit
  code and the process's error output in `relaunch-failed.txt`. The game reports that at the next
  launch and deletes it. Error output is drained on a thread, because a full pipe would block the
  game that was just started.
- **The session token is still never written down.** The helper holds the command, so it knows the
  token exactly and removes that value from anything captured, rather than guessing at what a secret
  looks like.


## 0.2.2 - the checks stop lying about a healthy instance

Three false alarms, all with the same shape: the mod judged an instance by reading files as text and
disagreed with what Forge actually does. All three showed up at once on the first real imported
modpack, because 0.2.1 finally made imports carry enough to be worth looking at.

- **A pack said "needs a restart" for ever, and restarting could not fix it.** `matchesDisk` compared
  non-TOML config files byte for byte. Java's `Properties.store` stamps the current date into a
  comment on every save, and Oculus rewrites `oculus.properties` at startup, so the live file
  differed from the pack's copy the instant the game loaded - and the next launch wrote a new
  timestamp. `.properties` files are now compared as key and value, ignoring comments, the same way
  TOML already was. Verified against the real case: 6 keys either side, identical, one comment line
  apart.
- **Mods bundled inside another jar were reported as not installed.** Forge's JarJar loads mods from
  `META-INF/jarjar/`, and the scanner only ever read a jar's own `mods.toml` - so Effortless
  Building, which ships Flywheel and Ponder that way, was told it needed two mods the game was
  already running. Nested jars are now read too.
  Bundled ids answer `provides()` but stay out of `modIds()`, and that distinction is load-bearing:
  `mixinextras` is bundled in three jars in one ordinary modpack, and had those counted as ownership
  the one-jar-per-id rule from 0.2.0TC-14 would have switched two working mods off.
- **`${file.jarVersion}` was version-checked as a literal string.** It is the documented way to keep
  a version in one place and Forge substitutes the jar manifest's `Implementation-Version`; reading
  mods.toml as text does not. Curios declares it, so `corpsecurioscompat needs "curios" [1.20.1,),
  but you have ${file.jarVersion}` was raised as a blocking error against a dependency that was
  present and correct. The manifest is now read for it, and a version that still cannot be
  determined skips the range check instead of failing it - an unknown version was never evidence of
  a wrong one.

Audited afterwards against the instance that produced the report: every mandatory dependency
satisfied, nothing left unresolved.


## 0.2.1 — exporting an instance carries its config

- **Exporting an instance that had never used WorldPack sent the jars and nothing else.** Such an
  instance has no packs, so the export offers a synthetic one standing for "the mods currently
  switched on" — and `describe()` collected configs from `PackConfigs.managed()`, the files a pack
  has *adopted*. That pack has adopted nothing, so the manifest went out with `configOverrides: {}`
  and `wholeConfigs: []`. Importing it elsewhere reproduced the mod list exactly and every setting
  at its factory default, which for a tuned modpack is a different game: reported from a real case
  where the source instance granted free villagers, steel starting weapons and a rules book, and the
  import granted leather boots and a wooden sword.
- A pack that owns no config files now exports the whole of `config/` instead — the same set
  `PackConfigs.candidates()` offers for adoption, so our own folder and `fml.toml` stay out of it.
  A pack that *has* adopted files is unchanged: it has said what it owns, and that answer is better
  than a guess.
- Files sent this way are read from `config/` rather than from a pack copy that does not exist, and
  arrive as whole files, since without a base copy on the exporting side there is nothing to
  difference against. On import they become the pack's own configs as usual, so switching to the
  imported pack applies them and switching away restores what was here before.
- Export gained a toggle for it, defaulting to on. Sending settings is what makes an imported
  modpack the modpack; not sending them is the unusual choice and reads as one.

## 0.2.0 — per-pack configs, sharing packs between instances

First release since 0.1.0. The test-candidate entries below record how each piece arrived; this is
what the release adds.

**Configs belong to a pack.** A pack can own any file in `config/`, editable in game and editable
*before* switching to it — the pack you are not running is the one you most need to set up. Configs
swap in the same relaunch as the jars, so a switch still costs exactly one restart. A pack stores
only the settings it changed, replayed onto whatever the mod ships today, so a mod update keeps its
new defaults instead of being reverted to a months-old snapshot.

**Packs can be shared between instances.** Export writes the packs and the jars they need to one
file; import brings them in as presets, grouped under the export's name, with everything switched
off. This is what lets two modpacks live in one instance — two versions of the same mod can sit in
`mods/` because only one is ever live. A pack now resolves to at most one jar per mod id, and
imported packs pin the jars they arrived with.

**Authors can build the things they ship.** Presets are made in game rather than by hand-editing
JSON, packs can be duplicated and renamed, and video settings travel with a pack, so a Performance
pack lowers render distance rather than only removing mods.

**Worlds survive their pack.** Deleting a pack leaves its worlds intact and says so, they can be
put into another pack with both sides of the mod difference stated first, and a re-created pack of
the same name does not silently adopt them.

## 0.2.0TC-14 — one jar per mod id

- **Switching could enable two versions of the same mod, which Forge refuses to start with.** A pack
  names mod ids, and `wants()` matched every jar providing one. Normally that is one jar. Importing
  another modpack makes it two — `embeddium 0.3.30` and `0.3.31` both declare `embeddium` *and*
  `rubidium` — and both were switched on. Holding both versions is the point of this mod; running
  both is not.
- **A pack now resolves to at most one jar per mod id.** Preference is: a jar the pack pinned, then
  the newest version, then the file name so the outcome never depends on the order the folder is
  read in.
- **Protected jars go through the same funnel.** Two copies of one library would otherwise be waved
  through by the very rule that exists to keep libraries loaded.
- **Imported packs pin the jars they arrived with.** Otherwise an import would share mod ids with the
  packs already here and "newest wins" would hand it a different version of a mod than the modpack it
  came from was built against.
- **The choice is shown, not silent.** Where two jars provide one id, the mod list reports which one
  the pack will use and which it is passing over.
- Packs still store ids rather than file names; `jarFor` names a file only for ids that are genuinely
  ambiguous, and is empty for every ordinary pack.

## 0.2.0TC-13 — works alongside EasyLAN

- **The pack list could be silently replaced by another mod's world screen.** With EasyLAN installed
  the Singleplayer button opened the ordinary world list and WorldPack appeared to do nothing at all,
  despite loading correctly.
- **Cause: the two getters on `ScreenEvent.Opening`.** `getNewScreen()` is mutable and shows what
  earlier listeners have set; `getScreen()` is a final field holding the screen the event was built
  with and never changes. A listener testing `getScreen()` has a check that cannot fail, so its
  `setNewScreen` overwrites everyone before it. EasyLAN does that, and at equal priority it ran
  after us.
- **Fix: the handler now runs at `LOWEST` priority**, so it has the last word. Every mod doing this
  subclasses `SelectWorldScreen`, so the existing check still matches whatever the previous winner
  put there, and the pack list opens.
- A screen that is already the pack list is left alone, so a re-fired event cannot throw away the
  screen the player is looking at.

## 0.2.0TC-12 — moving a modpack into another instance

- **Export and Import**, on the pack list. The case this is built for is not sharing one pack but
  putting two modpacks in one instance — something a plain instance cannot do at all, because two
  modpacks routinely want different versions of the same mod and only one copy of a jar can be live.
  Here they coexist, since everything the current pack does not want is sitting as `.jar.disabled`.
- **The file carries the jars.** An id-only export would land a pack referencing eighty mods the
  target has never had, which is homework rather than a pack. Jars already present are recognised by
  SHA-1 and skipped, whatever the launcher renamed them to.
- **Everything arrives switched off.** Bringing a modpack in and deciding to play it are two
  separate choices; doing both at once would swap the mod set out from under whatever is running.
- **The export's name becomes the group** every imported pack lands in, so two modpacks both
  shipping a "Performance" stay apart in the list. Names are only changed when they genuinely
  collide — worlds reference a pack by name, so two packs cannot share one — and then the incoming
  one becomes `Performance (Vault Hunters)`.
- **Configs travel as overrides**, not as files, so `populationCapMax = 60` applies to whatever
  version of the mod the target has. A whole copy is carried as a fallback, because imported mods
  arrive parked and their config files do not exist there yet.
- **Instances that have never used WorldPack can export too**: "the mods currently switched on" is
  offered as though it were a pack, which is the whole point of the feature.
- Libraries and language providers — any jar with no `mods.toml` — are always included. They declare
  no id, so no pack can name them, and leaving them out is how an import arrives quietly missing
  Kotlin support.
- Drop a `.worldpack` file onto the window to bring it in, as with icons; a native file dialog can
  deadlock the render thread and hang the game in fullscreen.
- The pack list is now three rows of three buttons, so Export and Import have somewhere to live that
  is not crowding the ones acting on a selection.

## 0.2.0TC-11 — packs can be renamed

- **Pack settings has a Name field.** There was no rename because the name is not a label, it is the
  key: the pack's file, the folder holding the configs it adopted, every world that plays with it,
  and any switch already queued all find the pack by name. Renaming now moves all four.
- **Configs follow the rename** by copy-then-delete rather than a move. A half-finished move would
  leave the pack owning nothing; the worst case here is a stale duplicate.
- **A queued switch is repointed.** The helper reads the pack name out of the plan to find its
  config folder, so renaming with a switch already written would have left the configs unapplied
  with nothing said about it.
- **`lastProfile` is deliberately not rewritten.** It records a pack that was *deleted*, and another
  pack later taking that name does not make it the same pack.
- Empty and already-used names are refused on the screen, in red, rather than half-applied.

## 0.2.0TC-10 — authors can make presets

- **Pack settings has "Make preset".** Presets are how a modpack hands players a starting point, and
  there was no way to produce one except editing JSON by hand: `readOnly` is derived from which
  folder a pack was loaded from, and every write path targeted `profiles/`.
- **It moves rather than copies.** A preset and a pack of the same name would both load, so the list
  would show it twice and its own name would count as taken when a player tried to build from it.
  Press Duplicate first if an editable copy is wanted afterwards.
- **Configs, video settings and worlds all follow the name**, so promoting changes nothing about
  them. It is also why the pack's file is removed directly rather than through the normal delete,
  which would have taken the adopted configs with it.
- The preset is confirmed written before the pack is removed, since the JSON writer reports failure
  by logging rather than throwing.

## 0.2.0TC-8 — "Put in pack" is a button

- **Assigning an orphaned world had no button.** Double-clicking the row worked, and nothing said so.
  In the "belongs to no pack" bucket the Mods button is now **Put in pack**, which is the only thing
  anyone opens that bucket to do — there is no pack there to edit.

## 0.2.0TC-7 — worlds outliving their pack

- **A world whose pack was deleted no longer disappears.** It was counted against a pack that had no
  row left, so it showed neither under a pack nor in the "belongs to no pack" bucket. It now lands
  in that bucket, in red, naming the pack it lost.
- **Deleting a pack releases its worlds properly.** The world is left genuinely unassigned and the
  old pack name is kept only as a note. Keeping the world pointed at the dead name would have been
  simpler, but then creating a new pack that happened to reuse that name would silently adopt worlds
  nobody put there.
- **Opening a world in that bucket shows what it has actually been played with** — every mod the
  save has booted with, marked by whether the jar is still installed or gone entirely. Read from the
  world itself, so it survives anything done to the pack list.
- **Worlds can be put into a pack from there**, with both differences stated first: mods the world
  has played with that the pack turns off, in red and named individually, and mods the pack adds
  that the world has never had. The first list is the one that can break saved content, so it comes
  first. It warns and then allows — there are good reasons to retire a mod, and a hard refusal would
  leave no way through.
- Each pack in that list shows its fit before you pick it: "keeps every mod", or how many it drops.
- Packs that vanish without going through the mod — hand-deleted, or lost to a launcher syncing the
  instance — are noticed the same way, so their worlds are recovered too.

## 0.2.0TC-6 — Duplicate is a button

- **The pack list has a Duplicate button.** Copying a pack was already possible, but only as a side
  effect of New pack -> "Start from: preset", and nothing about that button says copy — the only
  Copy anywhere in the mod was the one on the world list. It copies the configs too.
- **Allowed on presets, where editing is not.** A preset cannot be written to, so duplicating one is
  exactly how a player takes a pack the author shipped and makes their own from it.
- The mods screen's "New profile" is now labelled **Duplicate**, which is what it always did.

## 0.2.0TC-5 — configs survive a mod update

- **Config swaps actually happen now.** `PendingPlan.write` serialised the jar renames but not the
  config lines, and the helper JVM reads the plan back from disk — so the config half of every
  switch was dropped on the way out. It had never run.
- **A pack now stores what it changed, not the file it changed.** Switching replays only the
  settings that differ from the untouched original onto whatever the mod ships today, instead of
  copying a whole file frozen at the moment it was adopted. An update that adds a setting keeps its
  new default; one that rewords a comment keeps the new wording; only the lines the pack actually
  set are forced.
- **Switching away resets first.** Every setting goes back to the original before the incoming
  pack's own are applied, so a value left behind by the previous pack cannot leak into the next one.
- **A setting the pack pins that the mod has since removed is reported** in the switch summary
  rather than silently ignored — that is what a renamed config key looks like from here. Settings
  that merely existed at adoption and have since gone are not reported; that is the mod evolving,
  not a choice going unhonoured.
- **"Needs a restart" is now decided by values, not bytes.** Forge rewrites a config whenever its
  spec gains or loses a setting, so after any mod update a byte comparison would have declared the
  pack out of date on every launch, for ever.
- **Copying a pack now copies the configs it owns.** Configs are keyed by pack name, so a copy made
  under a different name owned none of them. This hit the path players actually take: turning a
  shipped preset into an editable pack copies it, a preset's own name is already taken, so the copy
  is always named something else — and it inherited the mods and video settings while silently
  losing every config override.
- **Mod id renames can be declared** in `config/worldpack/aliases.txt`, one group of equivalent ids
  per line (`oldid, newid`). A pack stores mod ids, so an ordinary version bump was always safe; a
  mod *renaming its id* was the one update that broke it, and no amount of jar inspection can tell a
  rename from a removal plus an unrelated arrival. This mod's own `worldloadout` rename is now one
  entry in that table rather than a special case in the dependency checker.

## 0.2.0TC-4 — deleting a pack no longer breaks the others

- **Deleting a pack now deletes the configs it owned.** Only the pack's JSON was removed before, so
  its `packconfigs/<name>/` folder survived it. That was not merely clutter: a switch consults every
  *other* pack folder on disk to decide what to restore, so a pack you had deleted kept voting on
  switches it had nothing to do with.
- **Fixed a restore that could undo the pack it was running.** The two halves of a switch plan were
  built from listings of different shapes - the pack's own files were listed recursively
  (`village_recruits/economy.toml`) while other packs' were listed flat (`village_recruits`) - so the
  plan could hold a whole-folder restore that ran after, and overwrote, the single file the pack had
  just applied. A Performance pack could come up reporting itself as ready while running the setting
  it was meant to change. Both halves now speak in file paths.
- The base copies are still left alone when a pack is deleted: another pack may own the same file,
  and base is the only route back to the original for all of them.

## 0.2.0TC-3 — configs in subfolders

- **Config files inside subfolders can now be owned and edited.** Plenty of mods keep their settings
  a folder down - Village Recruits alone has seven files under `config/village_recruits/` - and
  listing only the top level of `config/` made every one of them impossible to manage.
- Folders are never offered as a unit, only the files inside them: owning a folder and a file inside
  it at the same time would be two rules for one file.

## 0.2.0TC-2 — packs can set video settings

- **A pack can carry video settings**, so a modpack author's Performance pack actually lowers render
  and simulation distance rather than only removing mods. Pack list -> Settings -> the video button
  captures whatever is running now as the pack's default.
- **A world's own settings still win.** The pack's are a default the author shipped; the world's are
  something the player set here deliberately, and the more specific one should hold.
- **In-game changes are only absorbed by a world that manages its own settings.** Writing them back
  when the values came from the pack would silently turn a pack default into a per-world override the
  player never asked for.
- Capture rather than an editor: Minecraft already has a video menu, and reproducing it would be a
  second place to get render distance wrong.
- Ships in a preset automatically - `options` is part of the pack file, so an author writing
  `presets/Performance.json` sets these the same way they set the mod list.

## 0.2.0TC-1 — per-pack configs

- **Packs can own config files.** Pack list -> Settings -> **Configs...**, reachable **without the
  pack being loaded**, which is the point: a pack you are not running is the one you most need to set
  up before switching to it.
- **Configs are per pack, not per world**, and that follows from when they are read rather than from
  preference. Everything in `config/` loads at startup - `-client`/`-common` TOMLs at mod loading,
  `*-mixins.properties` earlier still at mixin weaving - so a config can only change when the game
  restarts. A pack switch already restarts; opening a world does not. Config swapping rides along in
  the same `PendingPlan` the jar renames use, so a switch is still exactly one relaunch whether it
  changes mods, configs or both.
  (Forge's `SERVER` configs need nothing from us - they already live in
  `saves/<world>/serverconfig/` and are already per-world.)
- **`config/` is treated as derived.** The first time a file is managed its original is copied to
  `config/worldpack/base/`; switching away restores from there. Without that copy, adopting a file
  would destroy the global version with no way back.
- **Ownership is opt-in**, from a browser of your `config/` folder. Unmanaged files stay global and
  shared, so nothing is duplicated and nothing silently stops applying until you ask for it. Taking a
  file copies your current settings, so adopting one never changes behaviour by itself.
- **In-game editing for TOML**, built entirely from the file: booleans toggle by clicking, numbers and
  strings get a field, and **the mod author's own comments become the help text**. That is what makes
  editing an unloaded pack possible at all - there is no config spec to read, but Forge writes the
  spec's comments and `#default:` lines into the file.
- Lists and unrecognised values are shown greyed rather than guessed at; non-TOML files and folders
  can be owned by a pack but are edited outside the game. A number field refuses a non-number, since
  that is how a mod silently falls back to defaults.
- Edits stay in memory until Save, and leaving with unsaved changes asks first.
- `matchesDisk` now covers configs as well as jars, so a pack whose mods are loaded but whose configs
  are another pack's correctly reports **needs a restart** instead of pretending to be ready.

## 0.1.0 — 2026-08-19

Renamed from "World Loadout" to **WorldPack** (`worldpack`) before release, so no migration exists
from the old ids: config lives at `config/worldpack/` and a world's record is `worldpack.json`.

First version. Every world can have its own set of mods, its own group, and its own video settings.

### Added
- **Per-world mod profiles.** A profile is a named set of mod ids, stored in
  `config/worldpack/profiles/`. A world remembers which profile it plays with, in
  `saves/<world>/worldpack.json`.
- **The switch itself.** Playing a world whose profile is not the one loaded offers to quit; the
  jars are renamed between `x.jar` and `x.jar.disabled` at the start of the next launch, and the
  world opens by itself once the game is back.
- **Dependency and missing-mod warnings**, recalculated on every toggle in the editor:
  a mandatory dependency that is switched off or absent, a version outside the required range, a
  missing optional dependency, and — the important one — switching off a mod this world has already
  been played with, which would strand content already saved in it.
- **Per-world video settings.** Render distance, simulation distance, FOV, GUI scale, framerate
  limit, biome blend, entity distance scaling, gamma, ambient occlusion, graphics mode and clouds.
  Applied on entering a world, written back and reverted on leaving. No restart involved.
- **World groups and search.** The Singleplayer screen is replaced with one that has a group filter
  and a search box matching name, folder, group and profile.
- **Preset folder for modpack authors.** `config/worldpack/presets/*.json` are read-only
  profiles a pack can ship. The picker GUI comes in v0.2, but the format is stable now, so packs can
  start authoring Performance / Standard / High-end sets today.
- **Automatic relaunch.** After a switch the game starts itself back up with the world already
  opening, so a profile change costs no manual steps at all. The launch command is recovered from
  ModLauncher and handed to the helper over a pipe — it contains the session access token, so it is
  never written to disk. Turn it off with `autoRelaunch` if you would rather start from your
  launcher (the relaunched game bypasses CurseForge/Prism, which will show the session as closed).
- Client config at `config/worldpack-client.toml`: `takeOverWorldScreen`, `perWorldOptions`,
  `autoOpenPendingWorld`, `autoRelaunch`, `protectedMods`.

### Fixed during first testing
- **"Quit and switch" did nothing in a dev run.** The plan was written but nothing ever applied it.
  There is now a late-apply fallback at mod construct for when the early loader did not run; it
  costs one extra restart in dev and is inert in a real instance.
- **The confirm dialog promised a re-open that dev cannot do.** It now tells you which of the two
  situations you are in.
- **`New profile` produced "Default copy copy copy copy".** Names now number from a stable base:
  `Default 2`, `Default 3`.
- **Profiles could not be deleted.** Added a Delete button, with a confirmation. Worlds pointing at
  a deleted profile show the missing-profile warning rather than being silently reset.

- **The mod was invisible in a real instance, then crashed it.** The original design used an
  `IModLocator` service to hook startup early. A jar declaring one is excluded from normal mod
  loading (so the mod never loaded, and could not log its own absence), and handing its own path
  back to Forge crashed the game with a `LayerInstantiationException` and no crash report. Replaced
  entirely: the renames are now done by a small helper process that waits for the game to exit.
  Single jar, single relaunch, no module-layer involvement.
- **Removed two deprecation warnings** by taking `FMLJavaModLoadingContext` as a constructor
  parameter instead of the statics marked for removal. Verified the injection exists in Forge
  47.4.10, older than this workspace's 47.4.16.

### Fixed after the first real-instance test
- **A world could be opened with its mods missing, in silence.** Every check compared a pack to the
  jars on disk, and those can agree while the game is running something else entirely — the launcher
  toggling mods between sessions being the obvious case. Opening a world now asks the *runtime* what
  is loaded and, if anything the world has been played with is absent, warns before opening and says
  which mods and why. This is the check that protects saved content, so it is the one that runs last.
- **Warnings named mods that could not be re-enabled.** A mod no longer in the mods folder now says
  so instead of telling you to switch it on, and the mod's own former id (`worldloadout`) is never
  reported.
- **Kotlin For Forge appeared broken.** It ships no `mods.toml` because it is a language provider, so
  it is always on and its row correctly ignores clicks — but the row said nothing, so it read as a
  bug. Locked rows now say `(always on)` or `(library - always on)`, and always-on mods are no longer
  flagged as missing from a pack.

### Changed
- **Packs are now the top-level division of the world list**, matching the mod's name: a pack is a
  set of mods, and worlds live inside it. The filter button cycles through packs instead of groups.
  Group survives as a free-text sub-label on each world, still shown and still searchable, for
  sorting further within one pack.

- **Neither Delete button worked.** Deleting a world bounced to the vanilla screen instead of
  deleting, on the reasoning that destructive code is best left to vanilla — in practice it just
  looked broken, so it now follows vanilla's own sequence exactly (confirm, progress screen,
  `createAccess` then `deleteLevel`, toast on failure, reload). Deleting a pack was blocked whenever
  you had only one, leaving a permanently dead button with no explanation; only packs shipped by a
  modpack are protected now.

### Added after the first real-instance test
- **Packs can be created directly, and named.** A "New pack" button on the world list opens a naming
  screen; the pack starts from the mods loaded right now, because an empty pack would park every mod
  in the instance on the next switch. Previously a pack could only be made by copying another from
  inside a world's mod editor, which is how names like "Default copy copy copy" happened.
- **A world created while viewing a pack joins that pack.** If the pack is not the one currently
  loaded, the switch is offered first — otherwise the world would be built with the wrong mods and
  then warn about it every time it was opened.

- **A new pack could not be edited.** The mod editor was reachable only by selecting a world, so a
  pack with no worlds in it yet — exactly what "New pack" produces — was a dead end. With no world
  selected, the Mods button now edits the pack being viewed.

- **"can also use" suggestions were noise.** They named optional dependencies you do not have, which
  is a shopping list rather than advice, and every one of them showed at once. Now only optional mods
  actually sitting in your mods folder are mentioned, and exactly one suggestion shows at a time —
  act on it and the next takes its place. Real problems still list up to three at once, because those
  break the game.

- **A new pack silently copied whatever was running.** Creating one now offers a choice: start from
  the mods you have on, or start from nothing. Seeding stays the default because it is what most
  people want and because an empty pack turns every unprotected mod off on the next switch — which
  the screen says plainly when that option is picked. The choice is hidden when nothing is enabled
  to copy, since there would be no difference between the two.

### Changed - packs are now a place, not a filter (0.1.0TC-2)
- **Singleplayer opens a pack list.** Packs are rows like worlds are, with search, a group filter and
  their own buttons; opening one shows the worlds inside it. The previous flat world list with a pack
  filter made a pack read like a tag on a world, when the relationship is the other way round: a pack
  is a set of mods, worlds live in it, and changing pack is the operation that costs a relaunch.
  A row shows the mod and world counts, its group, and whether it is **loaded now** or **needs a
  restart** - the only thing on the screen that costs time.
- **Groups at both levels.** Packs are grouped in the pack list; worlds are grouped inside a pack.
  The world screen's filter button went back to filtering groups, now that the pack is fixed by
  which pack you opened.
- **Worlds with no pack are still reachable**, through a "No pack" row that appears whenever any
  exist. Without it they would have been invisible from a pack-first list.
- **Deleting a pack never deletes worlds**, and the confirmation says so with the count, because
  "delete pack" reads like it might take them with it.
- Searching a pack matches its mods too, so "the pack with Create in it" is findable without
  remembering what you called it.

### Added (0.1.0TC-3)
- **Double-click a pack or a world to open it**, alongside the Open and Play buttons. Uses vanilla's
  own 250ms threshold so it feels identical to the world list people already know, and goes through
  exactly the same checks as the button - the pack switch prompt and the missing-mods warning both
  still stand in the way. A world vanilla refuses to open is not made openable by clicking twice.

### Added - preset picker (0.1.0TC-4)
- **Packs a modpack author ships are offered when you create a pack.** The "Start from" control now
  cycles through the mods running now, nothing, and each preset in `config/worldpack/presets/`.
  Choosing one copies it into a pack you own and can edit, which is the only way to get an editable
  version of a read-only preset.
- An author chooses what is offered simply by which files they ship in that folder - no manifest to
  keep in sync. Presets already appeared in the pack list; this makes them a starting point too.
- The new pack is named after the preset by default, unless you have typed a name yourself.
- A preset's `description` is shown while it is selected, so an author can explain the trade-off
  ("fewer mods for slower machines") at the moment the choice is made.

### Added - icons and world copying (0.1.0TC-5)
- **Packs and worlds can have an icon**, none by default. Images live in a shared library at
  `config/worldpack/icons/`, and a record stores only the **file name** - never a path - so an icon
  survives the instance being moved, zipped or shared.
- **Add an image by dragging it onto the game window**, or by dropping files in that folder. There is
  deliberately no native file dialog: Minecraft ships none, and the AWT and TinyFileDialogs routes
  can deadlock against the render thread or hang while fullscreen. Drag-and-drop is already supported
  by the window and cannot wedge the game.
- PNG only, refused above 4 MB or 1024px on either axis, since a texture is uploaded to the GPU
  whole. Textures are cached by file name and uploaded at most once - loading per row would leak
  video memory on every screen open, which is why icons were left out of v0.1 in the first place.
- The pack list's "Set group" became **Settings**, holding both group and icon.
- **Copy a world.** A full duplicate keeping terrain, inventories, pack, group, icon and per-world
  settings, named "<name> (copy)". Blocking behind a progress screen exactly like deletion: a
  background copy would leave the player free to delete or open the world being read from.
  `session.lock` is skipped, and a copy that fails part-way is cleaned up rather than left as a
  broken world in the list.

### Added - mod logos (0.1.0TC-6)
- **Mods show their own logo in the mod list**, read from the `logoFile` their mods.toml declares -
  the same image Forge's own mod list uses, so a mod that has a logo anywhere already has one here.
- Read straight out of the jar rather than from `ModList`, because the mod list only knows about mods
  that **loaded**, and half the point of that screen is choosing among jars that are switched off. A
  parked jar is still a zip.
- **Every logo is downscaled to 64px before it reaches the GPU.** Mod logos are routinely 512x512,
  which is about a megabyte of video memory each; on a 200-mod pack that would cost more than the
  rest of the game. At 64px they are roughly 16 KB each and a 20px row never needs more.
- `logoFile` is read from both the top level and the first `[[mods]]` entry, since Forge honours both
  and mods use both.

### Known limitations
- Vanilla's Re-Create (same seed, fresh terrain) is not offered - Copy duplicates an existing world
  instead. Backups, format conversion and symlink warnings still hand back to the vanilla screen.
- If the helper process cannot start (blocked by antivirus, say), the switch still happens but at
  the next startup instead, costing a second restart. The UI says so rather than opening a world
  with the wrong mods.

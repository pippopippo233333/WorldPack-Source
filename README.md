# WorldPack source

The source code of [WorldPack](https://modrinth.com/mod/worldpack), a Minecraft mod for managing
modpacks and worlds from inside the game.

It is here so you can check what the mod does before you install it: WorldPack downloads mods, turns
them on and off, and restarts the game.

## Where to look

| Folder | For |
|---|---|
| `forge-1.20.1` | Forge, Minecraft 1.20.1 |
| `neoforge-1.21.1` | NeoForge, Minecraft 1.21.1 |

Inside `src/main/java/com/example/worldpack`:

- `core/Modrinth.java`: searches and downloads from Modrinth
- `core/LoadoutApplier.java`: turns mods on and off
- `core/RelaunchCommand.java` and `loader/PlanRunner.java`: restart the game

## Build it

You need Java 17 for Forge and Java 21 for NeoForge. In the folder of the version you want:

```
./gradlew build
```

The jar is then in `build/libs`.

## Bugs and suggestions

Please use the [issue page](https://github.com/pippopippo233333/WorldPack-Issues/issues).

## License

All Rights Reserved. You can read the code and build it for yourself, but not reuse or redistribute
it. See [LICENSE](LICENSE).

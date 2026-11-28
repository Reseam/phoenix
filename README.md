<p align="center">
  <img src="https://reseam.app/logo.svg" alt="Reseam logo" width="96">
</p>

<h1 align="center">Reseam Phoenix</h1>

From 356.x, Discord's Android app can run Phoenix, a native Rust client, instead of React Native. Rust drives Java's views through batches of view operations, and the two sides trade host calls and events over a binary bridge. Hermes patches do not reach any of it.

This repository is the runtime Reseam's Discord patches put on that bridge. With it, a patch finds and edits Discord's views, adds its own, handles their events, answers or rewrites host calls, and reads or rewrites gateway and REST traffic, all through typed Kotlin. The patches live in [reseam/patches](https://git.reseam.app/reseam/patches) under `apps/discord`.

## Layout

| Path | |
|---|---|
| `runtime/` | the runtime, published as `app.reseam:phoenix-runtime` |
| `runtime/host-schema.json` | the bridge of one Discord build: host calls, events, and view props, typed |
| `buildSrc/` | generates the typed host calls, events, and view props from the schema, and the gateway and REST types from [discord-userdoccers](https://github.com/discord-userdoccers/discord-userdoccers) |
| `extractor/` | a patch bundle that reads the schema out of a Discord APK |

## Build

You need JDK 17 and the Android SDK, with platform 36 and `ANDROID_HOME` set.

```shell
just check
```

This builds the runtime and runs its tests.

## Update the schema

For a new Discord build, extract its bridge schema. The extractor types each value from how Discord's Java code reads it, leaves a value untyped when Java never reads it, and fails when it cannot read a registration at all. It needs the `reseam` CLI at the version `extractor/settings.gradle.kts` pins, in `RESEAM_BIN`.

```shell
just schema path/to/com.discord.apkm
```

This rewrites `runtime/host-schema.json`. Rebuild and fix whatever the changed types break.

## Release

Push an annotated `v*` tag. CI runs `just check`, then publishes the runtime to the Forgejo Maven registry at that version. The Discord patches pin it in `apps/discord`.

## License

AGPL-3.0-or-later, with additional terms under section 7 in [NOTICE](NOTICE). The generated gateway and REST types come from discord-userdoccers under CC BY-SA 4.0; see NOTICE.

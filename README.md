# TeneSounds

Paper plugin for Minecraft 1.21.11 (Java 21).

## Features
- Give a tagged speaker item with `/tenesounds give <player>`.
- Right-click the speaker to open a song selection menu.
- Configurable sound list, volume, pitch and 15-block playback radius.
- Resource-pack starter files for a custom speaker item model.

## Build
Install JDK 21 and Maven, then run `mvn clean package`. The plugin JAR will be in `target/TeneSounds-1.0.0.jar`.

## Install
1. Copy the JAR into the server's `plugins` directory.
2. Start the Paper server once.
3. Edit `plugins/TeneSounds/config.yml` to configure songs.
4. Use `/tenesounds give <player>`.

Permission: `tenesounds.admin` (default: operator).

## Audio limitations
Bukkit's `playSound` sends a sound event to nearby players; it does not stream arbitrary files from the server filesystem, provide an EQ/bass boost, or guarantee synchronized looping playback. This initial version uses vanilla music-disc sound events. Custom OGG tracks must be packaged in a Minecraft resource pack with matching entries in `sounds.json`, and the pack must be distributed to clients.

The configured radius controls which online players receive the sound when a track is started. Volume and pitch are configurable. True persistent spatial audio/looping needs additional client-side resource-pack and playback management.

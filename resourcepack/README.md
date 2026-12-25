# TeneSounds Resource Pack

For Minecraft Java 1.21.11 (resource pack format 75).

## Install
1. Download the `TeneSounds-ResourcePack` ZIP from the latest successful GitHub Actions build.
2. Put the ZIP into `.minecraft/resourcepacks`.
3. Enable **TeneSounds Speaker** in Options → Resource Packs.
4. Keep the TeneSounds plugin installed on the Paper server.

The pack supplies the custom item model used by the speaker item. It uses a vanilla note-block texture as a placeholder appearance, so no extra texture download is needed.

## Important limitation
The placed speaker currently uses a vanilla jukebox block in the world. This pack changes the speaker item's appearance in inventory and in the player's hand; it does not replace the placed jukebox block with a custom 3D block model.

Custom OGG music is not bundled yet. To add it, put OGG files under `assets/tenesounds/sounds/`, declare events in `assets/tenesounds/sounds.json`, and use those namespaced event IDs in the plugin config. The pack must then be hosted and delivered to clients by the server.

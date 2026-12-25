# TeneSounds resource pack starter

This folder is a starter for the custom speaker item model. It is not a complete downloadable pack yet: add your own speaker texture and verify the pack format against the exact Minecraft client version.

The plugin uses the item model key `tenesounds:speaker`. Modern clients need matching item definition and model assets in the resource pack.

For custom music, put OGG files under `assets/tenesounds/sounds/`, declare events in `assets/tenesounds/sounds.json`, and use those namespaced event IDs in the plugin config. Host the resource pack and send it to clients.

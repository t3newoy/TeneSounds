# TeneSounds 1.1.0

Paper plugin for Minecraft Java 1.21.11 (Java 21).

## Features
- Give a speaker with `/tenesounds give <player>`.
- Right-click the speaker to open the music menu.
- Existing vanilla music-disc sounds remain configurable in `config.yml`.
- Custom OGG tracks are discovered automatically from `plugins/TeneSounds/songs/`.
- On reload, the plugin regenerates `plugins/TeneSounds/TeneSounds-ResourcePack.zip`.
- Optional automatic resource-pack delivery to joining players.

## Add your own songs
1. Convert each audio file to OGG Vorbis (`.ogg`). MP3 files are not read directly.
2. Start the server once with TeneSounds 1.1.0 installed.
3. Put files into `plugins/TeneSounds/songs/`, for example `night-drive.ogg`.
4. Run `/tenesounds reload` (or restart the server).
5. The track appears in the speaker menu as `night-drive`.
6. The plugin creates `plugins/TeneSounds/TeneSounds-ResourcePack.zip`.

The generated pack includes the custom sounds and the TeneSounds speaker item model. It must be distributed to clients for custom audio to play.

## Deliver the resource pack to players
The plugin cannot make a local ZIP publicly downloadable by itself. Upload the generated ZIP to a direct-download HTTPS host. Then set the direct file URL in `plugins/TeneSounds/config.yml`:

```yaml
resource-pack-url: "https://your-host.example/TeneSounds-ResourcePack.zip"
resource-pack-required: false
```

Restart the server after changing the URL. Players joining afterward will be prompted to install the pack. The plugin calculates the SHA-1 hash of the generated ZIP and sends it with the resource-pack request. Whenever songs change, upload the newly generated ZIP to the same URL again and run `/tenesounds reload`.

If `resource-pack-url` is blank, custom OGG tracks still appear in the menu but clients will not have the audio assets, so they cannot hear those tracks.

## Build
Install JDK 21 and Maven, then run `mvn clean package`. The plugin JAR will be in `target/TeneSounds-1.1.0.jar`.

## Commands
- `/tenesounds give <player>`
- `/tenesounds reload`

Permission: `tenesounds.admin` (default: operator).

## Audio notes
Custom OGG sounds are sent as Minecraft sound events in the RECORDS category. Radius, volume and pitch are configured under `speaker`. This is not a streaming MP3 player and does not provide EQ/bass boost or synchronized looping.

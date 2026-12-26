package ru.tenewoy.tenesounds;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import ws.schild.jave.Encoder;
import ws.schild.jave.MultimediaObject;
import ws.schild.jave.encode.AudioAttributes;
import ws.schild.jave.encode.EncodingAttributes;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class TeneSounds extends JavaPlugin implements Listener, CommandExecutor {
    private final MiniMessage mini = MiniMessage.miniMessage();
    private final Map<String, String> customSongs = new LinkedHashMap<>();
    private final Map<String, Path> customSongFiles = new HashMap<>();
    private NamespacedKey speakerKey, songKey;
    private Component menuTitle;
    private Path songsFolder, generatedPack, generatedZip;
    private byte[] resourcePackHash;
    private Playback activePlayback;
    private final Map<UUID, Location> menuOrigins = new HashMap<>();
    private final Map<UUID, UUID> menuCarriers = new HashMap<>();

    private static final class Playback {
        final Location origin;
        final UUID carrierId;
        String soundId;
        float volume;
        final float pitch;
        final double radiusSquared;
        int trackIndex;
        int repeatMode;
        final Set<UUID> listeners = new HashSet<>();
        final Set<UUID> muted = new HashSet<>();
        BukkitTask task;
        BukkitTask endTask;

        Playback(Location origin, UUID carrierId, String soundId, float volume, float pitch, double radius, int trackIndex) {
            this.origin = origin.clone();
            this.carrierId = carrierId;
            this.soundId = soundId;
            this.volume = volume;
            this.pitch = pitch;
            this.radiusSquared = radius * radius;
            this.trackIndex = trackIndex;
        }
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        speakerKey = new NamespacedKey(this, "speaker");
        songKey = new NamespacedKey(this, "song");
        updateTitle();
        songsFolder = getDataFolder().toPath().resolve("songs");
        generatedPack = getDataFolder().toPath().resolve("generated-resourcepack");
        generatedZip = getDataFolder().toPath().resolve("TeneSounds-ResourcePack.zip");
        try {
            Files.createDirectories(songsFolder);
            rebuildResourcePack();
        } catch (Exception ex) {
            getLogger().severe("Could not prepare custom songs/resource pack: " + ex.getMessage());
            ex.printStackTrace();
        }
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("tenesounds")).setExecutor(this);
        getLogger().info("TeneSounds enabled. Put .ogg and .mp3 files in " + songsFolder);
    }

    @Override public void onDisable() { stopPlayback(); }

    private void stopPlayback() {
        Playback playback = activePlayback;
        if (playback == null) return;
        activePlayback = null;
        if (playback.task != null) playback.task.cancel();
        if (playback.endTask != null) playback.endTask.cancel();
        for (UUID id : new HashSet<>(playback.listeners)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) player.stopSound(playback.soundId, SoundCategory.RECORDS);
        }
        playback.listeners.clear();
    }

    private void updatePlayback(Playback playback) {
        if (activePlayback != playback) return;
        Player carrier = playback.carrierId == null ? null : Bukkit.getPlayer(playback.carrierId);
        if (playback.carrierId != null && (carrier == null || !isSpeaker(carrier.getInventory().getItemInMainHand())
                && !isSpeaker(carrier.getInventory().getItemInOffHand()))) {
            stopPlayback();
            return;
        }
        Location source = carrier == null ? playback.origin : carrier.getLocation();
        for (Player player : source.getWorld().getPlayers()) {
            UUID id = player.getUniqueId();
            boolean inRange = player.getLocation().distanceSquared(source) <= playback.radiusSquared;
            if (inRange && !playback.muted.contains(id)) {
                if (playback.listeners.add(id)) {
                    if (carrier == null) player.playSound(source, playback.soundId, SoundCategory.RECORDS, playback.volume, playback.pitch);
                    else player.playSound(carrier, playback.soundId, SoundCategory.RECORDS, playback.volume, playback.pitch);
                }
            } else if (playback.listeners.remove(id)) {
                player.stopSound(playback.soundId, SoundCategory.RECORDS);
            }
        }
        for (UUID id : new HashSet<>(playback.listeners)) {
            Player player = Bukkit.getPlayer(id);
            if (player == null || !player.getWorld().equals(playback.origin.getWorld())) {
                if (player != null) player.stopSound(playback.soundId, SoundCategory.RECORDS);
                playback.listeners.remove(id);
            }
        }
    }

    private void startPlayback(Location origin, UUID carrierId, String soundId, float volume, float pitch, double radius, int trackIndex) {
        stopPlayback();
        Playback playback = new Playback(origin, carrierId, soundId, volume, pitch, radius, trackIndex);
        activePlayback = playback;
        playback.task = Bukkit.getScheduler().runTaskTimer(this, () -> updatePlayback(playback), 0L, 5L);
        scheduleTrackEnd(playback);
    }

    private void scheduleTrackEnd(Playback playback) {
        if (playback.endTask != null) playback.endTask.cancel();
        long seconds = trackDurationSeconds(playback.trackIndex);
        if (seconds <= 0) return;
        playback.endTask = Bukkit.getScheduler().runTaskLater(this, () -> {
            if (activePlayback != playback) return;
            if (playback.repeatMode == 1) playTrack(playback, playback.trackIndex);
            else if (playback.repeatMode == 2) {
                List<Map<?, ?>> songs = getSongList();
                if (!songs.isEmpty()) playTrack(playback, (playback.trackIndex + 1) % songs.size());
            } else stopPlayback();
        }, seconds * 20L);
    }

    private long trackDurationSeconds(int index) {
        List<Map<?, ?>> songs = getSongList();
        if (index < 0 || index >= songs.size()) return 0;
        Object idObj = songs.get(index).get("id");
        String id = idObj == null ? "" : idObj.toString();
        if (id.startsWith("custom_")) {
            Path file = customSongFiles.getOrDefault(id, songsFolder.resolve(id.substring("custom_".length()) + ".ogg"));
            try { return Math.max(1L, Math.round(readOggDuration(file))); }
            catch (Exception ignored) { return 0; }
        }
        String sound = String.valueOf(songs.get(index).get("sound"));
        String key = sound.substring(sound.lastIndexOf('.') + 1);
        return switch (key) {
            case "13" -> 178; case "cat" -> 185; case "blocks" -> 345; case "chirp" -> 185;
            case "far" -> 174; case "mall" -> 197; case "mellohi" -> 96; case "stal" -> 150;
            case "strad" -> 188; case "ward" -> 251; case "11" -> 71; case "wait" -> 238;
            case "otherside" -> 195; case "5" -> 178; case "pigstep" -> 149; case "relic" -> 218;
            default -> 0;
        };
    }

    private double readOggDuration(Path file) throws IOException {
        byte[] data = Files.readAllBytes(file);
        int sampleRate = 0;
        long lastGranule = 0;
        for (int i = 0; i + 27 <= data.length; i++) {
            if (data[i] != 'O' || data[i+1] != 'g' || data[i+2] != 'g' || data[i+3] != 'S') continue;
            long granule = 0;
            for (int j = 0; j < 8; j++) granule |= ((long) data[i + 6 + j] & 0xffL) << (8 * j);
            if (granule >= 0) lastGranule = Math.max(lastGranule, granule);
            int segments = data[i + 26] & 0xff;
            int payload = i + 27 + segments;
            if (payload + 16 <= data.length && sampleRate == 0) {
                for (int p = payload; p + 15 < data.length && p < payload + 64; p++) {
                    if (data[p] == 1 && data[p+1] == 'v' && data[p+2] == 'o' && data[p+3] == 'r'
                            && data[p+4] == 'b' && data[p+5] == 'i' && data[p+6] == 's') {
                        sampleRate = (data[p+12] & 0xff) | ((data[p+13] & 0xff) << 8)
                                | ((data[p+14] & 0xff) << 16) | ((data[p+15] & 0xff) << 24);
                        break;
                    }
                }
            }
        }
        if (sampleRate <= 0 || lastGranule <= 0) throw new IOException("Invalid OGG stream");
        return (double) lastGranule / sampleRate;
    }

    private void playTrack(Playback playback, int index) {
        List<Map<?, ?>> songs = getSongList();
        if (songs.isEmpty()) { stopPlayback(); return; }
        index = Math.floorMod(index, songs.size());
        Object soundObj = songs.get(index).get("sound");
        if (soundObj == null) { stopPlayback(); return; }
        for (UUID id : new HashSet<>(playback.listeners)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.stopSound(playback.soundId, SoundCategory.RECORDS);
        }
        playback.listeners.clear();
        playback.soundId = soundObj.toString();
        playback.trackIndex = index;
        updatePlayback(playback);
        scheduleTrackEnd(playback);
    }

    private void adjustVolume(Playback playback, float delta) {
        playback.volume = Math.max(0.0f, Math.min(2.0f, playback.volume + delta));
        for (UUID id : new HashSet<>(playback.listeners)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                p.stopSound(playback.soundId, SoundCategory.RECORDS);
                p.playSound(playback.origin, playback.soundId, SoundCategory.RECORDS, playback.volume, playback.pitch);
            }
        }
    }

    private Component text(String value) { return mini.deserialize(value == null ? "" : value); }
    private void updateTitle() { menuTitle = text(getConfig().getString("menu.title", "<aqua>TeneSounds</aqua>")); }

    private void rebuildResourcePack() throws Exception {
        customSongs.clear();
        customSongFiles.clear();
        Path convertedDir = songsFolder.resolve("converted-mp3");
        if (Files.exists(convertedDir)) {
            try (var oldFiles = Files.list(convertedDir)) {
                for (Path old : oldFiles.toList()) Files.deleteIfExists(old);
            }
        }
        Files.createDirectories(convertedDir);
        if (Files.exists(generatedPack)) {
            try (var paths = Files.walk(generatedPack)) {
                paths.sorted(Comparator.reverseOrder()).filter(p -> !p.equals(generatedPack)).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            }
        }
        Path soundsDir = generatedPack.resolve("assets/tenesounds/sounds/music");
        Files.createDirectories(soundsDir);
        Files.createDirectories(generatedPack.resolve("assets/tenesounds/items"));
        Files.createDirectories(generatedPack.resolve("assets/tenesounds/models/item"));
        Files.createDirectories(generatedPack.resolve("assets/tenesounds/models/block"));
        Files.createDirectories(generatedPack.resolve("assets/tenesounds/textures/block"));
        Files.createDirectories(generatedPack.resolve("assets/minecraft/models/block"));
        Files.createDirectories(generatedPack.resolve("assets/tenesounds/textures/item"));
        Files.writeString(generatedPack.resolve("assets/tenesounds/items/speaker.json"),
                "{\n  \"model\": { \"type\": \"minecraft:model\", \"model\": \"tenesounds:item/speaker\" }\n}\n",
                StandardCharsets.UTF_8);
        Files.writeString(generatedPack.resolve("assets/tenesounds/models/item/speaker.json"),
                """
                {
                  "parent": "tenesounds:block/speaker",
                  "display": {
                    "thirdperson_righthand": { "rotation": [ 75, 45, 0 ], "translation": [ 0, 2.5, 0 ], "scale": [ 0.65, 0.65, 0.65 ] },
                    "firstperson_righthand": { "rotation": [ 0, 45, 0 ], "translation": [ 0, 0, 0 ], "scale": [ 0.7, 0.7, 0.7 ] },
                    "gui": { "rotation": [ 0, 0, 0 ], "translation": [ 0, 0, 0 ], "scale": [ 1, 1, 1 ] },
                    "ground": { "rotation": [ 0, 0, 0 ], "translation": [ 0, 2, 0 ], "scale": [ 0.5, 0.5, 0.5 ] }
                  }
                }
                """, StandardCharsets.UTF_8);
        String speakerModel = """
                {
                  "textures": {
                    "body": "minecraft:block/black_concrete",
                    "panel": "minecraft:block/gray_concrete",
                    "grille": "minecraft:block/light_gray_concrete",
                    "purple": "minecraft:block/black_concrete",
                    "cyan": "minecraft:block/gray_concrete",
                    "front": "tenesounds:item/speaker"
                  },
                  "texture_size": [64, 64],
                  "elements": [
                    {"from":[1,1,3],"to":[15,14,13],"faces":{"north":{"texture":"#body"},"south":{"texture":"#body"},"east":{"texture":"#body"},"west":{"texture":"#body"},"up":{"texture":"#body"},"down":{"texture":"#body"}}},
                    {"from":[2,2,2],"to":[14,13,3],"faces":{"north":{"texture":"#front","uv":[0,0,64,64]},"south":{"texture":"#panel"},"east":{"texture":"#panel"},"west":{"texture":"#panel"},"up":{"texture":"#panel"},"down":{"texture":"#panel"}}},
                    {"from":[3,3,1],"to":[13,12,2],"faces":{"north":{"texture":"#grille"},"south":{"texture":"#panel"},"east":{"texture":"#panel"},"west":{"texture":"#panel"},"up":{"texture":"#panel"},"down":{"texture":"#panel"}}},
                    {"from":[4,4,0],"to":[12,11,1],"faces":{"north":{"texture":"#purple"},"south":{"texture":"#panel"},"east":{"texture":"#panel"},"west":{"texture":"#panel"},"up":{"texture":"#panel"},"down":{"texture":"#panel"}}},
                    {"from":[5,5,0],"to":[11,10,1],"faces":{"north":{"texture":"#grille"},"south":{"texture":"#panel"},"east":{"texture":"#panel"},"west":{"texture":"#panel"},"up":{"texture":"#panel"},"down":{"texture":"#panel"}}},
                    {"from":[5,14,5],"to":[11,16,11],"faces":{"north":{"texture":"#cyan"},"south":{"texture":"#cyan"},"east":{"texture":"#cyan"},"west":{"texture":"#cyan"},"up":{"texture":"#cyan"},"down":{"texture":"#cyan"}}},
                    {"from":[2,5,5],"to":[3,10,11],"faces":{"north":{"texture":"#cyan"},"south":{"texture":"#cyan"},"east":{"texture":"#cyan"},"west":{"texture":"#cyan"},"up":{"texture":"#cyan"},"down":{"texture":"#cyan"}}},
                    {"from":[13,5,5],"to":[14,10,11],"faces":{"north":{"texture":"#purple"},"south":{"texture":"#purple"},"east":{"texture":"#purple"},"west":{"texture":"#purple"},"up":{"texture":"#purple"},"down":{"texture":"#purple"}}}
                  ],
                  "display": {
                    "thirdperson_righthand":{"rotation":[75,45,0],"translation":[0,2.5,0],"scale":[0.55,0.55,0.55]},
                    "firstperson_righthand":{"rotation":[0,45,0],"translation":[0,0,0],"scale":[0.45,0.45,0.45]},
                    "firstperson_lefthand":{"rotation":[0,225,0],"translation":[0,0,0],"scale":[0.45,0.45,0.45]},
                    "gui":{"rotation":[25,225,0],"scale":[0.9,0.9,0.9]},
                    "ground":{"translation":[0,3,0],"scale":[0.5,0.5,0.5]},
                    "fixed":{"rotation":[0,180,0],"scale":[0.75,0.75,0.75]}
                  }
                }
                """;
        Files.writeString(generatedPack.resolve("assets/tenesounds/models/item/speaker.json"), speakerModel, StandardCharsets.UTF_8);
        Files.writeString(generatedPack.resolve("assets/tenesounds/models/block/speaker.json"),
                speakerModel.replace("tenesounds:item/speaker", "tenesounds:block/speaker"), StandardCharsets.UTF_8);
        Files.writeString(generatedPack.resolve("assets/minecraft/models/block/jukebox.json"),
                """
                {"parent":"tenesounds:block/speaker"}
                """, StandardCharsets.UTF_8);
        try (InputStream texture = getResource("speaker.png")) {
            if (texture != null) {
                Files.copy(texture, generatedPack.resolve("assets/tenesounds/textures/item/speaker.png"), StandardCopyOption.REPLACE_EXISTING);
                Files.copy(generatedPack.resolve("assets/tenesounds/textures/item/speaker.png"),
                        generatedPack.resolve("assets/tenesounds/textures/block/speaker.png"), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.writeString(generatedPack.resolve("pack.mcmeta"),
                "{\n  \"pack\": {\n    \"min_format\": 75,\n    \"max_format\": 75,\n    \"description\": \"TeneSounds custom music\"\n  }\n}\n",
                StandardCharsets.UTF_8);

        StringBuilder soundsJson = new StringBuilder("{\n");
        List<Path> audioFiles;
        try (var files = Files.list(songsFolder)) {
            audioFiles = files.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return name.endsWith(".ogg") || name.endsWith(".mp3");
                    }).sorted().toList();
        }
        boolean first = true;
        for (Path source : audioFiles) {
            String filename = source.getFileName().toString();
            boolean mp3 = filename.toLowerCase(Locale.ROOT).endsWith(".mp3");
            String base = filename.replaceFirst("(?i)\\.(ogg|mp3)$", "");
            String safe = base.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
            if (safe.isBlank()) continue;
            String soundId = "tenesounds:" + safe;
            if (customSongs.containsValue(soundId)) {
                getLogger().warning("Duplicate audio filename after normalization, skipped: " + filename);
                continue;
            }
            Path playableFile = source;
            if (mp3) {
                playableFile = convertedDir.resolve(safe + ".ogg");
                try {
                    convertMp3ToOgg(source, playableFile);
                    getLogger().info("Converted MP3: " + filename + " -> " + playableFile.getFileName());
                } catch (Exception ex) {
                    getLogger().warning("Could not convert MP3 " + filename + ": " + ex.getMessage());
                    continue;
                }
            }
            Files.copy(playableFile, soundsDir.resolve(safe + ".ogg"), StandardCopyOption.REPLACE_EXISTING);
            String songKey = "custom_" + safe;
            customSongs.put(songKey, soundId);
            customSongFiles.put(songKey, playableFile);
            if (!first) soundsJson.append(",\n");
            first = false;
            int attenuationDistance = Math.max(1, (int) Math.round(getConfig().getDouble("speaker.radius", 15.0)));
            soundsJson.append("  \"").append(jsonEscape(safe)).append("\": { \"attenuation_distance\": ").append(attenuationDistance).append(", \"sounds\": [ { \"name\": \"tenesounds:music/")
                    .append(jsonEscape(safe)).append("\", \"stream\": true } ] }");
        }
        soundsJson.append("\n}\n");
        Files.writeString(generatedPack.resolve("assets/tenesounds/sounds.json"), soundsJson, StandardCharsets.UTF_8);

        Files.deleteIfExists(generatedZip);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(generatedZip));
             var paths = Files.walk(generatedPack)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                String entry = generatedPack.relativize(path).toString().replace(File.separatorChar, '/');
                ZipEntry zipEntry = new ZipEntry(entry);
                // Stable timestamps make the ZIP SHA-1 identical across reloads/restarts.
                zipEntry.setTime(0L);
                zip.putNextEntry(zipEntry);
                Files.copy(path, zip);
                zip.closeEntry();
            }
        }
        resourcePackHash = MessageDigest.getInstance("SHA-1").digest(Files.readAllBytes(generatedZip));
        getLogger().info("Found " + customSongs.size() + " custom audio track(s) (OGG/MP3). Resource pack generated at " + generatedZip);
    }

    private void convertMp3ToOgg(Path source, Path target) throws Exception {
        AudioAttributes audio = new AudioAttributes();
        audio.setCodec("libvorbis");
        audio.setBitRate(128000);
        // Mono is important for Minecraft's positional, jukebox-like attenuation.
        audio.setChannels(1);
        audio.setSamplingRate(44100);
        EncodingAttributes attributes = new EncodingAttributes();
        attributes.setOutputFormat("ogg");
        attributes.setAudioAttributes(audio);
        new Encoder().encode(new MultimediaObject(source.toFile()), target.toFile(), attributes);
        if (!Files.isRegularFile(target) || Files.size(target) < 128) {
            Files.deleteIfExists(target);
            throw new IOException("FFmpeg produced an empty OGG file");
        }
    }

    private String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private List<Map<?, ?>> getSongList() {
        List<Map<?, ?>> songs = new ArrayList<>(getConfig().getMapList("songs"));
        for (Map.Entry<String, String> entry : customSongs.entrySet()) {
            Map<String, Object> song = new LinkedHashMap<>();
            song.put("id", entry.getKey());
            song.put("name", "<light_purple>" + entry.getKey().substring("custom_".length()));
            song.put("sound", entry.getValue());
            song.put("lore", List.of("<gray>Пользовательская песня (OGG/MP3)"));
            songs.add(song);
        }
        return songs;
    }

    private ItemStack createSpeaker() {
        Material material = Material.matchMaterial(getConfig().getString("speaker.material", "JUKEBOX"));
        ItemStack item = new ItemStack(material == null ? Material.JUKEBOX : material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(text(getConfig().getString("speaker.display-name", "<aqua>TeneSounds</aqua>")));
        meta.getPersistentDataContainer().set(speakerKey, PersistentDataType.BYTE, (byte) 1);
        NamespacedKey model = NamespacedKey.fromString(getConfig().getString("speaker.custom-model", "tenesounds:speaker"));
        if (model != null) meta.setItemModel(model);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isSpeaker(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(speakerKey, PersistentDataType.BYTE);
    }

    private boolean isSpeakerBlock(Block block) {
        if (block == null || block.getType() != Material.JUKEBOX) return false;
        if (!(block.getState() instanceof TileState state)) return false;
        return state.getPersistentDataContainer().has(speakerKey, PersistentDataType.BYTE);
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpeakerUse(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        Block clicked = event.getClickedBlock();
        if (clicked != null && isSpeakerBlock(clicked)) {
            if (event.getHand() != EquipmentSlot.HAND) return;
            event.setCancelled(true);
            openMenu(event.getPlayer(), clicked.getLocation().add(0.5, 0.5, 0.5), false);
            return;
        }
        Player player = event.getPlayer();
        ItemStack held = event.getHand() == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
        if (!isSpeaker(held)) return;
        if (action == Action.RIGHT_CLICK_AIR) {
            event.setCancelled(true);
            openMenu(player, player.getLocation(), true);
            return;
        }
        if (clicked == null || event.getBlockFace() == null) return;
        Block placeAt = clicked.getRelative(event.getBlockFace());
        if (!placeAt.getType().isAir() && !placeAt.isPassable()) return;
        event.setCancelled(true);
        placeAt.setType(Material.JUKEBOX, false);
        if (!(placeAt.getState() instanceof TileState state)) {
            placeAt.setType(Material.AIR, false);
            event.getPlayer().sendMessage(text("<red>Не удалось установить колонку."));
            return;
        }
        state.getPersistentDataContainer().set(speakerKey, PersistentDataType.BYTE, (byte) 1);
        if (!state.update(true, false)) {
            placeAt.setType(Material.AIR, false);
            event.getPlayer().sendMessage(text("<red>Не удалось сохранить колонку."));
            return;
        }
        player.playSound(placeAt.getLocation(), Sound.BLOCK_WOOD_PLACE, SoundCategory.BLOCKS, 1.0f, 1.0f);
        if (player.getGameMode() != GameMode.CREATIVE) held.setAmount(held.getAmount() - 1);
        player.sendMessage(text("<aqua>Колонка установлена! Нажми по ней ПКМ, чтобы открыть музыку."));
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpeakerBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (!isSpeakerBlock(block)) return;
        Playback playback = activePlayback;
        if (playback != null && playback.origin.getWorld().equals(block.getWorld())
                && playback.origin.getBlockX() == block.getX()
                && playback.origin.getBlockY() == block.getY()
                && playback.origin.getBlockZ() == block.getZ()) {
            stopPlayback();
        }
        event.setDropItems(false);
        block.getWorld().dropItemNaturally(block.getLocation(), createSpeaker());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        String url = getConfig().getString("resource-pack-url", "").trim();
        if (url.isEmpty() || resourcePackHash == null) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (event.getPlayer().isOnline()) {
                event.getPlayer().setResourcePack(url, resourcePackHash,
                        text("<aqua>Для пользовательской музыки TeneSounds нужен ресурс-пак."),
                        getConfig().getBoolean("resource-pack-required", false));
            }
        }, 20L);
    }

    private void openMenu(Player player, Location origin, boolean followsCarrier) {
        menuOrigins.put(player.getUniqueId(), origin.clone());
        if (followsCarrier) menuCarriers.put(player.getUniqueId(), player.getUniqueId());
        else menuCarriers.remove(player.getUniqueId());
        int rows = Math.max(1, Math.min(6, getConfig().getInt("menu.rows", 3)));
        Inventory inventory = Bukkit.createInventory(null, rows * 9, menuTitle);
        int slot = 0;
        int songLimit = Math.max(0, inventory.getSize() - 9);
        for (Map<?, ?> song : getSongList()) {
            if (slot >= songLimit) break;
            Object rawId = song.get("id");
            String id = rawId == null ? "track" : rawId.toString();
            Object rawName = song.get("name");
            ItemStack disc = new ItemStack(Material.MUSIC_DISC_13);
            ItemMeta meta = disc.getItemMeta();
            meta.displayName(text(rawName == null ? id : rawName.toString()));
            List<Component> lore = new ArrayList<>();
            Object rawLore = song.get("lore");
            if (rawLore instanceof List<?> lines) for (Object line : lines) lore.add(text(String.valueOf(line)));
            lore.add(text("<dark_gray>Нажми, чтобы включить"));
            meta.lore(lore);
            meta.getPersistentDataContainer().set(songKey, PersistentDataType.STRING, id);
            disc.setItemMeta(meta);
            inventory.setItem(slot++, disc);
        }
        int control = inventory.getSize() - 9;
        inventory.setItem(control, menuButton(Material.ARROW, "<yellow>Предыдущая песня", "<gray>Предыдущий трек"));
        inventory.setItem(control + 1, menuButton(Material.REDSTONE, "<red>Громкость −", "<gray>Уменьшить громкость"));
        inventory.setItem(control + 2, menuButton(Material.NOTE_BLOCK, "<aqua>Громкость", "<gray>Показать уровень громкости"));
        inventory.setItem(control + 3, menuButton(Material.GLOWSTONE_DUST, "<green>Громкость +", "<gray>Увеличить громкость"));
        Playback current = activePlayback;
        int mode = current == null ? 0 : current.repeatMode;
        String repeatLabel = mode == 1 ? "<light_purple>Повтор: трек" : mode == 2 ? "<light_purple>Повтор: плейлист" : "<gray>Повтор: выкл.";
        inventory.setItem(control + 4, menuButton(Material.REPEATER, repeatLabel, "<gray>Нажми, чтобы сменить режим"));
        inventory.setItem(control + 5, menuButton(Material.ARROW, "<yellow>Следующая песня", "<gray>Следующий трек"));
        inventory.setItem(control + 7, menuButton(Material.BARRIER, "<red><bold>Остановить музыку</bold>", "<gray>Остановить воспроизведение"));
        player.openInventory(inventory);
    }

    private ItemStack menuButton(Material material, String name, String lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(text(name));
        meta.lore(List.of(text(lore)));
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler(ignoreCancelled = true)
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().title().equals(menuTitle)) return;
        event.setCancelled(true);
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) return;
        int slot = event.getRawSlot();
        int control = event.getView().getTopInventory().getSize() - 9;
        Playback current = activePlayback;
        if (slot >= control && slot < control + 9) {
            if (current == null) { player.sendMessage(text("<red>Сейчас ничего не играет.")); return; }
            if (slot == control) playTrack(current, current.trackIndex - 1);
            else if (slot == control + 1) adjustVolume(current, -0.1f);
            else if (slot == control + 2) player.sendMessage(text("<aqua>Громкость: <white>" + Math.round(current.volume * 100) + "%"));
            else if (slot == control + 3) adjustVolume(current, 0.1f);
            else if (slot == control + 4) {
                current.repeatMode = (current.repeatMode + 1) % 3;
                player.sendMessage(text("<light_purple>Режим повтора: " + (current.repeatMode == 0 ? "выключен" : current.repeatMode == 1 ? "текущий трек" : "весь плейлист")));
                scheduleTrackEnd(current);
            } else if (slot == control + 5) playTrack(current, current.trackIndex + 1);
            else if (slot == control + 7) stopPlayback();
            openMenu(player, current.origin, current.carrierId != null);
            return;
        }
        if (clicked.getType() == Material.BARRIER) {
            Playback playback = activePlayback;
            if (playback != null) {
                playback.listeners.remove(player.getUniqueId());
                playback.muted.add(player.getUniqueId());
                player.stopSound(playback.soundId, SoundCategory.RECORDS);
            }
            player.sendMessage(text("<red>Музыка остановлена."));
            player.closeInventory();
            return;
        }
        String id = clicked.getItemMeta().getPersistentDataContainer().get(songKey, PersistentDataType.STRING);
        if (id == null) return;
        Map<?, ?> selected = getSongList().stream()
                .filter(song -> id.equals(String.valueOf(song.get("id")))).findFirst().orElse(null);
        if (selected == null || selected.get("sound") == null) return;
        int trackIndex = -1;
        List<Map<?, ?>> allSongs = getSongList();
        for (int i = 0; i < allSongs.size(); i++) if (id.equals(String.valueOf(allSongs.get(i).get("id")))) { trackIndex = i; break; }
        if (trackIndex < 0) return;
        String soundId = selected.get("sound").toString();
        Location origin = menuOrigins.remove(player.getUniqueId());
        UUID carrierId = menuCarriers.remove(player.getUniqueId());
        if (origin == null) origin = player.getLocation();
        double radius = Math.max(1.0, getConfig().getDouble("speaker.radius", 15.0));
        float volume = (float) Math.max(0.0, getConfig().getDouble("speaker.volume", 1.0));
        float pitch = (float) Math.max(0.5, Math.min(2.0, getConfig().getDouble("speaker.pitch", 1.0)));
        startPlayback(origin, carrierId, soundId, volume, pitch, radius, trackIndex);
        player.sendMessage(text("<aqua>♫ Сейчас играет: <white>" + id));
        player.closeInventory();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("§bTeneSounds §7- /tenesounds give <игрок> | reload");
            return true;
        }
        if (!sender.hasPermission("tenesounds.admin")) {
            sender.sendMessage("§cНет прав.");
            return true;
        }
        if (args[0].equalsIgnoreCase("give")) {
            if (args.length < 2) {
                sender.sendMessage("§cИспользование: /tenesounds give <игрок>");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage("§cИгрок не найден или не в сети.");
                return true;
            }
            target.getInventory().addItem(createSpeaker()).values()
                    .forEach(item -> target.getWorld().dropItemNaturally(target.getLocation(), item));
            sender.sendMessage("§aКолонка выдана игроку " + target.getName() + ".");
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            updateTitle();
            try {
                rebuildResourcePack();
                sender.sendMessage("§aКонфигурация и OGG-песни TeneSounds перезагружены.");
                sender.sendMessage("§7Ресурс-пак: plugins/TeneSounds/TeneSounds-ResourcePack.zip");
            } catch (Exception ex) {
                sender.sendMessage("§cОшибка создания ресурс-пака: " + ex.getMessage());
                getLogger().severe("Could not rebuild resource pack: " + ex.getMessage());
            }
            return true;
        }
        sender.sendMessage("§cНеизвестная команда.");
        return true;
    }
}

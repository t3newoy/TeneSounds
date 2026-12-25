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
    private NamespacedKey speakerKey, songKey;
    private Component menuTitle;
    private Path songsFolder, generatedPack, generatedZip;
    private byte[] resourcePackHash;
    private Playback activePlayback;
    private final Map<UUID, Location> menuOrigins = new HashMap<>();

    private static final class Playback {
        final Location origin;
        final String soundId;
        final float volume;
        final float pitch;
        final double radiusSquared;
        final Set<UUID> listeners = new HashSet<>();
        final Set<UUID> muted = new HashSet<>();
        BukkitTask task;

        Playback(Location origin, String soundId, float volume, float pitch, double radius) {
            this.origin = origin.clone();
            this.soundId = soundId;
            this.volume = volume;
            this.pitch = pitch;
            this.radiusSquared = radius * radius;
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
        getLogger().info("TeneSounds enabled. Put .ogg files in " + songsFolder);
    }

    @Override public void onDisable() { stopPlayback(); }

    private void stopPlayback() {
        Playback playback = activePlayback;
        if (playback == null) return;
        activePlayback = null;
        if (playback.task != null) playback.task.cancel();
        for (UUID id : new HashSet<>(playback.listeners)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) player.stopSound(playback.soundId, SoundCategory.RECORDS);
        }
        playback.listeners.clear();
    }

    private void updatePlayback(Playback playback) {
        if (activePlayback != playback) return;
        for (Player player : playback.origin.getWorld().getPlayers()) {
            UUID id = player.getUniqueId();
            boolean inRange = player.getLocation().distanceSquared(playback.origin) <= playback.radiusSquared;
            if (inRange && !playback.muted.contains(id)) {
                if (playback.listeners.add(id))
                    player.playSound(playback.origin, playback.soundId, SoundCategory.RECORDS, playback.volume, playback.pitch);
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

    private void startPlayback(Location origin, String soundId, float volume, float pitch, double radius) {
        stopPlayback();
        Playback playback = new Playback(origin, soundId, volume, pitch, radius);
        activePlayback = playback;
        playback.task = Bukkit.getScheduler().runTaskTimer(this, () -> updatePlayback(playback), 0L, 5L);
    }

    private Component text(String value) { return mini.deserialize(value == null ? "" : value); }
    private void updateTitle() { menuTitle = text(getConfig().getString("menu.title", "<aqua>TeneSounds</aqua>")); }

    private void rebuildResourcePack() throws Exception {
        customSongs.clear();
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
        Files.writeString(generatedPack.resolve("assets/tenesounds/items/speaker.json"),
                "{\n  \"model\": { \"type\": \"minecraft:model\", \"model\": \"tenesounds:item/speaker\" }\n}\n",
                StandardCharsets.UTF_8);
        Files.writeString(generatedPack.resolve("assets/tenesounds/models/item/speaker.json"),
                "{\n  \"parent\": \"minecraft:block/cube_all\",\n  \"textures\": { \"all\": \"minecraft:block/note_block\" }\n}\n",
                StandardCharsets.UTF_8);
        Files.writeString(generatedPack.resolve("pack.mcmeta"),
                "{\n  \"pack\": {\n    \"min_format\": 75,\n    \"max_format\": 75,\n    \"description\": \"TeneSounds custom music\"\n  }\n}\n",
                StandardCharsets.UTF_8);

        StringBuilder soundsJson = new StringBuilder("{\n");
        List<Path> oggFiles;
        try (var files = Files.list(songsFolder)) {
            oggFiles = files.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".ogg"))
                    .sorted().toList();
        }
        boolean first = true;
        for (Path source : oggFiles) {
            String base = source.getFileName().toString().replaceFirst("(?i)\\.ogg$", "");
            String safe = base.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
            if (safe.isBlank()) continue;
            String soundId = "tenesounds:" + safe;
            if (customSongs.containsValue(soundId)) {
                getLogger().warning("Duplicate OGG filename after normalization, skipped: " + source.getFileName());
                continue;
            }
            Files.copy(source, soundsDir.resolve(safe + ".ogg"), StandardCopyOption.REPLACE_EXISTING);
            customSongs.put("custom_" + safe, soundId);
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
        getLogger().info("Found " + customSongs.size() + " custom OGG song(s). Resource pack generated at " + generatedZip);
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
            song.put("lore", List.of("<gray>Пользовательская OGG-песня"));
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
        if (event.getHand() != EquipmentSlot.HAND) return;
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        Block clicked = event.getClickedBlock();
        if (clicked != null && isSpeakerBlock(clicked)) {
            event.setCancelled(true);
            openMenu(event.getPlayer(), clicked.getLocation().add(0.5, 0.5, 0.5));
            return;
        }
        ItemStack held = event.getItem();
        if (!isSpeaker(held)) return;
        if (clicked == null && action == Action.RIGHT_CLICK_AIR) {
            event.setCancelled(true);
            openMenu(event.getPlayer(), event.getPlayer().getLocation());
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
        Player player = event.getPlayer();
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

    private void openMenu(Player player, Location origin) {
        menuOrigins.put(player.getUniqueId(), origin.clone());
        int rows = Math.max(1, Math.min(6, getConfig().getInt("menu.rows", 3)));
        Inventory inventory = Bukkit.createInventory(null, rows * 9, menuTitle);
        int slot = 10;
        for (Map<?, ?> song : getSongList()) {
            while (slot < inventory.getSize() && slot % 9 == 8) slot += 3;
            if (slot >= inventory.getSize()) break;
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
        ItemStack stop = new ItemStack(Material.BARRIER);
        ItemMeta stopMeta = stop.getItemMeta();
        stopMeta.displayName(text("<red><bold>Остановить музыку</bold>"));
        stop.setItemMeta(stopMeta);
        inventory.setItem(inventory.getSize() - 5, stop);
        player.openInventory(inventory);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().title().equals(menuTitle)) return;
        event.setCancelled(true);
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) return;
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
        String soundId = selected.get("sound").toString();
        Location origin = menuOrigins.remove(player.getUniqueId());
        if (origin == null) origin = player.getLocation();
        double radius = Math.max(1.0, getConfig().getDouble("speaker.radius", 15.0));
        float volume = (float) Math.max(0.0, getConfig().getDouble("speaker.volume", 1.0));
        float pitch = (float) Math.max(0.5, Math.min(2.0, getConfig().getDouble("speaker.pitch", 1.0)));
        startPlayback(origin, soundId, volume, pitch, radius);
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

package dev.s1lent.redBlock;

import dev.s1lent.redBlock.listeners.InputListener;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Main extends JavaPlugin {

    // letzter Input (inkl. legitimer Aktionen)
    private final ConcurrentHashMap<UUID, Long> lastInput = new ConcurrentHashMap<>();
    // letzter "echter" Motion-Input (Rotation oder ausgerichtete Bewegung)
    private final ConcurrentHashMap<UUID, Long> lastRealMotion = new ConcurrentHashMap<>();
    // Abuse tracking: Zeitstempel von Block-Breaks unter Fatigue
    private final Map<UUID, LinkedList<Long>> abuseBreakTimestamps = new ConcurrentHashMap<>();

    // Config-Werte
    private long idleThresholdMs;
    private long checkIntervalTicks;
    private int fatigueAmplifier;
    private int fatigueDurationTicks;
    private Set<GameMode> excludedGameModes;
    private boolean chatFeedback;
    private String msgFatigueApplied;
    private String msgFatigueRemoved;
    private String msgReloadSuccess;
    private String msgReloadFail;
    private boolean abuseEnabled;
    private int abuseWindowMs;
    private int abuseBreakThreshold;
    private boolean alertConsole;
    private boolean alertPlayerWithPerm;
    private String alertPermission;
    private String msgAbuseDetected;
    // Wie lange echte Motion gelten soll, damit BlockBreak als Input zählt (ms)
    private int realMotionGraceMs;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadConfigValues();

        getLogger().info("RedBlock Plugin aktiviert.");
        Bukkit.getPluginManager().registerEvents(new InputListener(this), this);
        Bukkit.getScheduler().runTaskTimer(this, this::checkIdlePlayers, checkIntervalTicks, checkIntervalTicks);
    }

    @Override
    public void onDisable() {
        getLogger().info("RedBlock Plugin deaktiviert.");
    }

    public void reloadConfigValues(CommandSender sender) {
        try {
            reloadConfig();
            loadConfigValues();
            if (sender != null) sender.sendMessage(msgReloadSuccess);
        } catch (Exception e) {
            getLogger().warning("Fehler beim Reload der Config: " + e.getMessage());
            if (sender != null) sender.sendMessage(msgReloadFail);
        }
    }

    private void loadConfigValues() {
        FileConfiguration cfg = getConfig();

        idleThresholdMs = cfg.getLong("idle-seconds", 300) * 1000;
        long checkIntervalSeconds = cfg.getLong("check-interval-seconds", 10);
        checkIntervalTicks = checkIntervalSeconds * 20;

        int fatigueLevel = cfg.getInt("fatigue-level", 10);
        fatigueAmplifier = Math.max(0, fatigueLevel - 1);
        fatigueDurationTicks = 20 * 60 * 60; // 1 Stunde standard

        excludedGameModes = new HashSet<>();
        for (String gm : cfg.getStringList("exclude-gamemodes")) {
            try {
                excludedGameModes.add(GameMode.valueOf(gm.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
            }
        }

        chatFeedback = cfg.getBoolean("chat-feedback", true);
        msgFatigueApplied = color(cfg.getString("messages.fatigue-applied", "&cMining Fatigue aktiviert wegen Inaktivität."));
        msgFatigueRemoved = color(cfg.getString("messages.fatigue-removed", "&aMining Fatigue entfernt dank Aktivität."));
        msgReloadSuccess = color(cfg.getString("messages.reload-success", "&aRedBlock: Konfiguration neu geladen."));
        msgReloadFail = color(cfg.getString("messages.reload-fail", "&cRedBlock: Fehler beim Laden der Konfiguration."));
        abuseEnabled = cfg.getBoolean("abuse.enable", true);
        abuseWindowMs = cfg.getInt("abuse.window-seconds", 30) * 1000;
        abuseBreakThreshold = cfg.getInt("abuse.break-threshold", 5);
        alertConsole = cfg.getBoolean("abuse.alert-console", true);
        alertPlayerWithPerm = cfg.getBoolean("abuse.alert-player-with-perm", true);
        alertPermission = cfg.getString("abuse.alert-permission", "redblock.alert");
        msgAbuseDetected = color(cfg.getString("messages.abuse-detected",
                "&c[RedBlock] Verdacht: Spieler &e%player% &cbricht &e%count% &cBlöcke während Mining Fatigue."));

        realMotionGraceMs = cfg.getInt("real-motion-grace-ms", 3000); // default 3 Sekunden
    }

    private String color(String s) {
        if (s == null) return "";
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    // ---------- Input / State ----------

    /**
     * Wird bei "echter" Benutzersteuerung (Rotation oder ausgerichtete Bewegung) aufgerufen.
     * Macht realMotion gültig für die nächsten realMotionGraceMs ms.
     */
    public void recordRealMotion(Player player) {
        if (isExcluded(player)) return;
        lastRealMotion.put(player.getUniqueId(), System.currentTimeMillis());
        // echte Bewegung ist auch legitimer Input
        recordInput(player);
    }

    /**
     * Standardinput (Chat, Kommando, validierte Bewegung, ggf BlockBreak wenn realMotion recent war)
     */
    public void recordInput(Player player) {
        if (isExcluded(player)) return;
        UUID uuid = player.getUniqueId();
        lastInput.put(uuid, System.currentTimeMillis());
        // bei legitimer Aktivität Abbau-Tracker resetten
        abuseBreakTimestamps.remove(uuid);
        if (hasFatigue(player)) {
            removeFatigue(player);
        }
    }

    public void initializePlayer(Player player) {
        if (isExcluded(player)) return;
        lastInput.put(player.getUniqueId(), System.currentTimeMillis());
    }

    public void removePlayer(Player player) {
        lastInput.remove(player.getUniqueId());
        lastRealMotion.remove(player.getUniqueId());
        abuseBreakTimestamps.remove(player.getUniqueId());
    }

    public boolean hadRecentRealMotion(Player player) {
        Long last = lastRealMotion.get(player.getUniqueId());
        if (last == null) return false;
        return System.currentTimeMillis() - last <= realMotionGraceMs;
    }

    private boolean isExcluded(Player player) {
        return excludedGameModes.contains(player.getGameMode());
    }

    // ---------- Idle Checker ----------
    private void checkIdlePlayers() {
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isExcluded(player)) continue;
            UUID uuid = player.getUniqueId();
            long last = lastInput.getOrDefault(uuid, now);
            long idle = now - last;
            if (idle >= idleThresholdMs) {
                if (!hasFatigue(player)) {
                    applyFatigue(player);
                }
            }
        }
    }

    // ---------- Fatigue ----------
    public boolean hasFatigue(Player player) {
        PotionEffect effect = player.getPotionEffect(PotionEffectType.MINING_FATIGUE);
        return effect != null && effect.getAmplifier() == fatigueAmplifier;
    }

    public void applyFatigue(Player player) {
        if (isExcluded(player)) return;
        PotionEffect fatigue = new PotionEffect(
                PotionEffectType.MINING_FATIGUE,
                fatigueDurationTicks,
                fatigueAmplifier,
                true,
                false,
                true
        );
        player.addPotionEffect(fatigue, true);
        getLogger().info("Mining Fatigue auf Spieler " + player.getName() + " angewendet (Idle).");
        if (chatFeedback) player.sendMessage(msgFatigueApplied);
    }

    public void removeFatigue(Player player) {
        if (!hasFatigue(player)) return;
        player.removePotionEffect(PotionEffectType.MINING_FATIGUE);
        getLogger().info("Mining Fatigue von Spieler " + player.getName() + " entfernt (Aktivität).");
        if (chatFeedback) player.sendMessage(msgFatigueRemoved);
    }

    // ---------- Abuse-Logging ----------
    public void logBlockBreakUnderFatigue(Player player) {
        if (!abuseEnabled) return;
        if (!hasFatigue(player)) return;

        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        abuseBreakTimestamps.putIfAbsent(uuid, new LinkedList<>());
        LinkedList<Long> list = abuseBreakTimestamps.get(uuid);

        // alte Einträge rauswerfen
        while (!list.isEmpty() && now - list.getFirst() > abuseWindowMs) {
            list.removeFirst();
        }
        list.addLast(now);

        if (list.size() >= abuseBreakThreshold) {
            String msg = msgAbuseDetected.replace("%player%", player.getName()).replace("%count%", String.valueOf(list.size()));
            if (alertConsole) {
                getLogger().warning(stripColorCodes(msg));
            }
            if (alertPlayerWithPerm) {
                for (Player online : Bukkit.getOnlinePlayers()) {
                    if (online.hasPermission(alertPermission)) {
                        online.sendMessage(msg);
                    }
                }
            }
            list.clear(); // Reset nach Alert
        }
    }

    private String stripColorCodes(String input) {
        return ChatColor.stripColor(input);
    }

    // ---------- Getter für Listener ----------
    public double getMinRotationDelta() {
        return getConfig().getDouble("min-rotation-delta", 2.0);
    }

    public double getAlignmentDotThreshold() {
        return getConfig().getDouble("alignment-dot-threshold", 0.7);
    }

    // ---------- Command Handling ----------
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("redblock")) return false;

        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (sender.hasPermission("redblock.reload")) {
                reloadConfigValues(sender);
            } else {
                sender.sendMessage(ChatColor.RED + "Keine Berechtigung.");
            }
            return true;
        }

        sender.sendMessage(ChatColor.YELLOW + "Usage: /redblock reload");
        return true;
    }
}
package dev.s1lent.redBlock.listeners;

import dev.s1lent.redBlock.Main;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.util.Vector;

public class InputListener implements Listener {
    private final Main plugin;

    public InputListener(Main plugin) {
        this.plugin = plugin;
    }

    // Winkel-Differenz korrekt berechnen (Kreis)
    private double angleDiff(float a, float b) {
        double diff = Math.abs(a - b) % 360;
        return diff > 180 ? 360 - diff : diff;
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        plugin.initializePlayer(p);
        plugin.recordInput(p);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent e) {
        plugin.removePlayer(e.getPlayer());
    }

    @EventHandler
    public void onPlayerMove(PlayerMoveEvent e) {
        Player player = e.getPlayer();

        assert e.getTo() != null;
        if (e.getFrom().toVector().equals(e.getTo().toVector())) {
            return;
        }

        double minRot = plugin.getMinRotationDelta();
        double alignThreshold = plugin.getAlignmentDotThreshold();

        boolean rotationChanged = angleDiff(e.getFrom().getYaw(), e.getTo().getYaw()) >= minRot
                || angleDiff(e.getFrom().getPitch(), e.getTo().getPitch()) >= minRot;

        Vector movementRaw = e.getTo().toVector().subtract(e.getFrom().toVector());
        if (movementRaw.lengthSquared() < 1e-6) {
            return; // zu kleine Bewegung
        }
        Vector movementVec = movementRaw.normalize();
        Vector lookVec = player.getLocation().getDirection();
        if (lookVec.lengthSquared() < 1e-6) {
            return;
        }
        double dot = movementVec.dot(lookVec.normalize());
        boolean alignedWithLook = dot >= alignThreshold;

        if (rotationChanged || alignedWithLook) {
            plugin.recordRealMotion(player); // echte Steuerung: markiere real motion + input
        }
        // sonst: externe Verschiebung (Piston etc.) — keine Aktion
    }

    @EventHandler
    public void onPlayerChat(AsyncPlayerChatEvent e) {
        Player player = e.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.recordInput(player));
    }

    @EventHandler
    public void onPlayerCommand(PlayerCommandPreprocessEvent e) {
        plugin.recordInput(e.getPlayer());
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (plugin.hadRecentRealMotion(p)) {
            plugin.recordInput(p);
        }
        plugin.logBlockBreakUnderFatigue(p);
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent e) {
        plugin.recordInput(e.getPlayer());
    }
}
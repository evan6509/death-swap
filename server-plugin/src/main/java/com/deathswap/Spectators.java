package com.deathswap;

import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/** Entity tasks recheck the requested mode at execution time, including after stop/rejoin. */
final class Spectators {
    private final Platform platform;
    private final SpectatorRecovery recovery;
    private final Set<UUID> eliminated = new HashSet<>();

    Spectators(Platform platform, SpectatorRecovery recovery) {
        this.platform = platform;
        this.recovery = recovery;
    }

    synchronized boolean pending(UUID id) { return recovery.contains(id); }

    synchronized void eliminate(UUID id) { eliminated.add(id); }

    synchronized void end() { eliminated.clear(); }

    void reconcile(UUID id, Player player) {
        synchronized (this) {
            if (!eliminated.contains(id) && !recovery.contains(id)) return;
        }
        platform.onPlayer(player, () -> {
            apply(id, player);
            return true;
        });
    }

    void shutdown(UUID id, Player player) {
        // Region tasks cannot be submitted during disable. A journaled spectator
        // outside this thread's ownership will be restored on the next join.
        if (pending(id) && platform.owns(player) && player.isOnline()) apply(id, player);
    }

    private void apply(UUID id, Player player) {
        if (player.isDead() || !player.isValid()) return;
        try {
            boolean spectate;
            synchronized (this) {
                spectate = eliminated.contains(id);
                if (spectate) recovery.add(id);
                else if (!recovery.contains(id)) return;
            }
            // Do not hold a lock while Bukkit invokes other plugins.
            if (spectate) {
                if (player.getGameMode() != GameMode.SPECTATOR) player.setGameMode(GameMode.SPECTATOR);
            } else {
                if (player.getGameMode() == GameMode.SPECTATOR) player.setGameMode(GameMode.SURVIVAL);
                if (player.getGameMode() == GameMode.SPECTATOR) return; // cancelled by another plugin
                player.saveData();
                synchronized (this) {
                    if (!eliminated.contains(id)) recovery.remove(id);
                }
            }
        } catch (IOException | RuntimeException e) {
            platform.plugin.getLogger().log(Level.SEVERE, "Spectator recovery failed for " + id, e);
        }
    }
}

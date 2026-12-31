package com.deathswap;

import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/** Only the single drain touches the file. Region tasks consult the committed snapshot. */
final class Spectators {
    private final Platform platform;
    private final SpectatorRecovery recovery;
    private final Set<UUID> eliminated = new HashSet<>();
    private final Map<UUID, Player> sessions = new HashMap<>();
    private final Map<UUID, Boolean> queued = new HashMap<>();
    private Set<UUID> durable;
    private Map<UUID, Boolean> writing = Map.of();
    private boolean draining;
    private boolean closed;

    Spectators(Platform platform, SpectatorRecovery recovery) {
        this.platform = platform;
        this.recovery = recovery;
        durable = recovery.pending();
    }

    synchronized boolean pending(UUID id) {
        return durable.contains(id) || queued.containsKey(id) || writing.containsKey(id);
    }

    synchronized void eliminate(UUID id) { eliminated.add(id); }
    synchronized void quit(UUID id) { sessions.remove(id); }
    synchronized void end() { eliminated.clear(); }

    void reconcile(UUID id, Player player) {
        synchronized (this) {
            if (closed) return;
            sessions.put(id, player);
            if (!eliminated.contains(id) && !pending(id)) return;
        }
        platform.onPlayer(player, () -> {
            apply(id, player);
            return true;
        });
    }

    void shutdown(UUID id, Player player) {
        if (pending(id) && platform.owns(player) && player.isOnline()) apply(id, player);
    }

    synchronized void close() {
        closed = true;
        while (draining) {
            try { wait(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
    }

    private void apply(UUID id, Player player) {
        if (player.isDead() || !player.isValid()) return;
        boolean spectate;
        boolean record;
        synchronized (this) {
            if (closed || sessions.get(id) != player) return;
            spectate = eliminated.contains(id);
            if (queued.containsKey(id) || writing.containsKey(id)) return;
            record = !durable.contains(id);
            if (record && !spectate) return;
        }
        if (record) {
            enqueue(id, player, true);
        } else if (spectate) {
            if (player.getGameMode() != GameMode.SPECTATOR) player.setGameMode(GameMode.SPECTATOR);
        } else {
            if (player.getGameMode() == GameMode.SPECTATOR) player.setGameMode(GameMode.SURVIVAL);
            if (player.getGameMode() == GameMode.SPECTATOR) return;
            player.saveData();
            enqueue(id, player, false);
        }
    }

    private void enqueue(UUID id, Player player, boolean add) {
        synchronized (this) {
            if (closed || sessions.get(id) != player || eliminated.contains(id) != add) return;
            queued.put(id, add);
            if (draining) return;
            draining = true;
        }
        platform.persist(this::drain);
    }

    private void drain() {
        while (true) {
            synchronized (this) {
                if (queued.isEmpty()) {
                    draining = false;
                    notifyAll();
                    return;
                }
                writing = Map.copyOf(queued);
                queued.clear();
            }
            var add = new HashSet<UUID>();
            var remove = new HashSet<UUID>();
            writing.forEach((id, desired) -> (desired ? add : remove).add(id));
            boolean saved = false;
            try {
                recovery.update(add, remove);
                saved = true;
            } catch (IOException | RuntimeException e) {
                platform.plugin.getLogger().log(Level.SEVERE, "Spectator recovery failed, retrying on reconciliation", e);
            }
            var retry = new HashMap<UUID, Player>();
            synchronized (this) {
                durable = recovery.pending();
                for (UUID id : writing.keySet()) {
                    if (saved && !closed && sessions.containsKey(id)) retry.put(id, sessions.get(id));
                }
                writing = Map.of();
            }
            retry.forEach((id, player) -> {
                synchronized (this) {
                    if (closed || sessions.get(id) != player) return;
                }
                platform.onPlayer(player, () -> { apply(id, player); return true; });
            });
        }
    }
}

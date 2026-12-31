package com.deathswap;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** Global tick polls barriers. No region thread waits for another region. */
final class Swap {
    enum Result { WAIT, FAILED, COMPLETE }

    private final Platform platform;
    private final Map<UUID, Player> players;
    private final Map<UUID, UUID> destinations;
    private final Map<UUID, CompletableFuture<Location>> snapshots = new LinkedHashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> checks = new HashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> moves = new HashMap<>();
    private final Set<UUID> attempted = new HashSet<>();
    private int ticks;
    private int retryAt;
    private volatile boolean aborted;

    Swap(Platform platform, Map<UUID, Player> players, Map<UUID, UUID> destinations) {
        this.platform = platform;
        this.players = players;
        this.destinations = destinations;
        snapshot();
    }

    private void snapshot() {
        players.forEach((id, player) -> snapshots.put(id, platform.onPlayer(player, () -> {
            if (aborted || player.isDead() || player.getGameMode() != GameMode.SURVIVAL) {
                throw new IllegalStateException("Participant no longer eligible");
            }
            if (!player.isValid()) return null; // Transient dimension change
            if (player.isSleeping()) player.wakeup(false);
            return player.getLocation().clone();
        })));
    }

    /** Close the gate before checking whether any region has begun a move. */
    synchronized boolean abort() {
        aborted = true;
        return attempted.isEmpty();
    }

    // Once movement begins the teleport results decide the cycle. A trap may
    // kill an arrival before the next clock poll or its owner cleanup task.
    synchronized boolean eliminated(UUID id) {
        if (attempted.contains(id)) return false;
        return abort();
    }

    private synchronized boolean begin(UUID id) {
        return !aborted && attempted.add(id);
    }

    void disconnected(UUID id) {
        if (!players.containsKey(id)) return;
        aborted = true;
        // A retired entity may never report the result of an outstanding teleport.
        // Release only this session. Other in-flight moves still have to settle.
        var move = moves.get(id);
        if (move != null) move.complete(false);
    }

    Result poll() {
        if (++ticks > 600) {
            platform.plugin.getLogger().warning("Swap timed out. Pending moves will roll back when they settle.");
            return Result.FAILED;
        }
        if (retryAt != 0) {
            if (ticks < retryAt) return Result.WAIT;
            retryAt = 0;
            snapshot();
        }
        if (moves.isEmpty()) {
            if (aborted) return Result.FAILED;
            if (snapshots.values().stream().anyMatch(f -> !f.isDone())) return Result.WAIT;
            if (snapshots.values().stream().anyMatch(CompletableFuture::isCompletedExceptionally)) return Result.FAILED;
            if (snapshots.values().stream().anyMatch(f -> f.resultNow() == null)) {
                retryAt = ticks + 5;
                return Result.WAIT;
            }
            if (checks.isEmpty()) {
                snapshots.forEach((id, at) -> checks.put(id, platform.destination(at.resultNow())));
            }
            if (checks.values().stream().anyMatch(f -> !f.isDone())) return Result.WAIT;
            if (!checks.values().stream().allMatch(Swap::succeeded)) return Result.FAILED;
            destinations.forEach((id, target) -> moves.put(id, move(platform, players.get(id),
                    snapshots.get(target).resultNow(), () -> begin(id), true)));
        }
        if (moves.values().stream().anyMatch(f -> !f.isDone())) return Result.WAIT;
        return !aborted && moves.values().stream().allMatch(Swap::succeeded) ? Result.COMPLETE : Result.FAILED;
    }

    synchronized Map<UUID, Location> rollback() {
        aborted = true;
        var origins = new LinkedHashMap<UUID, Location>();
        for (UUID id : attempted) origins.put(id, snapshots.get(id).resultNow());
        return origins;
    }

    synchronized Map<UUID, CompletableFuture<Boolean>> unfinished() {
        var late = new HashMap<UUID, CompletableFuture<Boolean>>();
        for (UUID id : attempted) {
            var move = moves.get(id);
            if (!move.isDone()) late.put(id, move);
        }
        return late;
    }

    static boolean succeeded(CompletableFuture<Boolean> future) {
        return future.state() == CompletableFuture.State.SUCCESS && Boolean.TRUE.equals(future.resultNow());
    }

    static CompletableFuture<Boolean> move(Platform platform, Player player, Location to,
                                           BooleanSupplier begin, boolean requireSurvival) {
        return platform.onPlayer(player, () -> {
            if (player.isDead() || !player.isValid()
                    || (requireSurvival && player.getGameMode() != GameMode.SURVIVAL)
                    || !begin.getAsBoolean()) return CompletableFuture.completedFuture(false);
            if (player.isInsideVehicle() && !player.leaveVehicle()) return CompletableFuture.completedFuture(false);
            if (!player.getPassengers().isEmpty() && !player.eject()) return CompletableFuture.completedFuture(false);
            return platform.teleport(player, to.clone());
        }).thenCompose(result -> result).thenApply(moved -> {
            if (!Boolean.TRUE.equals(moved)) return false;
            // A teleport may complete on a different thread or after a region transfer.
            platform.onPlayer(player, () -> {
                if (player.isDead() || !player.isValid()) return false;
                player.setVelocity(new Vector());
                player.setFallDistance(0);
                return true;
            });
            return true;
        });
    }
}

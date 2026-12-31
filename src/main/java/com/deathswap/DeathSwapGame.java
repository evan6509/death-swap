package com.deathswap;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.util.Collection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Function;

final class DeathSwapGame {
    private final MinecraftServer server;
    private final Function<UUID, ServerPlayer> lookup;
    private final SpectatorRecovery recovery;
    private final Runnable savePlayers;
    private final Random random = new Random();
    private final Map<UUID, String> names = new HashMap<>();
    private final List<String> pendingAnnouncements = new ArrayList<>();
    private MatchRules match;
    private int intervalSeconds = 300;
    private boolean paused;
    private boolean managedNetwork;
    private String managedStatus;
    private boolean swapFailed;
    private long retryJournalAt = System.nanoTime();

    boolean swapFailed() { return swapFailed; }

    void retrySwap() {
        if (!managedNetwork || !swapFailed) throw new IllegalStateException("No failed managed swap.");
        swapFailed = false;
        match.requestSwap();
    }

    DeathSwapGame(MinecraftServer server) throws IOException {
        this(server, id -> server.getPlayerList().getPlayer(id),
                new SpectatorRecovery(server.getWorldPath(LevelResource.ROOT).resolve("deathswap-spectators.txt")));
    }

    // Injectable lookup also lets server GameTests use real mock ServerPlayers.
    DeathSwapGame(MinecraftServer server, Function<UUID, ServerPlayer> lookup, SpectatorRecovery recovery) {
        this(server, lookup, recovery, server.getPlayerList()::saveAll);
    }

    DeathSwapGame(MinecraftServer server, Function<UUID, ServerPlayer> lookup,
                  SpectatorRecovery recovery, Runnable savePlayers) {
        this.server = server;
        this.savePlayers = savePlayers;
        this.lookup = lookup;
        this.recovery = recovery;
    }

    boolean running() { return match != null; }
    boolean paused() { return paused; }
    void setPaused(boolean value) { paused = value; }
    boolean isManagedNetwork() { return managedNetwork; }
    void setManagedNetwork(boolean value) { managedNetwork = value; }
    void setManagedStatus(String value) { managedStatus = value; }
    boolean isActiveParticipant(UUID player) { return match != null && match.isAlive(player); }

    void setInterval(int seconds) {
        if (running()) throw new IllegalStateException("Stop the match before changing its interval.");
        if (seconds < 10 || seconds > 86400) throw new IllegalArgumentException("Use 10 to 86400 seconds.");
        intervalSeconds = seconds;
    }

    void start(Collection<ServerPlayer> players) {
        if (running()) throw new IllegalStateException("A Death Swap match is already running.");
        for (var player : players) {
            if (!player.isAlive() || player.gameMode() != GameType.SURVIVAL) {
                throw new IllegalArgumentException("Every participant must be alive and in survival mode.");
            }
            if (player.isChangingDimension()) throw new IllegalStateException("Wait for players to finish changing dimensions.");
            if (recovery.contains(player.getUUID())) {
                throw new IllegalStateException("Spectator recovery is still pending for " + player.getName().getString());
            }
        }
        var next = new MatchRules(players.stream().map(ServerPlayer::getUUID).toList(), intervalSeconds);
        names.clear();
        for (var player : players) names.put(player.getUUID(), player.getName().getString());
        match = next;
        paused = false;
        broadcast("Started with " + players.size() + " players. Swaps every " + intervalSeconds + " seconds.");
    }

    void eliminate(ServerPlayer player, String reason) {
        if (match == null || !match.eliminate(player.getUUID())) return;
        broadcast(player.getName().getString() + " was eliminated (" + reason + ").");
        if (player.isAlive()) spectate(player);
        // Resolve winners at the end of the tick so simultaneous deaths can draw.
    }

    void disconnected(ServerPlayer player) {
        if (match == null || !match.eliminate(player.getUUID())) return;
        // Fabric forbids packet sends during DISCONNECT. Notify after vanilla removes the player.
        pendingAnnouncements.add(player.getName().getString() + " was eliminated (disconnected).");
    }

    void joinedOrRespawned(ServerPlayer player) {
        if (match != null && match.contains(player.getUUID()) && !match.isAlive(player.getUUID())) {
            spectate(player);
        } else {
            restore(player);
        }
    }

    void tick() {
        if (match == null || paused) return;
        for (String announcement : pendingAnnouncements) broadcast(announcement);
        pendingAnnouncements.clear();
        if (!managedNetwork) reconcile();
        if (finishIfNeeded()) return;
        int previousSeconds = match.secondsRemaining();
        if (match.tick()) {
            swapNow();
        } else if (match.secondsRemaining() != previousSeconds && match.secondsRemaining() <= 10) {
            broadcast("Swap in " + match.secondsRemaining() + "...");
        }
    }

    void swapNow() {
        if (match == null) throw new IllegalStateException("No Death Swap match is running.");
        if (paused) throw new IllegalStateException("Death Swap round is paused while players reconnect or transfer.");
        if (!managedNetwork) reconcile();
        if (finishIfNeeded()) return;
        var players = match.alive().stream().map(lookup).toList();
        // Wait for an in-progress vanilla dimension transfer before taking snapshots.
        if (players.stream().anyMatch(p -> p == null || p.isChangingDimension()
                || !p.isAlive() || p.gameMode() != GameType.SURVIVAL)) {
            match.requestSwap();
            return;
        }
        try {
            PlayerSwapper.swap(players, match.destinations(random));
            match.swapped();
            broadcast("Swapped! Next swap in " + intervalSeconds + " seconds.");
        } catch (RuntimeException e) {
            DeathSwapMod.LOGGER.error("Death Swap teleport failed", e);
            if (managedNetwork) {
                swapFailed = paused = true;
                broadcast("Swap failed. Round paused for operator recovery with /deathswap retry.");
                return;
            }
            stop("Match stopped because a teleport failed.");
        }
    }

    private void reconcile() {
        for (UUID id : match.alive()) {
            ServerPlayer player = lookup.apply(id);
            if (player == null) {
                match.eliminate(id);
                broadcast(names.get(id) + " was eliminated (disconnected).");
            } else if (!player.isAlive() || player.gameMode() != GameType.SURVIVAL) {
                eliminate(player, player.isAlive() ? "left survival mode" : "died");
            }
        }
    }

    private boolean finishIfNeeded() {
        if (!match.finished()) return false;
        String result = match.alive().isEmpty() ? "Draw! No players remain."
                : names.get(match.alive().getFirst()) + " wins!";
        stop(result);
        return true;
    }

    void stop(String message) {
        boolean hadMatch = match != null;
        match = null;
        paused = false;
        names.clear();
        pendingAnnouncements.clear();
        restorePlayers(recovery.pending().stream().map(lookup).filter(java.util.Objects::nonNull).toList());
        if (hadMatch) broadcast(message);
    }

    String status() {
        if (managedStatus != null) return managedStatus;
        if (match == null) return "No match running. Swap interval: " + intervalSeconds + " seconds.";
        return match.alive().size() + " players remain: "
                + String.join(", ", match.alive().stream().map(names::get).toList())
                + ". Next swap in " + match.secondsRemaining() + " seconds. Swaps: " + match.swaps() + ".";
    }

    boolean spectate(ServerPlayer player) { return spectate(List.of(player)); }

    boolean spectate(Collection<ServerPlayer> players) {
        var missing = new LinkedHashSet<UUID>();
        for (var player : players) if (!recovery.contains(player.getUUID())) missing.add(player.getUUID());
        if (!missing.isEmpty() && System.nanoTime() - retryJournalAt >= 0) {
            try { recovery.update(missing, Set.of()); }
            catch (IOException e) { journalFailure(e); }
        }
        boolean held = true;
        for (var player : players) {
            boolean recorded = recovery.contains(player.getUUID());
            if (recorded && !player.isSpectator()) player.setGameMode(GameType.SPECTATOR);
            if (!recorded || !player.isSpectator()) {
                held = false;
                player.connection.disconnect(Component.literal("Death Swap cannot enforce spectator mode. Contact an operator."));
            }
        }
        return held;
    }

    private void journalFailure(IOException error) {
        retryJournalAt = System.nanoTime() + 5_000_000_000L;
        DeathSwapMod.LOGGER.error("Cannot update Death Swap spectator recovery. Check world storage.", error);
    }

    void restore(ServerPlayer player) { restorePlayers(List.of(player)); }

    private boolean restorePlayers(Collection<ServerPlayer> players) { return restorePlayers(players, false); }

    boolean releasePlayers(Collection<ServerPlayer> players) { return restorePlayers(players, true); }

    private boolean restorePlayers(Collection<ServerPlayer> players, boolean together) {
        var restored = new LinkedHashSet<UUID>();
        boolean ready = true;
        for (var player : players) {
            if (!player.isAlive() || !recovery.contains(player.getUUID())) continue;
            if (System.nanoTime() - retryJournalAt < 0) return false;
            boolean restoring = player.isSpectator() || managedNetwork;
            if (restoring && player.gameMode() != GameType.SURVIVAL) player.setGameMode(GameType.SURVIVAL);
            if (restoring && player.gameMode() != GameType.SURVIVAL) ready = false;
            else restored.add(player.getUUID());
        }
        // A managed group that cannot be released will immediately be held again.
        if (!ready && together) return false;
        if (!restored.isEmpty()) {
            // Also save a delayed transition confirmed on a later tick.
            savePlayers.run();
            try { recovery.update(Set.of(), restored); }
            catch (IOException e) { journalFailure(e); return false; }
        }
        return ready;
    }

    private void broadcast(String text) {
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Death Swap] " + text), false);
    }
}

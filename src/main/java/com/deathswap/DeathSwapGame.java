package com.deathswap;

import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.util.Collection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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

    static boolean connected(ServerPlayer player) {
        return player != null && player.connection != null && player.connection.player == player
                && player.connection.isAcceptingMessages();
    }

    static boolean transferring(ServerPlayer player) {
        // The first End exit removes a healthy player until the credits are dismissed.
        return player.isChangingDimension() || player.wonGame
                || player.getRemovalReason() == Entity.RemovalReason.CHANGED_DIMENSION;
    }

    void setInterval(int seconds) {
        if (running()) throw new IllegalStateException("Stop the match before changing its interval.");
        if (seconds < 10 || seconds > 86400) throw new IllegalArgumentException("Use 10 to 86400 seconds.");
        intervalSeconds = seconds;
    }

    boolean start(Collection<ServerPlayer> players) {
        if (running()) throw new IllegalStateException("A Death Swap match is already running.");
        for (var player : players) {
            if (!connected(player) || !player.isAlive() || player.gameMode() != GameType.SURVIVAL) {
                if (managedNetwork) return false;
                throw new IllegalArgumentException("Every participant must be alive and in survival mode.");
            }
            if (transferring(player)) {
                if (managedNetwork) return false;
                throw new IllegalStateException("Wait for players to finish changing dimensions.");
            }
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
        return true;
    }

    void eliminate(ServerPlayer player, String reason) {
        if (match == null || !match.eliminate(player.getUUID())) return;
        broadcast(player.getName().getString() + " was eliminated (" + reason + ").");
        if (player.isAlive()) spectate(player);
        // Resolve winners at the end of the tick so simultaneous deaths can draw.
    }

    void disconnected(ServerPlayer player) {
        if (match == null || !match.eliminate(player.getUUID())) return;
        // Announce after vanilla finishes removing the connection.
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
        reconcile();
        if (paused || finishIfNeeded()) return;
        int previousSeconds = match.secondsRemaining();
        if (match.tick()) {
            trySwap();
        } else if (match.secondsRemaining() != previousSeconds && match.secondsRemaining() <= 10) {
            broadcast("Swap in " + match.secondsRemaining() + "...");
        }
    }

    void swapNow() {
        if (match == null) throw new IllegalStateException("No Death Swap match is running.");
        if (paused) throw new IllegalStateException("Death Swap round is paused while players reconnect or transfer.");
        reconcile();
        if (!paused && !match.finished() && match.alive().stream().map(lookup).anyMatch(p -> connected(p) && transferring(p))) {
            match.requestSwap();
            throw new IllegalStateException("Swap deferred until dimension transfer completes.");
        }
        // A command between two deaths must never resolve the winner early.
        if (paused || match.finished() || !trySwap()) {
            throw new IllegalStateException("Swap did not complete. Check match status and player transfers.");
        }
    }

    private boolean trySwap() {
        var players = match.alive().stream().map(lookup).toList();
        if (players.stream().anyMatch(p -> !connected(p) || transferring(p) || !p.isAlive() || p.gameMode() != GameType.SURVIVAL)) return false;
        try {
            if (!PlayerSwapper.swap(players, match.destinations(random))) {
                reconcile();
                return false;
            }
            match.swapped();
            broadcast("Swapped! Next swap in " + intervalSeconds + " seconds.");
            return true;
        } catch (RuntimeException e) {
            DeathSwapMod.LOGGER.error("Death Swap teleport failed", e);
            if (managedNetwork) {
                swapFailed = paused = true;
                broadcast("Swap failed. Round paused for operator recovery with /deathswap retry.");
                return false;
            }
            stop("Match stopped because a teleport failed.");
            return false;
        }
    }

    private void reconcile() {
        for (UUID id : match.alive()) {
            ServerPlayer player = lookup.apply(id);
            if (!connected(player)) {
                if (managedNetwork) {
                    paused = true;
                    return;
                }
                match.eliminate(id);
                broadcast(names.get(id) + " was eliminated (disconnected).");
            } else if (!managedNetwork && !transferring(player) && (!player.isAlive() || player.gameMode() != GameType.SURVIVAL)) {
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

    void spectate(ServerPlayer player) {
        if (!spectateAll(List.of(player)) && connected(player))
            player.connection.disconnect(Component.literal("Cannot enforce spectator mode. Contact an operator."));
    }

    boolean spectateAll(Collection<ServerPlayer> players) {
        if (players.isEmpty()) return true;
        if (System.nanoTime() - retryJournalAt < 0 && players.stream().anyMatch(p -> !recovery.contains(p.getUUID())))
            return false;
        try {
            // Persist the entire cohort before changing any mode.
            recovery.addAll(players.stream().map(ServerPlayer::getUUID).toList());
        } catch (IOException e) {
            journalFailure(e);
            return false;
        }
        for (var player : players) {
            if (player.gameMode() != GameType.SPECTATOR) player.setGameMode(GameType.SPECTATOR);
        }
        return players.stream().allMatch(p -> p.gameMode() == GameType.SPECTATOR);
    }

    private void journalFailure(IOException error) {
        retryJournalAt = System.nanoTime() + 5_000_000_000L;
        DeathSwapMod.LOGGER.error("Cannot update Death Swap spectator recovery. Check world storage.", error);
    }

    void restore(ServerPlayer player) { restorePlayers(List.of(player)); }

    boolean restorePlayers(Collection<ServerPlayer> players) {
        var pending = players.stream().filter(p -> recovery.contains(p.getUUID())).toList();
        if (pending.isEmpty()) return true;
        var restored = new ArrayList<ServerPlayer>();
        for (var player : pending) {
            if (!player.isAlive()) continue;
            boolean requireSurvival = managedNetwork || player.isSpectator();
            if (requireSurvival && player.gameMode() != GameType.SURVIVAL) player.setGameMode(GameType.SURVIVAL);
            if (!requireSurvival || player.gameMode() == GameType.SURVIVAL) restored.add(player);
        }
        if (restored.isEmpty() || managedNetwork && restored.size() != pending.size()) return false;
        savePlayers.run();
        // Vanilla logs individual save failures and returns normally. Only retire
        // records whose corresponding .dat actually contains the restored mode.
        var saved = restored.stream().filter(this::modeSaved).map(ServerPlayer::getUUID).toList();
        try {
            recovery.removeAll(saved);
        } catch (IOException e) {
            DeathSwapMod.LOGGER.error("Cannot clear spectator recovery", e);
            return false;
        }
        return saved.size() == pending.size();
    }

    private boolean modeSaved(ServerPlayer player) {
        var file = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player.getUUID() + ".dat");
        try {
            var data = NbtIo.readCompressed(file, NbtAccounter.create(64L << 20));
            if (data.getIntOr("playerGameType", -1) == player.gameMode().getId()) return true;
            DeathSwapMod.LOGGER.warn("Player mode was not saved for {}; keeping recovery", player.getUUID());
        } catch (IOException | RuntimeException e) {
            DeathSwapMod.LOGGER.error("Cannot verify saved mode for {}; keeping recovery", player.getUUID(), e);
        }
        return false;
    }

    private void broadcast(String text) {
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Death Swap] " + text), false);
    }
}

package com.deathswap;

import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** One world generation. Membership follows online survival players, never eliminations. */
final class LinkedRound {
    private final MinecraftServer server;
    private final Path file;
    private final String generation;
    private final int interval;
    private final Function<UUID, String> prepareDeath;
    private final Supplier<List<ServerPlayer>> online;
    private final Random random = new Random();
    private int remaining;
    private boolean closed;
    private boolean failed;
    private boolean active;

    LinkedRound(MinecraftServer server, Path file, String generation, int seconds,
                Function<UUID, String> prepareDeath) throws IOException {
        this(server, file, generation, seconds, prepareDeath, () -> server.getPlayerList().getPlayers());
    }

    LinkedRound(MinecraftServer server, Path file, String generation, int seconds,
                Function<UUID, String> prepareDeath, Supplier<List<ServerPlayer>> online) throws IOException {
        this.server = server;
        this.file = file;
        this.generation = generation;
        this.interval = seconds * 20;
        this.remaining = interval;
        this.prepareDeath = prepareDeath;
        this.online = online;
        if (generation == null || generation.isBlank()) throw new IOException("Missing Linked Hardcore generation");
        if (Files.notExists(file)) return;
        var state = NetworkFiles.read(file);
        if (!generation.equals(NetworkFiles.text(state, "generation"))) {
            throw new IOException("Death Swap state belongs to another generation. Preserve the world for recovery.");
        }
        closed = switch (NetworkFiles.text(state, "phase")) {
            case "playing" -> false;
            case "transferring" -> true;
            default -> throw new IOException("Unknown linked Death Swap phase");
        };
        int ticks = NetworkFiles.integer(state, "remainingTicks");
        if (ticks < 0 || ticks > 86400 * 20) throw new IOException("Invalid linked Death Swap timer");
        remaining = Math.min(ticks, interval);
    }

    void save() {
        var state = new JsonObject();
        state.addProperty("generation", generation);
        state.addProperty("phase", closed ? "transferring" : "playing");
        state.addProperty("remainingTicks", remaining);
        try {
            NetworkFiles.write(file, state);
        } catch (IOException e) {
            throw new IllegalStateException("Could not persist linked Death Swap state", e);
        }
    }

    void died(UUID player) {
        if (closed) return;
        // Either Fabric listener may run first. Commit the companion's idempotent
        // outbox before closing this world. Only its listener sends the report.
        if (!generation.equals(prepareDeath.apply(player))) {
            throw new IllegalStateException("Linked Hardcore generation changed during play");
        }
        transfer();
    }

    void transfer() {
        if (closed) return;
        closed = true;
        save();
        online.get().forEach(this::protect);
    }

    boolean protect(ServerPlayer player) {
        // Let the companion respawn dead arrivals. AFTER_RESPAWN protects the replacement.
        if (!closed || !player.isAlive()) return false;
        if (!player.isSpectator()) player.setGameMode(GameType.SPECTATOR);
        return true;
    }

    private List<ServerPlayer> eligible() {
        return online.get().stream().filter(p -> p.isAlive() && p.gameMode() == GameType.SURVIVAL).toList();
    }

    void tick() {
        if (closed) {
            online.get().forEach(this::protect);
            return;
        }
        if (failed) return;
        var players = eligible();
        if (players.size() < 2) {
            active = false;
            return;
        }
        if (!active) {
            active = true;
            announce("Linked round active. Next swap in " + seconds() + " seconds.");
        }
        if (remaining > 0) remaining--;
        if (remaining == 0) swap(players);
        else if (remaining % 20 == 0 && seconds() <= 10) announce("Swap in " + seconds() + "...");
    }

    boolean swapNow() {
        return !closed && !failed && swap(eligible());
    }

    private boolean swap(List<ServerPlayer> players) {
        if (players.size() < 2 || players.stream().anyMatch(DeathSwapGame::transferring)) return false;
        try {
            var ids = players.stream().map(ServerPlayer::getUUID).toList();
            if (!PlayerSwapper.swap(players, MatchRules.destinations(ids, random))) return false;
        } catch (RuntimeException e) {
            failed = true;
            DeathSwapMod.LOGGER.error("Linked Death Swap teleport failed", e);
            announce("Swaps disabled after teleport failure. Linked Hardcore still controls the run.");
            return false;
        }
        remaining = interval;
        announce("Swapped! Next swap in " + seconds() + " seconds.");
        return true;
    }

    private int seconds() { return (remaining + 19) / 20; }

    String status() {
        if (closed) return "Waiting for Linked Hardcore transfer.";
        if (failed) return "Linked Death Swap disabled after teleport failure.";
        int count = eligible().size();
        if (count < 2) return "Linked Death Swap paused. Waiting for two survival players.";
        return "Linked Death Swap: " + count + " players. Next swap in " + seconds() + " seconds.";
    }

    private void announce(String text) {
        server.getPlayerList().broadcastSystemMessage(Component.literal("[Death Swap] " + text), false);
    }
}

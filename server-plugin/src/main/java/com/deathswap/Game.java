package com.deathswap;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Accessed only from the global clock (the main thread on Spigot). */
final class Game {
    private record Candidate(Player player, CompletableFuture<Boolean> eligible) {}
    private record Start(Map<UUID, Candidate> candidates, boolean explicit, Consumer<String> reply) {}

    private final Platform platform;
    private final Spectators spectators;
    private final Map<UUID, Player> online = new LinkedHashMap<>();
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final Map<UUID, Location> returns = new LinkedHashMap<>();
    // Never send a rollback ahead of a slow original teleport.
    private final Map<UUID, CompletableFuture<Boolean>> lateMoves = new LinkedHashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> restoring = new LinkedHashMap<>();
    private final Random random = new Random();
    private static final int MAX_RETURNS = 4096;
    private int interval = 300;
    private int recoveryTicks;
    private Start starting;
    private MatchRules match;
    private Swap swap;
    private boolean due;
    private boolean settling;

    Game(Platform platform, SpectatorRecovery recovery) {
        this.platform = platform;
        this.spectators = new Spectators(platform, recovery);
    }

    void join(UUID id, String name, Player player) {
        online.put(id, player);
        names.put(id, name);
        recover(id, player);
    }

    void recover(UUID id, Player player) {
        if (online.get(id) != player) return;
        spectators.reconcile(id, player);
        if (returns.containsKey(id)) rollback(id);
    }

    void quit(UUID id, Player player) {
        if (online.get(id) != player) return;
        online.remove(id);
        spectators.quit(id);
        if (swap != null) swap.disconnected(id);
        lateMoves.remove(id);
        restoring.remove(id);
        eliminate(id, "disconnected");
        names.remove(id);
    }

    void eliminate(UUID id, String reason) {
        if (starting != null && starting.candidates.containsKey(id)) {
            starting.reply.accept("Player state changed during selection. Start again.");
            starting = null;
        }
        if (match == null || !match.eliminate(id)) return;
        if (swap != null && swap.eliminated(id)) {
            // Nobody moved. Rebuild the cycle with the remaining players.
            swap = null;
            due = !match.finished();
        }
        broadcast(names.get(id) + " was eliminated (" + reason + ").");
        spectators.eliminate(id);
        if (online.containsKey(id)) spectators.reconcile(id, online.get(id));
    }

    void command(String[] args, UUID sender, Consumer<String> reply) {
        String action = args.length == 0 ? "status" : args[0].toLowerCase(java.util.Locale.ROOT);
        try {
            switch (action) {
                case "status" -> reply.accept(status());
                case "interval" -> {
                    if (match != null || starting != null) throw new IllegalStateException("Stop the match first.");
                    int seconds = args.length == 2 ? Integer.parseInt(args[1]) : 0;
                    if (seconds < 10 || seconds > 86400) throw new IllegalArgumentException("Use 10 to 86400 seconds.");
                    interval = seconds;
                    reply.accept("Death Swap interval set to " + interval + " seconds.");
                }
                case "start", "except" -> select(args, sender, reply, action.equals("except"));
                case "swap" -> {
                    if (match == null || match.finished()) throw new IllegalStateException("No active match to swap.");
                    if (swap != null || due) throw new IllegalStateException("Swap already in progress.");
                    due = true;
                }
                case "retry" -> {
                    if (args.length != 2) throw new IllegalArgumentException("Use /deathswap retry <name>.");
                    UUID id = named(args[1]);
                    if (!returns.containsKey(id)) throw new IllegalStateException("No return pending.");
                    if (lateMoves.containsKey(id) || restoring.containsKey(id))
                        throw new IllegalStateException("Movement still in progress.");
                    rollback(id);
                    reply.accept("Return requested for " + names.get(id) + ".");
                }
                case "stop" -> {
                    if (match == null && starting == null) throw new IllegalStateException("No match running.");
                    stop("Match stopped by an operator.");
                }
                default -> reply.accept("Use status, start, except, swap, retry, interval or stop.");
            }
        } catch (NumberFormatException e) {
            reply.accept("Use 10 to 86400 seconds.");
        } catch (IllegalArgumentException | IllegalStateException e) {
            reply.accept(e.getMessage());
        }
    }

    private UUID named(String name) {
        return names.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(name))
                .map(Map.Entry::getKey).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No online player named " + name + "."));
    }

    private void select(String[] args, UUID sender, Consumer<String> reply, boolean except) {
        if (match != null || starting != null || swap != null) {
            throw new IllegalStateException("Match or recovery in progress.");
        }
        var selected = new LinkedHashSet<UUID>();
        boolean filter = args.length == 1 || except || args[1].equals("@a[gamemode=survival]");
        if (filter) selected.addAll(online.keySet());
        if (except) {
            if (args.length != 2) throw new IllegalArgumentException("Use /deathswap except <name>.");
            selected.remove(named(args[1]));
        } else {
            for (int i = filter ? 2 : 1; i < args.length; i++) {
                String arg = args[i];
                if (arg.equals("@a")) selected.addAll(online.keySet());
                else if (arg.equals("@s") && sender != null) selected.add(sender);
                else selected.add(named(arg));
            }
        }
        if (selected.size() + returns.size() > MAX_RETURNS)
            throw new IllegalStateException("Recovery capacity reached. Resolve pending returns before starting.");
        var candidates = new LinkedHashMap<UUID, Candidate>();
        for (UUID id : selected) {
            var player = online.get(id);
            if (player == null || spectators.pending(id) || returns.containsKey(id)) {
                throw new IllegalStateException("Player unavailable or recovery pending for " + names.get(id) + ".");
            }
            candidates.put(id, new Candidate(player, platform.onPlayer(player,
                    () -> player.isValid() && !player.isDead() && player.getGameMode() == GameMode.SURVIVAL)));
        }
        starting = new Start(candidates, !filter, reply);
    }

    private void finishStart() {
        var request = starting;
        if (request.candidates.values().stream().anyMatch(c -> !c.eligible.isDone())) return;
        starting = null;
        var selected = new LinkedHashSet<UUID>();
        for (var entry : request.candidates.entrySet()) {
            var candidate = entry.getValue();
            if (candidate.player == online.get(entry.getKey()) && Swap.succeeded(candidate.eligible)) {
                selected.add(entry.getKey());
            } else if (request.explicit || candidate.eligible.isCompletedExceptionally()) {
                request.reply.accept("Every participant must be online, alive and in survival mode.");
                return;
            }
        }
        if (selected.size() < 2) {
            request.reply.accept("Choose at least two distinct living survival players.");
            return;
        }
        match = new MatchRules(selected, interval);
        broadcast("Started with " + selected.size() + " players. Swaps every " + interval + " seconds.");
    }

    void tick() {
        // Respawns, region changes and cancelled mode events can delay recovery.
        if (++recoveryTicks == 100) {
            recoveryTicks = 0;
            online.forEach(spectators::reconcile);
        }
        finishRollbacks();
        if (starting != null) {
            finishStart();
            return;
        }
        if (swap != null) {
            advanceSwap();
            return;
        }
        if (match == null) return;
        if (match.finished()) {
            // Allow a complete global tick for deaths/quits queued by independent regions.
            if (settling) stop(match.alive().isEmpty() ? "Draw! No players remain."
                    : names.get(match.alive().getFirst()) + " wins!");
            else settling = true;
            return;
        }
        int previous = match.secondsRemaining();
        if (due || match.tick()) {
            var players = new LinkedHashMap<UUID, Player>();
            for (UUID id : match.alive()) players.put(id, online.get(id));
            swap = new Swap(platform, players, match.destinations(random));
            due = false;
            advanceSwap(); // Spigot can finish in the very same tick.
        } else if (previous != match.secondsRemaining() && match.secondsRemaining() <= 10) {
            broadcast("Swap in " + match.secondsRemaining() + "...");
        }
    }

    private void advanceSwap() {
        var outcome = swap.poll();
        if (outcome == Swap.Result.WAIT) return;
        if (outcome == Swap.Result.FAILED) {
            var origins = swap.rollback();
            returns.putAll(origins);
            lateMoves.putAll(swap.unfinished());
            origins.keySet().forEach(this::rollback);
            if (match != null && !match.finished()) stop("Match stopped because a swap failed.");
        } else if (outcome == Swap.Result.COMPLETE && match != null) {
            match.swapped();
            broadcast("Swapped! Next swap in " + interval + " seconds.");
        }
        due = false;
        swap = null;
    }

    private void rollback(UUID id) {
        var player = online.get(id);
        if (player != null && !restoring.containsKey(id) && !lateMoves.containsKey(id)) {
            restoring.put(id, Swap.move(platform, player, returns.get(id), () -> true, false));
        }
    }

    private void finishRollbacks() {
        for (var it = lateMoves.entrySet().iterator(); it.hasNext();) {
            var move = it.next();
            if (move.getValue().isDone()) {
                UUID id = move.getKey();
                it.remove();
                rollback(id);
            }
        }
        restoring.entrySet().removeIf(entry -> {
            if (!entry.getValue().isDone()) return false;
            if (Swap.succeeded(entry.getValue())) returns.remove(entry.getKey());
            else platform.plugin.getLogger().warning("Rollback failed for " + entry.getKey() + ", use /deathswap retry <name> or rejoin.");
            return true;
        });
    }

    private void stop(String reason) {
        starting = null;
        match = null;
        settling = due = false;
        if (swap != null) swap.abort();
        spectators.end();
        online.forEach(spectators::reconcile);
        broadcast(reason);
    }

    void shutdown() {
        if (swap != null) swap.abort();
        spectators.end();
        online.forEach(spectators::shutdown);
        spectators.close();
    }

    String status() {
        String text = matchStatus();
        return returns.isEmpty() ? text : text + " Pending returns: " + returns.size()
                + ", in flight: " + (lateMoves.size() + restoring.size()) + ".";
    }

    private String matchStatus() {
        if (starting != null) return "Checking participants.";
        if (match == null) return "No match running. Swap interval: " + interval + " seconds.";
        return match.alive().size() + " players remain: " + String.join(", ", match.alive().stream().map(names::get).toList())
                + (swap == null ? ". Next swap in " + match.secondsRemaining() + " seconds." : ". Swap in progress.") + " Swaps: " + match.swaps() + ".";
    }

    private void broadcast(String text) {
        String message = "[Death Swap] " + text;
        platform.plugin.getLogger().info(message);
        for (Player player : online.values()) {
            platform.onPlayer(player, () -> {
                player.sendMessage(message);
                return true;
            });
        }
    }
}

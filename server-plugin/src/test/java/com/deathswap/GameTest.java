package com.deathswap;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GameTest {
    @TempDir Path directory;
    private final Plugin plugin = mock(Plugin.class);
    private final List<String> replies = new ArrayList<>();
    private final Logger log = mock(Logger.class);
    private Game game;
    private Path file;
    private User a, b, c;

    private class User {
        final Player player = mock(Player.class);
        final UUID id = UUID.randomUUID();
        final Location origin;
        GameMode mode = GameMode.SURVIVAL;
        boolean cancelMode;

        User(String name, int x) {
            origin = new Location(mock(World.class), x, -25, 3.125, 80, 25);
            when(player.getLocation()).thenReturn(origin);
            when(player.isOnline()).thenReturn(true);
            when(player.isValid()).thenReturn(true);
            when(player.getGameMode()).thenAnswer(call -> mode);
            doAnswer(call -> {
                if (!cancelMode) mode = call.getArgument(0);
                return null;
            }).when(player).setGameMode(any());
            when(player.teleport(any(Location.class))).thenReturn(true);
            game.join(id, name, player);
        }
    }

    private void command(String... args) { game.command(args, null, replies::add); }
    private void ticks(int n) { for (int i = 0; i < n; i++) game.tick(); }

    @BeforeEach void setup() throws IOException {
        when(plugin.getLogger()).thenReturn(log);
        file = directory.resolve("spectators.txt");
        game = new Game(new Platform(plugin), new SpectatorRecovery(file));
        a = new User("A", 20);
        b = new User("B", -45);
    }

    @Test void selectionIntervalAndTimer() {
        command("interval", "9");
        assertTrue(game.status().contains("300 seconds"));
        command("interval", "11");
        c = new User("C", 630);
        command("except", "C");
        ticks(1);
        command("interval", "20");
        ticks(219);
        verify(a.player, never()).teleport(any(Location.class));
        verify(b.player).sendMessage("[Death Swap] Swap in 10...");
        verify(b.player).sendMessage("[Death Swap] Swap in 1...");
        when(a.player.isSleeping()).thenReturn(true);
        when(b.player.isInsideVehicle()).thenReturn(true);
        when(b.player.leaveVehicle()).thenReturn(true);
        ticks(1);
        verify(a.player).wakeup(false);
        verify(b.player).leaveVehicle();
        verify(a.player).teleport(b.origin);
        verify(b.player).teleport(a.origin);
        verify(c.player, never()).teleport(any(Location.class));
        verify(a.player).setVelocity(new Vector());
        verify(b.player).setFallDistance(0);
        assertTrue(game.status().contains("11 seconds. Swaps: 1"));
    }

    @Test void explicitNamesSelectorAndLateJoin() {
        b.mode = GameMode.CREATIVE;
        command("start", "A", "B");
        ticks(1);
        assertTrue(replies.getLast().contains("survival"));
        command("start", "A", "a");
        ticks(1);
        assertTrue(replies.getLast().contains("distinct"));
        c = new User("C", 630);
        command("start", "@a[gamemode=survival]");
        ticks(1);
        new User("D", 910);
        assertTrue(game.status().contains("2 players remain: A, C."));
        game.eliminate(a.id, "died");
        ticks(2);
        verify(log).info("[Death Swap] C wins!");
    }

    @Test void deathAndQuitSameTickDrawEvenWithForcedSwap() {
        command("start");
        ticks(1);
        game.eliminate(a.id, "died");
        command("swap");
        game.quit(b.id, b.player);
        ticks(2);
        verify(log).info("[Death Swap] Draw! No players remain.");
        verify(log, never()).info(contains("wins!"));
        verify(a.player, never()).teleport(any(Location.class));
    }

    @Test void simultaneousDeathsAcrossClockBoundaryDraw() {
        command("start");
        ticks(1);
        game.eliminate(a.id, "died");
        ticks(1);
        game.eliminate(b.id, "died");
        ticks(1);
        verify(log).info("[Death Swap] Draw! No players remain.");
    }

    @Test void modeChangeQuitRejoinAndStop() {
        c = new User("C", 630);
        command("start");
        ticks(1);
        game.quit(a.id, a.player);
        game.join(a.id, "A", a.player);
        assertEquals(GameMode.SPECTATOR, a.mode);
        b.mode = GameMode.CREATIVE;
        game.eliminate(b.id, "left survival mode");
        assertEquals(GameMode.SPECTATOR, b.mode);
        command("stop");
        assertEquals(GameMode.SURVIVAL, b.mode);
        assertEquals(GameMode.SURVIVAL, a.mode);
        verify(a.player).saveData();
    }

    @Test void deadSpectatorRecoverySurvivesStopRestartAndCancelledRestore() throws IOException {
        c = new User("C", 630);
        command("start");
        ticks(1);
        when(a.player.isDead()).thenReturn(true);
        game.eliminate(a.id, "died");
        assertEquals(GameMode.SURVIVAL, a.mode);
        when(a.player.isDead()).thenReturn(false);
        game.recover(a.id, a.player);
        assertTrue(new SpectatorRecovery(file).contains(a.id));
        assertEquals(GameMode.SPECTATOR, a.mode);
        game.quit(a.id, a.player);
        command("stop");
        game = new Game(new Platform(plugin), new SpectatorRecovery(file));
        when(a.player.isDead()).thenReturn(true);
        game.join(a.id, "A", a.player);
        assertTrue(new SpectatorRecovery(file).contains(a.id));
        when(a.player.isDead()).thenReturn(false);
        a.cancelMode = true;
        game.recover(a.id, a.player);
        assertTrue(new SpectatorRecovery(file).contains(a.id));
        a.cancelMode = false;
        ticks(100);
        verify(a.player).saveData();
        assertEquals(GameMode.SURVIVAL, a.mode);
        assertTrue(new SpectatorRecovery(file).pending().isEmpty());
    }

    @Test void cancelledMoveRestoresEvenIfAnotherRollbackThrows() {
        when(a.player.teleport(b.origin)).thenReturn(false);
        when(a.player.teleport(a.origin)).thenThrow(new IllegalStateException("blocked"));
        command("start");
        ticks(1);
        command("swap");
        ticks(4);
        verify(b.player).teleport(a.origin);
        verify(b.player).teleport(b.origin);
        verify(log).warning(contains(a.id.toString()));
        assertTrue(game.status().startsWith("No match"));
        verify(log, never()).info(contains("Swapped!"));
    }

    @Test void waitsForOutstandingSuccessBeforeRollback() {
        var late = new CompletableFuture<Boolean>();
        var cancelled = new CompletableFuture<Boolean>();
        List<Location> calls = new ArrayList<>();
        var platform = new Platform(plugin) {
            @Override CompletableFuture<Boolean> teleport(Player p, Location target) {
                calls.add(target);
                if (p == a.player && target.equals(b.origin)) return cancelled;
                if (p == b.player && target.equals(a.origin)) return late;
                return CompletableFuture.completedFuture(true);
            }
        };
        var swap = new Swap(platform, java.util.Map.of(a.id, a.player, b.id, b.player),
                java.util.Map.of(a.id, b.id, b.id, a.id));
        assertEquals(Swap.Result.WAIT, swap.poll());
        cancelled.cancel(false);
        assertEquals(Swap.Result.WAIT, swap.poll());
        assertEquals(2, calls.size());
        late.complete(true);
        assertEquals(Swap.Result.FAILED, swap.poll());
        assertEquals(b.origin, swap.rollback().get(b.id));
        verify(b.player).setFallDistance(0);
    }

    @Test void cycleVisitsEverySurvivorExactlyOnce() {
        c = new User("C", 640);
        command("start", "A", "b", "C");
        ticks(1);
        command("swap");
        ticks(1);
        var targets = new java.util.HashSet<Location>();
        for (var user : List.of(a, b, c)) {
            var target = org.mockito.ArgumentCaptor.forClass(Location.class);
            verify(user.player).teleport(target.capture());
            assertNotEquals(user.origin, target.getValue());
            targets.add(target.getValue());
        }
        assertEquals(java.util.Set.of(a.origin, b.origin, c.origin), targets);
    }

    @Test void delayedBatchRechecksStopAndSessionBeforeChangingMode() throws IOException {
        List<Runnable> storage = new ArrayList<>();
        var spectators = new Spectators(new Platform(plugin) {
            @Override void persist(Runnable write) { storage.add(write); }
        }, new SpectatorRecovery(file));
        for (User user : List.of(a, b)) {
            spectators.eliminate(user.id);
            spectators.reconcile(user.id, user.player);
            assertTrue(spectators.pending(user.id));
            assertEquals(GameMode.SURVIVAL, user.mode);
        }
        assertEquals(1, storage.size());
        spectators.quit(a.id);
        spectators.end();
        storage.removeFirst().run();
        verify(a.player, never()).setGameMode(any());
        verify(b.player, never()).setGameMode(any());
        verify(b.player).saveData();
        assertEquals(java.util.Set.of(a.id), new SpectatorRecovery(file).pending());
        spectators.close();
    }

    @Test void invalidSnapshotsExpireAcrossRetries() {
        command("start");
        ticks(1);
        when(a.player.isValid()).thenReturn(false);
        command("swap");
        ticks(602);
        assertTrue(game.status().startsWith("No match"));
        verify(log).warning(contains("timed out"));
        verify(b.player, atMost(125)).getLocation();
    }

    @Test void operatorRetriesSettledReturnOnline() {
        when(a.player.teleport(b.origin)).thenReturn(false);
        when(a.player.teleport(a.origin)).thenReturn(false, true);
        command("start");
        ticks(1);
        command("swap");
        ticks(2);
        assertTrue(game.status().contains("Pending returns: 1"));
        command("retry", "A");
        ticks(1);
        verify(a.player, times(2)).teleport(a.origin);
        assertFalse(game.status().contains("Pending returns"));
    }

    @Test void dimensionTransferDefersForcedSwap() {
        command("start");
        ticks(1);
        when(a.player.isValid()).thenReturn(false);
        command("swap");
        ticks(4);
        verify(b.player, never()).teleport(any(Location.class));
        when(a.player.isValid()).thenReturn(true);
        ticks(3);
        verify(b.player).teleport(a.origin);
    }
}

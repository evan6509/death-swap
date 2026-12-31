package com.deathswap;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.EntityScheduler.EntitySchedulerTickList;
import io.papermc.paper.threadedregions.scheduler.FoliaEntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaRegionScheduler;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Folia task submission, tick lists, clock, migration and retirement.
 * The world queues, Minecraft handles and actual teleport results are fixtures. */
class FoliaTest {
    private final Plugin plugin = mock(Plugin.class);
    private final Server server = mock(Server.class);
    private final Logger logger = mock(Logger.class);
    private final FoliaGlobalRegionScheduler global = new FoliaGlobalRegionScheduler();
    private final ExecutorService west = Executors.newSingleThreadExecutor();
    private final ExecutorService east = Executors.newSingleThreadExecutor();
    private Platform platform;
    private Game game;
    private Runnable cancel;
    private User a, b;

    private class User {
        final Player player = mock(Player.class);
        final UUID id;
        final CraftEntity craft = new CraftEntity();
        final CraftWorld world = mock(CraftWorld.class);
        final Location origin;
        final CompletableFuture<Boolean> move = new CompletableFuture<>();
        ExecutorService region;

        User(UUID id, String name, int x, ExecutorService owner) throws Exception {
            this.id = id;
            migrate(owner);
            var thread = craft.getHandleRaw().owner;
            var chunk = x >> 4;
            when(world.getHandle()).thenReturn(new ServerLevel(chunk, -1, owner));
            when(server.isOwnedByCurrentRegion(world, chunk, -1)).thenAnswer(call -> Thread.currentThread() == thread);
            when(world.isChunkLoaded(chunk, -1)).thenAnswer(call -> {
                assertSame(thread, Thread.currentThread());
                return true;
            });
            origin = new Location(world, x, 80.25, -0.5, 25, 50);
            when(player.getScheduler()).thenReturn(new FoliaEntityScheduler(craft));
            when(server.isOwnedByCurrentRegion(player)).thenAnswer(call -> TickThread.isTickThreadFor(craft.getHandleRaw()));
            when(player.isOnline()).thenAnswer(call -> {
                TickThread.ensureTickThread(craft.getHandleRaw(), "Off-region player read");
                return true;
            });
            when(player.isValid()).thenReturn(true);
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            when(player.getLocation()).thenAnswer(call -> {
                TickThread.ensureTickThread(craft.getHandleRaw(), "Off-region snapshot");
                return origin;
            });
            when(player.teleportAsync(any(Location.class))).thenAnswer(call -> {
                TickThread.ensureTickThread(craft.getHandleRaw(), "Off-region teleport");
                return origin.equals(call.getArgument(0)) ? CompletableFuture.completedFuture(true) : move;
            });
            doAnswer(call -> {
                TickThread.ensureTickThread(craft.getHandleRaw(), "Off-region velocity");
                return null;
            }).when(player).setVelocity(any());
            game.join(id, name, player);
        }

        void migrate(ExecutorService next) throws Exception {
            region = next;
            next.submit(() -> {
                craft.getHandleRaw().owner = Thread.currentThread();
                craft.taskScheduler.registerTo(new EntitySchedulerTickList());
            }).get();
        }

        void tick() throws Exception {
            region.submit(craft.taskScheduler::executeTick).get();
        }

        void retire() throws Exception {
            region.submit(() -> {
                craft.getHandleRaw().owner = null;
                craft.taskScheduler.retire();
            }).get();
        }
    }

    @BeforeEach void start(@TempDir Path dir) throws Exception {
        when(plugin.getServer()).thenReturn(server);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);
        when(server.getGlobalRegionScheduler()).thenReturn(global);
        when(server.getRegionScheduler()).thenReturn(new FoliaRegionScheduler());
        platform = assertInstanceOf(RegionPlatform.class, Platform.create(plugin));
        game = new Game(platform, new SpectatorRecovery(dir.resolve("spectators.txt")));
        cancel = platform.clock(game::tick);
        a = new User(UUID.randomUUID(), "A", -2001, west);
        b = new User(UUID.randomUUID(), "B", 2409, east);
        game.command(new String[]{"start"}, null, message -> fail(message));
        a.tick();
        b.tick();
        global.tick();
        assertTrue(game.status().contains("2 players remain"));
    }

    @AfterEach void close() {
        if (cancel != null) cancel.run();
        west.close();
        east.close();
    }

    private void prepare() throws Exception {
        game.command(new String[]{"swap"}, null, message -> fail(message));
        global.tick();
        a.tick();
        b.tick();
        global.tick();
        // Drain each region's destination queue before the next clock task.
        west.submit(() -> {}).get();
        east.submit(() -> {}).get();
        global.tick();
        verify(a.player, never()).teleportAsync(any(Location.class));
    }

    private void launch() throws Exception {
        prepare();
        a.tick();
        b.tick();
        verify(a.player).teleportAsync(b.origin);
        verify(b.player).teleportAsync(a.origin);
        verify(server, never()).getScheduler();
    }

    @Test void resetsOnNewOwnerNotCompletionThread() throws Exception {
        launch();
        a.move.complete(true);
        b.move.complete(true);
        verify(a.player, never()).setVelocity(any());
        a.migrate(east);
        b.migrate(west);
        assertThrows(IllegalStateException.class, a.craft.taskScheduler::executeTick);
        a.tick();
        b.tick();
        global.tick();
        verify(a.player).setVelocity(new Vector());
        verify(b.player).setFallDistance(0);
        assertTrue(game.status().contains("Swaps: 1"));
        verify(a.player, never()).teleport(any(Location.class));
    }

    @Test void waitsForDelayedSuccessAfterCancellationAndRollsBack() throws Exception {
        launch();
        a.move.cancel(false);
        global.tick();
        a.tick();
        b.tick();
        verify(b.player, never()).teleportAsync(b.origin);
        b.move.complete(true);
        b.tick();
        global.tick();
        a.tick();
        b.tick();
        verify(b.player).teleportAsync(b.origin);
        assertTrue(game.status().startsWith("No match"));
        verify(logger, never()).info(contains("Swapped!"));
    }

    @Test void rejectedAsyncTeleportStopsAfterPartialSuccess() throws Exception {
        launch();
        b.move.complete(true);
        b.tick();
        a.move.complete(false);
        global.tick();
        b.tick();
        verify(b.player).teleportAsync(b.origin);
        assertTrue(game.status().startsWith("No match"));
        verify(logger, never()).info(contains("Swapped!"));
    }

    @Test void quitWithUnresolvedMoveRollsBackSurvivorAndReconnect() throws Exception {
        launch();
        b.move.complete(true);
        b.tick();
        a.retire();
        game.quit(a.id, a.player);
        global.tick();
        b.tick();
        verify(b.player).teleportAsync(b.origin);
        global.tick();
        global.tick();
        verify(logger).info("[Death Swap] B wins!");
        var rejoined = new User(a.id, "A", -2001, west);
        rejoined.tick();
        verify(rejoined.player).teleportAsync(a.origin);
        verify(a.player, never()).teleportAsync(a.origin);
        a.move.complete(true);
        verify(a.player, never()).setVelocity(any());
    }

    @Test void timedOutParticipantRollsBackOnlyAfterLateCompletion() throws Exception {
        launch();
        a.move.complete(true);
        a.tick();
        for (int i = 0; i < 601; i++) global.tick();
        a.tick();
        b.tick();
        assertTrue(game.status().startsWith("No match"));
        verify(a.player).teleportAsync(a.origin);
        verify(b.player, never()).teleportAsync(b.origin);
        b.move.complete(true);
        b.tick();
        global.tick();
        b.tick();
        verify(b.player).teleportAsync(b.origin);
        verify(logger, never()).info(contains("Swapped!"));
    }

    @Test void stopBetweenDispatchAndEntityTickPreventsMoves() throws Exception {
        prepare();
        game.command(new String[]{"stop"}, null, message -> fail(message));
        a.tick();
        b.tick();
        global.tick();
        verify(a.player, never()).teleportAsync(any(Location.class));
        verify(b.player, never()).teleportAsync(any(Location.class));
        assertTrue(game.status().startsWith("No match"));
    }

    @Test void trapDeathBeforeCleanupPreservesAcceptedCycle() throws Exception {
        game.command(new String[]{"stop"}, null, message -> fail(message));
        var c = new User(UUID.randomUUID(), "C", 66, west);
        game.command(new String[]{"start"}, null, message -> fail(message));
        a.tick(); b.tick(); c.tick(); global.tick();
        game.command(new String[]{"swap"}, null, message -> fail(message));
        global.tick();
        a.tick(); b.tick(); c.tick(); global.tick();
        west.submit(() -> {}).get();
        east.submit(() -> {}).get();
        global.tick();
        a.tick(); b.tick(); c.tick();
        a.move.complete(true);
        b.move.complete(true);
        c.move.complete(true);
        when(c.player.isDead()).thenReturn(true);
        game.eliminate(c.id, "died");
        global.tick();
        a.tick(); b.tick(); c.tick();
        verify(c.player, never()).setVelocity(any());
        assertTrue(game.status().contains("2 players remain"));
        assertTrue(game.status().contains("Swaps: 1"));
    }

    @Test void quitBeforeSnapshotsReselectsRemainingPair() throws Exception {
        game.command(new String[]{"stop"}, null, message -> fail(message));
        var c = new User(UUID.randomUUID(), "C", 66, west);
        game.command(new String[]{"start"}, null, message -> fail(message));
        a.tick();
        b.tick();
        c.tick();
        global.tick();
        game.command(new String[]{"swap"}, null, message -> fail(message));
        global.tick();
        c.retire();
        game.quit(c.id, c.player);
        global.tick();
        a.tick();
        b.tick();
        global.tick();
        west.submit(() -> {}).get();
        east.submit(() -> {}).get();
        global.tick();
        a.tick();
        b.tick();
        verify(c.player, never()).teleportAsync(any(Location.class));
        verify(a.player).teleportAsync(b.origin);
        verify(b.player).teleportAsync(a.origin);
        assertTrue(game.status().contains("2 players remain"));
    }

    @Test void queuedSpectatorChangeCannotOutliveMatch() throws Exception {
        game.eliminate(a.id, "died");
        game.command(new String[]{"stop"}, null, message -> fail(message));
        a.tick();
        verify(a.player, never()).setGameMode(GameMode.SPECTATOR);
    }

    @Test void retirementBeforeAndAfterSubmission() throws Exception {
        prepare();
        a.retire();
        b.tick();
        b.move.complete(true);
        b.tick();
        global.tick();
        b.tick();
        verify(b.player).teleportAsync(b.origin);
        verify(a.player, never()).teleportAsync(any(Location.class));
        var rejected = platform.onPlayer(a.player, () -> fail("Retired entity was accessed"));
        assertTrue(rejected.isCompletedExceptionally());
        assertTrue(game.status().startsWith("No match"));
    }

    @Test void rejectsWrongChunkAndEntityOwnership() throws Exception {
        doReturn(false).when(server).isOwnedByCurrentRegion(a.world, -2001 >> 4, -1);
        prepare();
        verify(a.world, never()).isChunkLoaded(anyInt(), anyInt());
        verify(b.player, never()).teleportAsync(any(Location.class));
        assertTrue(game.status().startsWith("No match"));
        doReturn(false).when(server).isOwnedByCurrentRegion(b.player);
        var task = platform.onPlayer(b.player, () -> fail("Wrong owner"));
        b.tick();
        assertTrue(task.isCompletedExceptionally());
    }
}

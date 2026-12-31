package com.deathswap;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class DeathSwapGameTests {
    public static final class SelectorFixture {
        static String current;
        public static boolean isModifierActive(String id) { return id.equals(current); }
    }

    @GameTest
    public void linkedSelectionTracksStandbyChangesAndFailsSafe(GameTestHelper helper) {
        var active = LinkedHardcore.selector(SelectorFixture.class, true);
        for (String choice : List.of("none", "deathswap", "manhunt", "sharedvitals", "deathswap")) {
            SelectorFixture.current = choice;
            helper.assertTrue(active.getAsBoolean() == choice.equals("deathswap"), "Selection follows " + choice);
        }
        helper.assertTrue(!LinkedHardcore.selector(Object.class, true).getAsBoolean(),
                "No selector with other modifiers stays inactive");
        helper.assertTrue(LinkedHardcore.selector(Object.class, false).getAsBoolean(),
                "Legacy single modifier still works");
        helper.succeed();
    }

    @GameTest
    public void linkedClockPausesAndRecoversWithoutEliminatingPlayers(GameTestHelper helper) throws IOException {
        var server = helper.getLevel().getServer();
        var a = player(helper, 1);
        var b = player(helper, 3);
        var online = new java.util.ArrayList<>(List.of(a, b));
        var file = recoveryFile(helper);
        var round = new LinkedRound(server, file, "first", 10, id -> "first", () -> online);
        var destination = b.position();
        for (int i = 0; i < 100; i++) round.tick();
        online.remove(b);
        for (int i = 0; i < 250; i++) round.tick();
        helper.assertTrue(!round.swapNow() && !a.isSpectator(), "Disconnect pauses without a win or mode change");
        round.save();
        var restarted = new LinkedRound(server, file, "first", 10, id -> "first", () -> online);
        online.add(b);
        for (int i = 0; i < 99; i++) restarted.tick();
        helper.assertTrue(!a.position().equals(destination), "Remaining clock survived restart");
        restarted.tick();
        helper.assertTrue(a.position().equals(destination), "Reconnect resumes scheduled swaps");
        helper.succeed();
    }

    @GameTest
    public void linkedDeathClosesOnlyThisGeneration(GameTestHelper helper) throws IOException {
        var server = helper.getLevel().getServer();
        var a = player(helper, 1);
        var b = player(helper, 3);
        var c = player(helper, 5);
        var online = List.of(a, b, c);
        var file = recoveryFile(helper);
        var prepared = new java.util.ArrayList<UUID>();
        var round = new LinkedRound(server, file, "first", 10, id -> {
            helper.assertTrue(!Files.exists(file), "Death intent precedes closure");
            prepared.add(id);
            return "first";
        }, () -> online);
        round.died(a.getUUID());
        round.died(b.getUUID());
        round.tick();
        helper.assertTrue(prepared.equals(List.of(a.getUUID())) && !round.swapNow(), "First death closes all swaps");
        helper.assertTrue(online.stream().allMatch(ServerPlayer::isSpectator), "No last-survivor restoration");
        var restarted = new LinkedRound(server, file, "first", 10, id -> "first", () -> online);
        a.setGameMode(GameType.SURVIVAL);
        helper.assertTrue(restarted.protect(a) && a.isSpectator() && !restarted.swapNow(), "Rejoin stays closed");
        try {
            new LinkedRound(server, file, "second", 10, id -> "second", () -> online);
            throw new AssertionError("Mismatched generation accepted");
        } catch (IOException expected) { }
        var fresh = new LinkedRound(server, recoveryFile(helper), "second", 10, id -> "second", () -> online);
        online.forEach(p -> p.setGameMode(GameType.SURVIVAL));
        helper.assertTrue(fresh.swapNow(), "Fresh world starts independently");
        fresh.transfer();
        helper.assertTrue(!fresh.swapNow() && b.isSpectator(), "Proxy transfer closes even without a local death");
        helper.succeed();
    }

    @GameTest
    public void linkedDeathRequiresMatchingDurableIntent(GameTestHelper helper) throws IOException {
        var server = helper.getLevel().getServer();
        var file = recoveryFile(helper);
        var round = new LinkedRound(server, file, "world", 10, id -> "stale", List::of);
        try {
            round.died(UUID.randomUUID());
            throw new AssertionError("Wrong death generation accepted");
        } catch (IllegalStateException expected) { }
        helper.assertTrue(!Files.exists(file), "No completion recorded without matching death intent");
        var empty = new LinkedRound(server, file, "world", 10, id -> "world", List::of);
        empty.died(UUID.randomUUID());
        var restored = new LinkedRound(server, file, "world", 10, id -> "world", List::of);
        helper.assertTrue(restored.status().contains("transfer"), "Death closes before a second player arrives");
        helper.succeed();
    }

    @GameTest
    public void linkedModeRejectsCompetingController(GameTestHelper helper) throws IOException {
        var dir = Files.createTempDirectory("deathswap-linked");
        try {
            helper.assertTrue(LinkedHardcore.interval(dir) == 300, "Default linked interval");
            Files.writeString(dir.resolve("linked.json"), "{\"swapIntervalSeconds\":15}");
            helper.assertTrue(LinkedHardcore.interval(dir) == 15, "Linked interval");
            Files.writeString(dir.resolve("network.json"), """
                    {"enabled":true,"serverId":"a","generationId":"abcdefab-1234-1234-1234-abcdefabcdef",
                     "swapIntervalSeconds":10,"startCountdownSeconds":5}
                    """);
            try {
                LinkedHardcore.interval(dir);
                throw new AssertionError("Competing controller accepted");
            } catch (IllegalStateException expected) { }
        } finally {
            Files.deleteIfExists(dir.resolve("network.json"));
            Files.deleteIfExists(dir.resolve("linked.json"));
            Files.delete(dir);
        }
        helper.succeed();
    }

    @GameTest
    public void swapsSnapshotsAndKeepsInventories(GameTestHelper helper) {
        var a = player(helper, 1);
        var b = player(helper, 3);
        Vec3 fromA = a.position(), fromB = b.position();
        a.setYRot(35); b.setYRot(160);
        a.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 7));
        b.getInventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 2));
        a.setDeltaMovement(1, -2, 3);
        a.fallDistance = 30;
        PlayerSwapper.swap(List.of(a, b), Map.of(a.getUUID(), b.getUUID(), b.getUUID(), a.getUUID()));
        helper.assertTrue(a.position().equals(fromB) && b.position().equals(fromA), "Both original snapshots used");
        helper.assertTrue(a.getYRot() == 160 && b.getYRot() == 35, "Facing follows destination");
        helper.assertTrue(a.getInventory().getItem(0).is(Items.DIAMOND)
                && a.getInventory().getItem(0).getCount() == 7, "First inventory kept");
        helper.assertTrue(b.getInventory().getItem(0).is(Items.GOLD_INGOT), "Second inventory kept");
        helper.assertTrue(a.getDeltaMovement().equals(Vec3.ZERO) && a.fallDistance == 0, "Carried fall momentum reset");
        helper.succeed();
    }

    @GameTest
    public void wakesSleepingPlayersBeforeCapturingDestinations(GameTestHelper helper) {
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
        }
        var foot = new BlockPos(0, 1, 1);
        var head = foot.east();
        var bed = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
        helper.setBlock(foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
        helper.setBlock(head, bed.setValue(BedBlock.PART, BedPart.HEAD));
        var a = player(helper, 1); var b = player(helper, 3);
        Vec3 fromB = b.position();
        a.startSleeping(helper.absolutePos(head));
        helper.assertTrue(a.isSleeping() && helper.getBlockState(head).getValue(BedBlock.OCCUPIED),
                "Participant is sleeping in an occupied bed");
        Vec3 sleepingPosition = a.position();
        Vec3 awakePosition = BedBlock.findStandUpPosition(a.getType(), helper.getLevel(),
                helper.absolutePos(head), Direction.EAST, a.getYRot()).orElseThrow();
        helper.assertTrue(!awakePosition.equals(sleepingPosition), "Wake-up changes the destination position");

        try {
            PlayerSwapper.swap(List.of(a, b), Map.of(a.getUUID(), a.getUUID(), b.getUUID(), a.getUUID()));
            throw new AssertionError("Invalid swap accepted");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(a.isSleeping() && a.position().equals(sleepingPosition)
                    && b.position().equals(fromB) && helper.getBlockState(head).getValue(BedBlock.OCCUPIED),
                    "Rejected swap leaves the sleeper and bed unchanged");
        }

        PlayerSwapper.swap(List.of(a, b), Map.of(a.getUUID(), b.getUUID(), b.getUUID(), a.getUUID()));

        helper.assertTrue(!a.isSleeping() && a.getSleepingPos().isEmpty() && a.getPose() == Pose.STANDING,
                "Sleeping state and pose cleared before the swap finishes");
        helper.assertTrue(!helper.getBlockState(head).getValue(BedBlock.OCCUPIED)
                && !helper.getBlockState(foot).getValue(BedBlock.OCCUPIED), "Both halves of the original bed released");
        helper.assertTrue(a.position().equals(fromB), "Woken participant receives the other original position");
        helper.assertTrue(b.position().equals(awakePosition), "Other participant receives the post-wake position, not the sleep pose");
        helper.succeed();
    }

    @GameTest
    public void threePlayersEachReceiveDistinctLocations(GameTestHelper helper) {
        var a = player(helper, 1); var b = player(helper, 2); var c = player(helper, 3);
        Vec3 fromA = a.position(), fromB = b.position(), fromC = c.position();
        PlayerSwapper.swap(List.of(a, b, c), Map.of(a.getUUID(), b.getUUID(), b.getUUID(), c.getUUID(), c.getUUID(), a.getUUID()));
        helper.assertTrue(a.position().equals(fromB) && b.position().equals(fromC) && c.position().equals(fromA),
                "Three-player cycle uses original positions");
        helper.succeed();
    }

    @GameTest
    public void swapsAcrossDimensions(GameTestHelper helper) {
        var a = player(helper, 1); var b = player(helper, 3);
        var other = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(other != null, "Nether exists");
        helper.assertTrue(b.teleportTo(other, 0.5, 100, 0.5, Set.of(), 90, 0, true), "Setup moves second player to Nether");
        Vec3 fromA = a.position(), fromB = b.position();
        PlayerSwapper.swap(List.of(a, b), Map.of(a.getUUID(), b.getUUID(), b.getUUID(), a.getUUID()));
        helper.assertTrue(a.level() == other && a.position().equals(fromB), "First player receives Nether location");
        helper.assertTrue(b.level() == helper.getLevel() && b.position().equals(fromA), "Second player receives Overworld location");
        a.teleportTo(helper.getLevel(), fromA.x, fromA.y, fromA.z, Set.of(), 0, 0, true);
        helper.succeed();
    }

    @GameTest
    public void invalidSwapDoesNotMoveAnyone(GameTestHelper helper) {
        var a = player(helper, 1); var b = player(helper, 3);
        Vec3 fromA = a.position(), fromB = b.position();
        try {
            PlayerSwapper.swap(List.of(a, b), Map.of(a.getUUID(), a.getUUID(), b.getUUID(), a.getUUID()));
            throw new AssertionError("Duplicate destination accepted");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(a.position().equals(fromA) && b.position().equals(fromB), "Rejected before any teleport");
        }
        helper.succeed();
    }

    @GameTest
    public void rejectedTeleportLeavesUnattemptedPlayerAlone(GameTestHelper helper) {
        var a = player(helper, 1); var b = player(helper, 2); var c = player(helper, 3);
        var fromA = a.position();
        var fromC = c.position();
        var velocity = new Vec3(1, -2, 3);
        c.setDeltaMovement(velocity);
        c.fallDistance = 24;
        var destinations = new LinkedHashMap<UUID, UUID>();
        destinations.put(a.getUUID(), b.getUUID());
        destinations.put(b.getUUID(), c.getUUID());
        destinations.put(c.getUUID(), a.getUUID());
        ((TestPlayer) b).rejectNext = true;
        try {
            PlayerSwapper.swap(List.of(a, b, c), destinations);
            throw new AssertionError("Rejected teleport reported success");
        } catch (IllegalStateException expected) {
            helper.assertTrue(a.position().equals(fromA), "First move was rolled back");
            helper.assertTrue(c.position().equals(fromC) && c.getDeltaMovement().equals(velocity)
                    && c.fallDistance == 24, "Rollback never touched the third player");
        }
        helper.succeed();
    }

    @GameTest
    public void disconnectDuringLastMoveRollsBackAndPauses(GameTestHelper helper) throws IOException {
        var a = (TestPlayer) player(helper, 1); var b = (TestPlayer) player(helper, 3);
        var game = game(helper, List.of(a, b));
        game.setManagedNetwork(true);
        game.setInterval(10);
        game.start(List.of(a, b));
        a.setDeltaMovement(0, -1, 0);
        a.fallDistance = 14;
        var fromA = PlayerSwapper.Location.capture(a);
        var fromB = PlayerSwapper.Location.capture(b);
        int[] moves = {0};
        a.afterMove = b.afterMove = () -> {
            if (++moves[0] == 2) a.channel.close().syncUninterruptibly();
        };
        for (int tick = 0; tick < 200; tick++) game.tick();
        helper.assertTrue(game.paused() && game.running() && game.status().contains("Swaps: 0"),
                "Closing during the last move pauses without consuming the swap or rotating the world");
        helper.assertTrue(fromA.equals(PlayerSwapper.Location.capture(a)) && fromB.equals(PlayerSwapper.Location.capture(b)),
                "Rollback restores positions, velocity and fall distance");
        game.stop("Test cleanup");
        helper.succeed();
    }

    @GameTest
    public void stalePortalsCannotFireAfterSwap(GameTestHelper helper) {
        var a = (TestPlayer) player(helper, 1); var b = (TestPlayer) player(helper, 3);
        var nether = (Portal) Blocks.NETHER_PORTAL;
        a.portalProcess = new PortalProcessor(nether, a.blockPosition());
        int delay = nether.getPortalTransitionTime(a.level(), a);
        for (int i = 0; i < delay; i++) {
            helper.assertTrue(!a.portalProcess.processPortalTeleportation(a.level(), a, true), "Portal still charging");
            a.portalProcess.setAsInsidePortalThisTick(true);
        }
        b.portalProcess = new PortalProcessor((Portal) Blocks.END_PORTAL, b.blockPosition());
        PlayerSwapper.swap(List.of(a, b), Map.of(a.getUUID(), b.getUUID(), b.getUUID(), a.getUUID()));
        a.tickPortal();
        b.tickPortal();
        helper.assertTrue(a.portalProcess == null && b.portalProcess == null && a.level() == helper.getLevel()
                && b.level() == helper.getLevel(), "The next vanilla portal tick ignores both old entries");
        helper.succeed();
    }

    @GameTest
    public void endCreditsDeferDueSwapUntilAliveRespawn(GameTestHelper helper) throws IOException {
        var server = helper.getLevel().getServer();
        var a = player(helper, 1); var b = player(helper, 3);
        var game = new DeathSwapGame(server, server.getPlayerList()::getPlayer, new SpectatorRecovery(recoveryFile(helper)));
        game.setInterval(10);
        game.start(List.of(a, b));
        for (int tick = 0; tick < 199; tick++) game.tick();
        a.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 7));
        a.teleportTo(server.getLevel(Level.END), 0.5, 100, 0.5, Set.of(), 0, 0, true);
        a.hasChangedDimension();
        a.showEndCredits();
        for (int tick = 0; tick < 30; tick++) game.tick();
        helper.assertTrue(a.wonGame && !a.isAlive() && game.isActiveParticipant(a.getUUID())
                && game.status().contains("Swaps: 0"), "Credits keep the player alive in the match and the swap due");
        a.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        var returned = server.getPlayerList().getPlayer(a.getUUID());
        returned.hasChangedDimension();
        var fromB = b.position();
        game.tick();
        game.tick();
        helper.assertTrue(returned != a && returned.position().equals(fromB) && game.status().contains("Swaps: 1")
                && returned.getInventory().getItem(0).getCount() == 7, "Alive respawn keeps items and swaps once");
        game.stop("Test complete");
        helper.succeed();
    }

    @GameTest
    public void timerTriggersSwapAndResets(GameTestHelper helper) throws IOException {
        var a = player(helper, 1); var b = player(helper, 3);
        var game = game(helper, List.of(a, b));
        game.setInterval(10);
        game.start(List.of(a, b));
        Vec3 fromA = a.position(), fromB = b.position();
        for (int tick = 0; tick < 199; tick++) game.tick();
        helper.assertTrue(a.position().equals(fromA), "Timer does not move players early");
        game.tick();
        helper.assertTrue(a.position().equals(fromB) && b.position().equals(fromA), "Timer moves both players");
        helper.assertTrue(game.status().contains("10 seconds") && game.status().contains("Swaps: 1"), "Timer reset after swap");
        game.stop("Test complete");
        helper.succeed();
    }

    @GameTest
    public void eliminatedRespawnSpectatesAndStopRestores(GameTestHelper helper) throws IOException {
        var a = player(helper, 1); var b = player(helper, 2); var c = player(helper, 3);
        var game = game(helper, List.of(a, b, c));
        game.start(List.of(a, b, c));
        a.setHealth(0);
        game.eliminate(a, "died");
        a.setHealth(20);
        game.joinedOrRespawned(a);
        helper.assertTrue(a.gameMode() == GameType.SPECTATOR, "Eliminated player spectates after respawn");
        game.tick();
        helper.assertTrue(game.running() && game.status().contains("2 players remain"), "Two remaining players continue");
        game.stop("Test stopped");
        helper.assertTrue(a.gameMode() == GameType.SURVIVAL && !game.running(), "Stop restores survival");
        helper.succeed();
    }

    @GameTest
    public void disconnectEndsMatchAndWinnerStaysSurvival(GameTestHelper helper) throws IOException {
        var a = player(helper, 1); var b = player(helper, 3);
        var game = game(helper, List.of(a, b));
        game.start(List.of(a, b));
        game.disconnected(a);
        game.tick();
        helper.assertTrue(!game.running(), "Last survivor ends the match");
        helper.assertTrue(a.gameMode() == GameType.SURVIVAL && b.gameMode() == GameType.SURVIVAL,
                "All online players restored at match end");
        helper.succeed();
    }

    @GameTest
    public void simultaneousDeathsEndWithoutWinner(GameTestHelper helper) throws IOException {
        var a = player(helper, 1); var b = player(helper, 3);
        var game = game(helper, List.of(a, b));
        game.start(List.of(a, b));
        a.setHealth(0);
        game.eliminate(a, "died");
        try {
            game.swapNow();
            throw new AssertionError("Forced swap accepted after death");
        } catch (IllegalStateException expected) {
            helper.assertTrue(game.running(), "Forced swap cannot decide a winner mid-tick");
        }
        b.setHealth(0);
        game.eliminate(b, "died");
        helper.assertTrue(game.running(), "Finish is deferred until end of tick");
        game.tick();
        helper.assertTrue(!game.running(), "All players eliminated ends the match");
        helper.succeed();
    }

    @GameTest
    public void reconnectAfterRestartRestoresManagedSpectator(GameTestHelper helper) throws IOException {
        var a = player(helper, 1); var b = player(helper, 2); var c = player(helper, 3);
        var file = recoveryFile(helper);
        Map<UUID, ServerPlayer> online = new HashMap<>();
        for (var player : List.of(a, b, c)) online.put(player.getUUID(), player);
        var recovery = new SpectatorRecovery(file);
        var game = new DeathSwapGame(helper.getLevel().getServer(), online::get, recovery);
        game.start(List.of(a, b, c));
        game.eliminate(a, "died");
        online.remove(a.getUUID());
        game.stop("Test stopped");
        helper.assertTrue(a.gameMode() == GameType.SPECTATOR && recovery.contains(a.getUUID()), "Offline player retained for recovery");
        var restarted = new DeathSwapGame(helper.getLevel().getServer(), online::get, new SpectatorRecovery(file));
        online.put(a.getUUID(), a);
        restarted.joinedOrRespawned(a);
        helper.assertTrue(a.gameMode() == GameType.SURVIVAL && new SpectatorRecovery(file).pending().isEmpty(),
                "Persisted recovery restores player after restart");
        helper.succeed();
    }

    @GameTest
    public void failedBulkSaveRetainsRecoveryUntilVerified(GameTestHelper helper) throws IOException {
        var server = helper.getLevel().getServer();
        var players = List.of(player(helper, 1), player(helper, 2), player(helper, 3));
        var file = recoveryFile(helper);
        var journal = new SpectatorRecovery(file);
        int[] saves = {0};
        var game = new DeathSwapGame(server, server.getPlayerList()::getPlayer, journal, () -> saves[0]++);
        game.spectateAll(players);
        server.getPlayerList().saveAll();
        helper.assertTrue(!game.restorePlayers(players) && saves[0] == 1 && new SpectatorRecovery(file).pending().size() == 3,
                "An unreported save failure retains all records on disk");
        var retry = new DeathSwapGame(server, server.getPlayerList()::getPlayer, new SpectatorRecovery(file), () -> {
            saves[0]++;
            server.getPlayerList().saveAll();
        });
        helper.assertTrue(retry.restorePlayers(players) && saves[0] == 2 && new SpectatorRecovery(file).pending().isEmpty(),
                "One verified bulk save clears the batch after restart");
        helper.succeed();
    }

    @GameTest
    public void registeredEventsHandleDeathRespawnAndDisconnect(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var a = player(helper, 1); var b = player(helper, 2); var c = player(helper, 3);
        var game = DeathSwapMod.game(server);
        try {
            game.start(List.of(a, b, c));
            // Exercise the real death path without newly connected players' spawn protection.
            a.setHealth(0);
            a.die(a.damageSources().genericKill());
            helper.assertTrue(game.status().contains("2 players remain"), "Registered death hook eliminates player");
            a.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
            var respawned = a.connection.player;
            helper.assertTrue(respawned.gameMode() == GameType.SPECTATOR, "Registered respawn hook sets spectator mode");
            // Drive the public Fabric callback, then vanilla's disconnect cleanup.
            ServerPlayConnectionEvents.DISCONNECT.invoker().onPlayDisconnect(b.connection, server);
            helper.assertTrue(game.status().contains("2 players remain"), "Early networking callback cannot mutate the match");
            helper.assertTrue(b.gameMode() == GameType.SURVIVAL, "Disconnect hook does not change mode or send packets");
            b.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test disconnect")));
            helper.assertTrue(game.status().contains("1 players remain"), "Server-thread leave eliminates exactly once");
            ServerTickEvents.END_SERVER_TICK.invoker().onEndTick(server);
            helper.assertTrue(!game.running(), "Registered tick hook resolves the winner");
            helper.assertTrue(respawned.gameMode() == GameType.SURVIVAL && c.gameMode() == GameType.SURVIVAL,
                    "Match end restores the respawned player and keeps winner in survival");
            server.getPlayerList().remove(respawned);
        } finally { game.stop("Test cleanup"); }
        helper.succeed();
    }

    @GameTest
    public void startsWithListedNamesAndPreservesSelectorSupport(GameTestHelper helper) throws Exception {
        var restore = isolateCommandPlayers(helper);
        var a = commandPlayer(helper, 1); var b = commandPlayer(helper, 3); var c = commandPlayer(helper, 5);
        var server = helper.getLevel().getServer();
        var game = DeathSwapMod.game(server);
        var dispatcher = server.getCommands().getDispatcher();
        var source = a.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER);
        String names = a.getPlainTextName() + " " + b.getPlainTextName();
        try {
            helper.assertTrue(dispatcher.execute("deathswap start " + names, source) == 1,
                    "Two space-separated names start a match");
            helper.assertTrue(game.isActiveParticipant(a.getUUID()) && game.isActiveParticipant(b.getUUID())
                    && !game.isActiveParticipant(c.getUUID()), "Only the listed players participate");
            game.stop("Test cleanup");
            helper.assertTrue(dispatcher.execute("deathswap start " + names + " " + c.getPlainTextName()
                    + " " + a.getPlainTextName(), source) == 1, "Longer lists allow repeated names");
            helper.assertTrue(game.isActiveParticipant(c.getUUID()) && game.status().startsWith("3 players remain"),
                    "Each selected player is included once");
            game.stop("Test cleanup");
            helper.assertTrue(dispatcher.execute("deathswap start " + names + " MissingPlayer", source) == 0
                    && !game.running(), "Unknown names do not partially start a match");
            helper.assertTrue(dispatcher.execute("deathswap start @a[gamemode=survival]", source) == 1,
                    "Existing selector syntax still starts a match");
            for (String prefix : List.of("deathswap start " + a.getPlainTextName() + " Cmd",
                    "deathswap start " + names + " Cmd")) {
                var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(prefix, source)).get();
                helper.assertTrue(suggestions.getList().stream().anyMatch(s -> s.getText().equals(c.getPlainTextName())),
                        "Additional player names have tab completion");
            }
        } finally {
            game.stop("Test cleanup");
            restore.run();
        }
        helper.succeed();
    }

    @GameTest
    public void exceptStartsWithOtherEligiblePlayersOnly(GameTestHelper helper) throws Exception {
        var restore = isolateCommandPlayers(helper);
        var a = commandPlayer(helper, 1); var b = commandPlayer(helper, 3); var excluded = commandPlayer(helper, 5);
        var creative = commandPlayer(helper, 7);
        creative.setGameMode(GameType.CREATIVE);
        var server = helper.getLevel().getServer();
        var game = DeathSwapMod.game(server);
        var dispatcher = server.getCommands().getDispatcher();
        var source = a.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER);
        Vec3 excludedPosition = excluded.position();
        try {
            helper.assertTrue(dispatcher.execute("deathswap except " + excluded.getPlainTextName(), source) == 1,
                    "Except starts a match immediately");
            helper.assertTrue(game.isActiveParticipant(a.getUUID()) && game.isActiveParticipant(b.getUUID())
                    && !game.isActiveParticipant(excluded.getUUID()) && !game.isActiveParticipant(creative.getUUID()),
                    "Only other living survival players participate");
            game.swapNow();
            helper.assertTrue(excluded.position().equals(excludedPosition) && excluded.gameMode() == GameType.SURVIVAL,
                    "Excluded player is neither swapped nor forced into spectator mode");
            game.stop("Test cleanup");
            helper.assertTrue(dispatcher.execute("deathswap start", source) == 1
                    && game.isActiveParticipant(excluded.getUUID()), "Exclusion does not carry over to later matches");
        } finally {
            game.stop("Test cleanup");
            restore.run();
        }
        helper.succeed();
    }

    @GameTest
    public void exceptRejectsTooFewPlayersUnknownNamesAndManagedRounds(GameTestHelper helper) throws Exception {
        var restore = isolateCommandPlayers(helper);
        var a = commandPlayer(helper, 1); var b = commandPlayer(helper, 3);
        var server = helper.getLevel().getServer();
        var game = DeathSwapMod.game(server);
        var dispatcher = server.getCommands().getDispatcher();
        var source = a.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER);
        try {
            helper.assertTrue(dispatcher.execute("deathswap except " + a.getPlainTextName(), source) == 0
                    && !game.running(), "Excluding one of two players cannot start a match");
            try {
                dispatcher.execute("deathswap except MissingPlayer", source);
                throw new AssertionError("Unknown excluded player accepted");
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { }
            helper.assertTrue(!game.running(), "Unknown excluded player does not start a match");
            commandPlayer(helper, 5);
            game.setManagedNetwork(true);
            helper.assertTrue(dispatcher.execute("deathswap except " + a.getPlainTextName(), source) == 0,
                    "Except cannot override managed rounds");
            helper.assertTrue(dispatcher.execute("deathswap start " + a.getPlainTextName() + " " + b.getPlainTextName(),
                    source) == 0 && !game.running(), "Listed names cannot override managed rounds");
        } finally {
            game.setManagedNetwork(false);
            game.stop("Test cleanup");
            restore.run();
        }
        helper.succeed();
    }

    @GameTest
    public void forcedSwapReportsDeferredSuccessfulAndFailedMoves(GameTestHelper helper) throws Exception {
        var a = player(helper, 1); var b = player(helper, 3);
        var server = helper.getLevel().getServer();
        var game = DeathSwapMod.game(server);
        var dispatcher = server.getCommands().getDispatcher();
        var source = a.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER);
        try {
            game.start(List.of(a, b));
            b.teleportTo(server.getLevel(Level.NETHER), 0.5, 100, 0.5, Set.of(), 0, 0, true);
            helper.assertTrue(dispatcher.execute("deathswap swap", source) == 0 && game.running(),
                    "Pending dimension change defers the command");
            b.hasChangedDimension();
            helper.assertTrue(dispatcher.execute("deathswap swap", source) == 1, "Successful swap returns one");
            a.hasChangedDimension();
            b.hasChangedDimension();
            ((TestPlayer) b).rejectNext = true;
            helper.assertTrue(dispatcher.execute("deathswap swap", source) == 0 && !game.running(),
                    "Rejected teleport stops the match and returns failure");
        } finally { game.stop("Test cleanup"); }
        helper.succeed();
    }

    @GameTest
    public void commandsRequireOperatorPermission(GameTestHelper helper) throws Exception {
        var player = player(helper, 1);
        var dispatcher = helper.getLevel().getServer().getCommands().getDispatcher();
        var operator = player.createCommandSourceStack().withPermission(LevelBasedPermissionSet.GAMEMASTER);
        var denied = player.createCommandSourceStack().withPermission(PermissionSet.NO_PERMISSIONS);
        helper.assertTrue(dispatcher.execute("deathswap status", denied) == 1, "Everyone can inspect status");
        for (String command : List.of("deathswap start", "deathswap start DeathSwapTest1 DeathSwapTest3",
                "deathswap except DeathSwapTest1", "deathswap stop", "deathswap swap", "deathswap interval 10")) {
            try {
                dispatcher.execute(command, denied);
                throw new AssertionError("Non-operator command allowed: " + command);
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) { }
        }
        helper.assertTrue(dispatcher.execute("deathswap interval 10", operator) == 1, "Operator can change interval");
        dispatcher.execute("deathswap interval 300", operator);
        helper.succeed();
    }

    // Existing GameTests can still have mock players online while another test runs.
    // Keep command tests' automatic selection independent of those fixtures.
    private static Runnable isolateCommandPlayers(GameTestHelper helper) {
        Map<ServerPlayer, GameType> modes = new HashMap<>();
        for (var player : helper.getLevel().getServer().getPlayerList().getPlayers()) {
            modes.put(player, player.gameMode());
            player.setGameMode(GameType.CREATIVE);
        }
        return () -> modes.forEach(ServerPlayer::setGameMode);
    }

    private static ServerPlayer commandPlayer(GameTestHelper helper, int x) {
        return player(helper, x, "Cmd" + x + UUID.randomUUID().toString().substring(0, 8));
    }

    static ServerPlayer player(GameTestHelper helper, int x) {
        return player(helper, x, "DeathSwapTest" + x);
    }

    private static final class TestPlayer extends ServerPlayer {
        boolean rejectNext;
        EmbeddedChannel channel;
        Runnable afterMove;

        TestPlayer(ServerLevel level, CommonListenerCookie cookie) {
            super(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
        }

        void tickPortal() { handlePortal(); }

        @Override
        public boolean teleportTo(ServerLevel level, double x, double y, double z, Set<Relative> relative,
                                  float yaw, float pitch, boolean resetCamera) {
            if (rejectNext) {
                rejectNext = false;
                return false;
            }
            boolean moved = super.teleportTo(level, x, y, z, relative, yaw, pitch, resetCamera);
            if (moved && afterMove != null) afterMove.run();
            return moved;
        }
    }

    private static ServerPlayer player(GameTestHelper helper, int x, String name) {
        var server = helper.getLevel().getServer();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
        var player = new TestPlayer(helper.getLevel(), cookie);
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        player.channel = channel;
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        helper.runBeforeTestEnd(() -> {
            var current = server.getPlayerList().getPlayer(player.getUUID());
            if (current != null) server.getPlayerList().remove(current);
            channel.close();
            player.discard();
        });
        player.setGameMode(GameType.SURVIVAL);
        Vec3 pos = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(x, 2, 1)));
        player.teleportTo(helper.getLevel(), pos.x, pos.y, pos.z, Set.of(), 0, 0, true);
        return player;
    }

    private static DeathSwapGame game(GameTestHelper helper, List<ServerPlayer> players) throws IOException {
        Map<UUID, ServerPlayer> online = new HashMap<>();
        for (var player : players) online.put(player.getUUID(), player);
        return new DeathSwapGame(helper.getLevel().getServer(), online::get, new SpectatorRecovery(recoveryFile(helper)));
    }

    private static java.nio.file.Path recoveryFile(GameTestHelper helper) {
        var file = helper.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("test-spectators-" + UUID.randomUUID() + ".txt");
        helper.runBeforeTestEnd(() -> {
            try { Files.deleteIfExists(file); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
        return file;
    }
}

package com.deathswap;

import dev.linkedhardcore.fabric.config.ModConfig;
import dev.linkedhardcore.fabric.death.TransferCountdown;
import dev.linkedhardcore.fabric.net.DeathOutbox;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;

public final class LinkedCompanionTests {
    @GameTest
    public void linkedSourceStaysClosed(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var round = LinkedHardcore.round(server);
        var a = DeathSwapGameTests.player(helper, 1);
        var b = DeathSwapGameTests.player(helper, 3);
        var c = DeathSwapGameTests.player(helper, 5);
        var command = server.getCommands().getDispatcher().getRoot().getChild("deathswap");
        helper.assertTrue(command.getChild("start") == null && command.getChild("stop") == null,
                "Standalone lifecycle commands are absent");
        var config = ModConfig.load();
        var countdown = new TransferCountdown(config, ignored -> {});
        var outbox = new DeathOutbox(ModConfig.CONFIG_DIR.resolve("death-outbox.json"), config.serverId());
        String scenario = System.getProperty("deathswap.scenario");
        if ("inactive".equals(scenario)) {
            helper.assertTrue(round == null && !command.canUse(server.createCommandSourceStack()),
                    "No round or commands when another mode owns play");
            a.setHealth(0);
            a.die(a.damageSources().genericKill());
            helper.assertTrue(!b.isSpectator() && !c.isSpectator(), "No Death Swap spectator changes");
            countdown.waitForServer(server);
            countdown.start(server);
            countdown.respawnOnJoin(b);
            helper.assertTrue(b.isSpectator() && LinkedHardcore.round(server) == null,
                    "The companion retains spectator protection during its own countdown");
            b.setGameMode(GameType.SURVIVAL);
            helper.assertTrue(!LinkedHardcore.protect(b) && !b.isSpectator(),
                    "Inactive Death Swap does not intercept joins or change game modes");
            helper.assertTrue(Files.notExists(server.getWorldPath(LevelResource.ROOT).resolve("deathswap-linked.json")),
                    "No Death Swap state written");
            helper.succeed();
            return;
        }
        helper.assertTrue(round != null && command.canUse(server.createCommandSourceStack()) && round.swapNow(),
                "Selected mode includes online players and commands");
        if ("death".equals(scenario)) {
            a.setHealth(0);
            a.die(a.damageSources().genericKill());
            var pending = outbox.pending();
            helper.assertTrue(pending.size() == 1 && pending.getFirst().playerUuid().equals(a.getUUID()),
                    "One durable companion death");
            var replacement = server.getPlayerList().respawn(a, false, Entity.RemovalReason.KILLED);
            helper.assertTrue(replacement.isSpectator(), "Respawn stays protected");
            server.getPlayerList().remove(replacement);
        } else {
            countdown.waitForServer(server);
            helper.assertTrue(outbox.pending().isEmpty(), "Transfer does not synthesize a death");
        }
        helper.assertTrue(round.status().contains("transfer") && !round.swapNow(), "Run closed");
        countdown.start(server);
        round.tick();
        helper.assertTrue(b.isSpectator() && c.isSpectator(), "Countdown retains spectator protection");
        countdown.respawnOnJoin(b);
        helper.assertTrue(b.isSpectator(), "Companion join cannot reopen source");
        c.setGameMode(GameType.SURVIVAL);
        round.tick();
        helper.assertTrue(c.isSpectator(), "Protection persists through countdown");
        // A disconnected victim can return with zero health during the transfer.
        var connection = b.connection;
        b.setHealth(0);
        countdown.respawnOnJoin(b);
        helper.assertTrue(connection.player != b && connection.player.isAlive() && connection.player.isSpectator(),
                "Linked Hardcore must respawn a dead arrival before spectator protection");
        server.getPlayerList().remove(connection.player);
        helper.succeed();
    }
}

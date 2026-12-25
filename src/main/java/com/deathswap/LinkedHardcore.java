package com.deathswap;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Dedicated-server integration. No standalone game, recovery file or network controller runs here. */
public final class LinkedHardcore {
    private static final Map<MinecraftServer, LinkedRound> ROUNDS = new IdentityHashMap<>();

    private static BooleanSupplier selected = () -> false;

    private LinkedHardcore() {}

    // Resolve the optional API once, but never cache the selected modifier.
    // A standby backend can change selection between boot and its first join.
    static BooleanSupplier selector(Class<?> api, boolean hasPeers) {
        try {
            var method = api.getMethod("isModifierActive", String.class);
            return () -> {
                try {
                    return (boolean) method.invoke(null, "deathswap");
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Cannot query Linked Hardcore modifier selection", e);
                }
            };
        } catch (NoSuchMethodException legacy) {
            if (hasPeers) DeathSwapMod.LOGGER.warn("Death Swap disabled. Upgrade Linked Hardcore to select among installed modifiers.");
            return () -> !hasPeers;
        }
    }

    static boolean active() {
        return selected.getAsBoolean();
    }

    static int interval(Path directory) throws IOException {
        if (NetworkConfig.load(directory).enabled()) {
            throw new IllegalStateException("Disable Death Swap network.json before starting Linked Hardcore");
        }
        Path file = directory.resolve("linked.json");
        int seconds = Files.notExists(file) ? 300 : NetworkFiles.integer(NetworkFiles.read(file), "swapIntervalSeconds");
        if (seconds < 10 || seconds > 86400) throw new IllegalArgumentException("Use 10 to 86400 seconds in linked.json");
        return seconds;
    }

    static void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            var loader = FabricLoader.getInstance();
            try {
                selected = selector(Class.forName("dev.linkedhardcore.fabric.LinkedHardcoreMod"),
                        loader.isModLoaded("manhunt") || loader.isModLoaded("shared_vitals"));
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("Missing Linked Hardcore companion API", e);
            }
            round(server);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            var round = round(server);
            if (round != null) round.tick();
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, damage) -> {
            if (entity instanceof ServerPlayer player) {
                var round = round(player.level().getServer());
                if (round != null) round.died(player.getUUID());
            }
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> protect(handler.player));
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, player, alive) -> protect(player));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            var round = ROUNDS.get(server);
            if (round != null && active()) round.save();
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ROUNDS.remove(server);
            selected = () -> false;
        });
        DeathSwapCommands.registerLinked();
    }

    static LinkedRound round(MinecraftServer server) {
        if (!active()) {
            ROUNDS.remove(server);
            return null;
        }
        return ROUNDS.computeIfAbsent(server, LinkedHardcore::open);
    }

    private static LinkedRound open(MinecraftServer server) {
        try {
            var directory = FabricLoader.getInstance().getConfigDir().resolve("deathswap");
            var api = Class.forName("dev.linkedhardcore.fabric.LinkedHardcoreMod");
            var prepare = api.getMethod("preparePlayerDeath", UUID.class);
            var generation = (String) api.getMethod("currentDeathGeneration").invoke(null);
            var file = server.getWorldPath(LevelResource.ROOT).resolve("deathswap-linked.json");
            return new LinkedRound(server, file, generation, interval(directory), id -> {
                try {
                    return (String) prepare.invoke(null, id);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Linked Hardcore could not commit the death report", e);
                }
            });
        } catch (ReflectiveOperationException | IOException e) {
            throw new IllegalStateException("Check Death Swap state and Linked Hardcore durable death API", e);
        }
    }

    public static void transfer(MinecraftServer server) {
        var round = round(server);
        if (round != null) round.transfer();
    }

    public static boolean protect(ServerPlayer player) {
        var round = round(player.level().getServer());
        return round != null && round.protect(player);
    }
}

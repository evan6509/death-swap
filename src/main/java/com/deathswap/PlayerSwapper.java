package com.deathswap;

import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class PlayerSwapper {
    record Location(ServerLevel level, Vec3 position, float yaw, float pitch, Vec3 velocity, double fallDistance) {
        static Location capture(ServerPlayer player) {
            return new Location(player.level(), player.position(), player.getYRot(), player.getXRot(),
                    player.getDeltaMovement(), player.fallDistance);
        }

        boolean lock(ServerPlayer player) {
            if (DeathSwapGame.transferring(player)) return false;
            if (player.getCamera() != player) player.setCamera(player);
            if (!atOrigin(player) && !move(player)) return false;
            player.setDeltaMovement(Vec3.ZERO);
            return player.getCamera() == player && !DeathSwapGame.transferring(player) && atOrigin(player);
        }

        boolean atOrigin(ServerPlayer player) {
            return level == player.level() && position.equals(player.position())
                    && yaw == player.getYRot() && pitch == player.getXRot();
        }

        void restoreMotion(ServerPlayer player) {
            player.setDeltaMovement(velocity);
            player.fallDistance = fallDistance;
            if (DeathSwapGame.connected(player)) player.connection.send(new ClientboundSetEntityMotionPacket(player));
        }

        boolean move(ServerPlayer player) {
            player.stopRiding();
            boolean moved = player.teleportTo(level, position.x, position.y, position.z,
                    Set.of(), yaw, pitch, true);
            if (moved) {
                // Do not let a portal touched at the old position fire next tick.
                player.portalProcess = null;
                player.setDeltaMovement(Vec3.ZERO);
                player.resetFallDistance();
            }
            return moved;
        }
    }

    // False means a departure was detected and all attempted moves were undone.
    static boolean swap(Collection<ServerPlayer> players, Map<UUID, UUID> destinations) {
        Map<UUID, ServerPlayer> byId = new LinkedHashMap<>();
        for (var player : players) {
            byId.put(player.getUUID(), player);
        }
        if (players.size() < 2 || byId.size() != players.size()
                || !destinations.keySet().equals(byId.keySet())
                || !Set.copyOf(destinations.values()).equals(byId.keySet())) {
            throw new IllegalArgumentException("Swap must include every participant exactly once.");
        }
        for (var entry : destinations.entrySet()) {
            if (entry.getKey().equals(entry.getValue())) {
                throw new IllegalArgumentException("A player cannot swap with themselves.");
            }
        }
        if (!players.stream().allMatch(DeathSwapGame::connected)) return false;
        // Waking can move a player beside their bed. Finish all wake-ups before taking snapshots.
        for (var player : players) {
            if (player.isSleeping()) player.stopSleepInBed(true, true);
        }
        Map<UUID, Location> locations = new LinkedHashMap<>();
        for (var player : players) locations.put(player.getUUID(), Location.capture(player));
        // Capture every location before teleporting anyone, including across dimensions.
        var attempted = new ArrayList<ServerPlayer>();
        RuntimeException failure = null;
        try {
            for (var entry : destinations.entrySet()) {
                var player = byId.get(entry.getKey());
                if (!DeathSwapGame.connected(player)) break;
                attempted.add(player);
                if (!locations.get(entry.getValue()).move(player)) {
                    throw new IllegalStateException("Minecraft rejected a player teleport.");
                }
            }
            if (attempted.size() == players.size() && players.stream().allMatch(DeathSwapGame::connected)) return true;
        } catch (RuntimeException rejected) {
            failure = rejected;
        }
        for (var player : attempted) {
            try {
                var origin = locations.get(player.getUUID());
                if (!origin.atOrigin(player) && !origin.move(player)) {
                    throw new IllegalStateException("Could not roll back Death Swap teleport for " + player.getUUID());
                }
                origin.restoreMotion(player);
            } catch (RuntimeException rollback) {
                if (failure == null) failure = rollback;
                else if (failure != rollback) failure.addSuppressed(rollback);
            }
        }
        if (failure != null) throw failure;
        return false;
    }
}

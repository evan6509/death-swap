package com.deathswap;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.CompletableFuture;

/** Loaded only on Paper-compatible servers. Never access a player from a location task. */
final class RegionPlatform extends Platform {
    RegionPlatform(Plugin plugin) { super(plugin); }

    @Override Runnable clock(Runnable tick) {
        return plugin.getServer().getGlobalRegionScheduler()
                .runAtFixedRate(plugin, task -> tick.run(), 1, 1)::cancel;
    }

    @Override void persist(Runnable write) { Thread.startVirtualThread(write); }

    @Override boolean owns(Player player) {
        return plugin.getServer().isOwnedByCurrentRegion(player);
    }

    @Override void dispatch(Player player, Runnable run, Runnable retired) {
        if (!player.getScheduler().execute(plugin, run, retired, 1)) retired.run();
    }

    @Override CompletableFuture<Boolean> destination(Location target) {
        var result = new CompletableFuture<Boolean>();
        try {
            var server = plugin.getServer();
            var world = target.getWorld();
            int x = target.getBlockX() >> 4, z = target.getBlockZ() >> 4;
            server.getRegionScheduler().execute(plugin, world, x, z, () -> {
                try {
                    result.complete(server.isOwnedByCurrentRegion(world, x, z) && world.isChunkLoaded(x, z));
                } catch (RuntimeException e) {
                    result.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) {
            result.completeExceptionally(e);
        }
        return result;
    }

    @Override CompletableFuture<Boolean> teleport(Player player, Location target) {
        return player.teleportAsync(target);
    }
}

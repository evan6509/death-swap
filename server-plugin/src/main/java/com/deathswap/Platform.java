package com.deathswap;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Spigot uses the primary thread for the clock, entity work and teleports. */
class Platform {
    final Plugin plugin;

    Platform(Plugin plugin) {
        this.plugin = plugin;
    }

    static Platform create(Plugin plugin) {
        try {
            Server.class.getMethod("getGlobalRegionScheduler");
        } catch (NoSuchMethodException spigot) {
            return new Platform(plugin);
        }
        try {
            return (Platform) Class.forName("com.deathswap.RegionPlatform")
                    .getDeclaredConstructor(Plugin.class).newInstance(plugin);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot initialize region scheduling", e);
        }
    }

    Runnable clock(Runnable tick) {
        return plugin.getServer().getScheduler().runTaskTimer(plugin, tick, 1, 1)::cancel;
    }

    void persist(Runnable write) { write.run(); }

    boolean owns(Player player) { return true; }

    void dispatch(Player player, Runnable run, Runnable retired) { run.run(); }

    final <T> CompletableFuture<T> onPlayer(Player player, Supplier<T> action) {
        var future = new CompletableFuture<T>();
        try {
            dispatch(player, () -> {
                if (future.isDone()) return;
                try {
                    if (!owns(player) || !player.isOnline()) throw new IllegalStateException("Unavailable player");
                    future.complete(action.get());
                } catch (RuntimeException e) {
                    future.completeExceptionally(e);
                }
            }, () -> future.completeExceptionally(new IllegalStateException("Player retired")));
        } catch (RuntimeException e) {
            future.completeExceptionally(e);
        }
        return future;
    }

    CompletableFuture<Boolean> destination(Location target) {
        return CompletableFuture.completedFuture(true);
    }

    CompletableFuture<Boolean> teleport(Player player, Location target) {
        return CompletableFuture.completedFuture(player.teleport(target));
    }
}

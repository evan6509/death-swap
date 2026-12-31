package com.deathswap;

import org.bukkit.GameMode;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

public final class DeathSwapPlugin extends JavaPlugin implements Listener {
    private final ConcurrentLinkedQueue<Runnable> inbox = new ConcurrentLinkedQueue<>();
    private Platform platform;
    private Game game;
    private Runnable cancel;

    @Override public void onEnable() {
        platform = Platform.create(this);
        try {
            game = new Game(platform, new SpectatorRecovery(getDataFolder().toPath().resolve("spectators.txt")));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read Death Swap spectator recovery file", e);
        }
        getServer().getPluginManager().registerEvents(this, this);
        for (var player : getServer().getOnlinePlayers()) {
            platform.onPlayer(player, () -> {
                joined(player);
                return true;
            });
        }
        cancel = platform.clock(this::tick);
    }

    private void tick() {
        Runnable event;
        while ((event = inbox.poll()) != null) event.run();
        game.tick();
    }

    @Override public void onDisable() {
        if (cancel != null) cancel.run();
        if (game != null) game.shutdown();
        inbox.clear();
    }

    private void joined(Player player) {
        var id = player.getUniqueId();
        var name = player.getName();
        inbox.add(() -> game.join(id, name, player));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) { joined(event.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        inbox.add(() -> game.quit(id, player));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        inbox.add(() -> game.recover(id, player));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        var id = event.getEntity().getUniqueId();
        inbox.add(() -> game.eliminate(id, "died"));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMode(PlayerGameModeChangeEvent event) {
        if (event.getNewGameMode() != GameMode.SURVIVAL) {
            var id = event.getPlayer().getUniqueId();
            inbox.add(() -> game.eliminate(id, "left survival mode"));
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && !args[0].equalsIgnoreCase("status") && !sender.hasPermission("deathswap.admin")) {
            sender.sendMessage("You need deathswap.admin to manage matches.");
            return true;
        }
        UUID id = sender instanceof Player player ? player.getUniqueId() : null;
        inbox.add(() -> game.command(args, id, text -> {
            if (sender instanceof Player player) {
                platform.onPlayer(player, () -> {
                    player.sendMessage(text);
                    return true;
                });
            } else sender.sendMessage(text);
        }));
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        boolean admin = sender.hasPermission("deathswap.admin");
        if (args.length == 1) {
            var options = admin ? List.of("status", "start", "except", "swap", "retry", "interval", "stop") : List.of("status");
            return options.stream().filter(s -> s.startsWith(args[0].toLowerCase(java.util.Locale.ROOT))).toList();
        }
        if (admin && (args[0].equalsIgnoreCase("start") || args[0].equalsIgnoreCase("except"))) return null;
        return List.of();
    }
}

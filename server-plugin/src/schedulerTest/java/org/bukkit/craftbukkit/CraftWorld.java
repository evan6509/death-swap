package org.bukkit.craftbukkit;

import net.minecraft.server.level.ServerLevel;

public interface CraftWorld extends org.bukkit.World {
    ServerLevel getHandle();
}

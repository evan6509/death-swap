package org.bukkit.craftbukkit.entity;

import io.papermc.paper.threadedregions.EntityScheduler;
import net.minecraft.world.entity.Entity;

public final class CraftEntity {
    private final Entity handle = new Entity();
    public final EntityScheduler taskScheduler = new EntityScheduler(this);
    public Entity getHandleRaw() { return handle; }
}

package ca.spottedleaf.moonrise.common.util;

import net.minecraft.world.entity.Entity;

public final class TickThread {
    public static boolean isTickThreadFor(Entity entity) { return entity.owner == Thread.currentThread(); }
    public static void ensureTickThread(Entity entity, String message) {
        if (!isTickThreadFor(entity)) throw new IllegalStateException(message);
    }
}

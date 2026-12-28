package io.papermc.paper.threadedregions;

import net.minecraft.server.level.ServerLevel;
import java.util.concurrent.Executor;

/** Test boundary for FoliaRegionScheduler.execute. Route to a simulated chunk owner. */
public final class RegionizedServer {
    private static final RegionizedServer INSTANCE = new RegionizedServer();
    public static RegionizedServer getInstance() { return INSTANCE; }
    public final RegionizedServer taskQueue = this;

    public void queueTickTaskQueue(ServerLevel world, int x, int z, Runnable action) {
        Executor owner = world.owner;
        if (world.x != x || world.z != z) throw new AssertionError("Wrong region");
        owner.execute(action);
    }
}

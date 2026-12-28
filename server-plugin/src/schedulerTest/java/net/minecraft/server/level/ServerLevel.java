package net.minecraft.server.level;

import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import java.util.concurrent.Executor;

public final class ServerLevel {
    public final int x, z;
    public final Executor owner;
    public ServerLevel(int x, int z, Executor owner) {
        this.x = x;
        this.z = z;
        this.owner = owner;
    }

    // Compile-only surface for delayed region tasks. The adapter uses execute.
    public ChunkHolderManager chunkHolderManager;
    public int moonrise$getRegionChunkShift() { throw new UnsupportedOperationException(); }
    public ServerLevel moonrise$getChunkTaskScheduler() { throw new UnsupportedOperationException(); }
}

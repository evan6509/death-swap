package io.papermc.paper.threadedregions;

import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.function.Function;

public final class RegionizedData<T> {
    public interface RegioniserCallback<T> {
        void merge(T from, T into, long offset);
        void split(T from, int shift, Long2ReferenceOpenHashMap<T> map, ReferenceOpenHashSet<T> set);
    }
    public RegionizedData(Object world, Function<TickRegions.TickRegionData, T> factory, RegioniserCallback<T> callback) {}
    public T get() { throw new UnsupportedOperationException(); }
}

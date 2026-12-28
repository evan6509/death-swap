package net.minecraft.world.entity;

public final class Entity {
    public volatile Thread owner;
    public boolean isRemoved() { return owner == null; }
}

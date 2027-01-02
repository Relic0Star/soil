package net.minecraft.server;

public final class MinecraftServer {
    private final Thread owner = Thread.currentThread();
    public Thread getRunningThread() { return owner; }
}

package com.beamformers.former;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.IWorldEventListener;
import net.minecraft.world.World;
import net.minecraftforge.event.world.ChunkEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.apache.commons.lang3.ArrayUtils;

/**
 * Wakes a beam when a block on its path changes, when the block its colour comes from is updated at all, or when
 * an unloaded chunk its path ran into loads. Nothing scans on a timer.
 */
public final class PathWatcher implements IWorldEventListener {

    public interface Watcher {

        /** Asks for a look along the paths on the next grid tick. */
        void wake();

    }

    public static final PathWatcher INSTANCE = new PathWatcher();

    private static final long[] NOTHING = new long[0];

    // What block updates read, from any thread (Takt ticks regions on several): the map and the arrays in it are
    // replaced under the lock, never changed.
    private volatile Map<World, Paths> worlds = Collections.emptyMap();
    private final Map<Watcher, Watch> watches = new HashMap<>();
    /** Those a change has reached since the last tick: waking changes the network's tick queue, so it waits for the server thread. */
    private final Set<Watcher> reached = ConcurrentHashMap.newKeySet();

    private PathWatcher() {}

    public synchronized void watch(Watcher watcher, World world, Collection<BlockPos> blocks, BlockPos colorSource,
            Collection<ChunkPos> chunks) {
        final Watch now = new Watch(world, blocks.stream().mapToLong(BlockPos::toLong).sorted().distinct().toArray(),
                new long[] { colorSource.toLong() },
                chunks.stream().mapToLong(c -> ChunkPos.asLong(c.x, c.z)).sorted().distinct().toArray());
        Watch old = this.watches.put(watcher, now);
        if (old != null && old.world != world) {
            this.change(watcher, old, new Watch(old.world, NOTHING, NOTHING, NOTHING));
            old = null;
        }
        this.change(watcher, old == null ? new Watch(world, NOTHING, NOTHING, NOTHING) : old, now);
    }

    public synchronized void unwatch(Watcher watcher) {
        final Watch old = this.watches.remove(watcher);
        if (old != null) {
            this.change(watcher, old, new Watch(old.world, NOTHING, NOTHING, NOTHING));
        }
    }

    private void change(Watcher watcher, Watch old, Watch now) {
        Paths paths = this.worlds.get(now.world);
        if (paths == null) {
            paths = new Paths();
            final Map<World, Paths> copy = new HashMap<>(this.worlds);
            copy.put(now.world, paths);
            this.worlds = copy;
        }
        change(paths.blocks, watcher, old.blocks, now.blocks);
        change(paths.colors, watcher, old.colorSource, now.colorSource);
        change(paths.chunks, watcher, old.chunks, now.chunks);
    }

    /** Both lists of keys are sorted. The new ones go in first, so a key on both is watched all along. */
    private static void change(Map<Long, Watcher[]> map, Watcher watcher, long[] old, long[] now) {
        for (long key : now) {
            if (Arrays.binarySearch(old, key) < 0) {
                map.merge(key, new Watcher[] { watcher }, ArrayUtils::addAll);
            }
        }
        for (long key : old) {
            if (Arrays.binarySearch(now, key) < 0) {
                map.computeIfPresent(key, (k, watchers) -> watchers.length == 1 ? null
                        : ArrayUtils.removeElement(watchers, watcher));
            }
        }
    }

    private void reach(@Nullable Watcher[] watchers) {
        if (watchers != null) {
            Collections.addAll(this.reached, watchers);
        }
    }

    /** Before AE2 ticks its networks, so a change is answered on the tick it was made. */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || this.reached.isEmpty()) {
            return;
        }
        final List<Watcher> waking = new ArrayList<>(this.reached);
        waking.forEach(this.reached::remove);
        synchronized (this) {
            waking.removeIf(watcher -> !this.watches.containsKey(watcher));
        }
        waking.forEach(Watcher::wake);
    }

    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        if (!event.getWorld().isRemote) {
            event.getWorld().addEventListener(this);
        }
    }

    @SubscribeEvent
    public synchronized void onWorldUnload(WorldEvent.Unload event) {
        final Map<World, Paths> copy = new HashMap<>(this.worlds);
        copy.remove(event.getWorld());
        this.worlds = copy;
        this.watches.values().removeIf(watch -> watch.world == event.getWorld());
    }

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        final Paths paths = this.worlds.get(event.getWorld());
        if (paths != null) {
            this.reach(paths.chunks.get(ChunkPos.asLong(event.getChunk().x, event.getChunk().z)));
        }
    }

    @Override
    public void notifyBlockUpdate(World world, BlockPos pos, IBlockState oldState, IBlockState newState, int flags) {
        final Paths paths = this.worlds.get(world);
        if (paths == null) {
            return;
        }
        final Long key = pos.toLong();
        this.reach(paths.colors.get(key));
        if (oldState != newState) {
            this.reach(paths.blocks.get(key));
        }
    }

    @Override
    public void notifyLightSet(BlockPos pos) {}

    @Override
    public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {}

    @Override
    public void playSoundToAllNearExcept(@Nullable EntityPlayer player, SoundEvent sound, SoundCategory category,
            double x, double y, double z, float volume, float pitch) {}

    @Override
    public void playRecord(SoundEvent sound, BlockPos pos) {}

    @Override
    public void spawnParticle(int particleID, boolean ignoreRange, double x, double y, double z, double xSpeed,
            double ySpeed, double zSpeed, int... parameters) {}

    @Override
    public void spawnParticle(int id, boolean ignoreRange, boolean minimiseParticleLevel, double x, double y,
            double z, double xSpeed, double ySpeed, double zSpeed, int... parameters) {}

    @Override
    public void onEntityAdded(Entity entity) {}

    @Override
    public void onEntityRemoved(Entity entity) {}

    @Override
    public void broadcastSound(int soundID, BlockPos pos, int data) {}

    @Override
    public void playEvent(EntityPlayer player, int type, BlockPos pos, int data) {}

    @Override
    public void sendBlockBreakProgress(int breakerId, BlockPos pos, int progress) {}

    private static final class Watch {

        final World world;
        final long[] blocks;
        final long[] colorSource;
        final long[] chunks;

        Watch(World world, long[] blocks, long[] colorSource, long[] chunks) {
            this.world = world;
            this.blocks = blocks;
            this.colorSource = colorSource;
            this.chunks = chunks;
        }
    }

    /** Who watches what in one world. */
    private static final class Paths {

        final Map<Long, Watcher[]> blocks = new ConcurrentHashMap<>();
        final Map<Long, Watcher[]> colors = new ConcurrentHashMap<>();
        final Map<Long, Watcher[]> chunks = new ConcurrentHashMap<>();
    }

}

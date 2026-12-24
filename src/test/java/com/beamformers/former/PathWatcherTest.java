package com.beamformers.former;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/** The world is only ever a key here, so null stands for it. */
class PathWatcherTest {

    private static final BlockPos A = new BlockPos(1, 70, 1);
    private static final BlockPos B = new BlockPos(2, 70, 1);
    private static final BlockPos CABLE = new BlockPos(0, 70, 1);

    private final PathWatcher paths = PathWatcher.INSTANCE;
    private final Counter one = new Counter();
    private final Counter two = new Counter();

    @AfterEach
    void forget() {
        this.paths.unwatch(this.one);
        this.paths.unwatch(this.two);
    }

    @Test
    void aChangeWakesOnceAndOnlyOnTheTick() {
        this.watch(this.one, A, B);
        this.changed(A);
        this.changed(B);
        assertEquals(0, this.one.woken);
        this.tick();
        assertEquals(1, this.one.woken);
        this.tick();
        assertEquals(1, this.one.woken);
    }

    @Test
    void anUpdateWithoutAChangeCountsOnlyForTheColour() {
        this.watch(this.one, A);
        this.paths.notifyBlockUpdate(null, A, null, null, 3);
        this.tick();
        assertEquals(0, this.one.woken);
        this.paths.notifyBlockUpdate(null, CABLE, null, null, 3);
        this.tick();
        assertEquals(1, this.one.woken);
    }

    @Test
    void aNewLookReplacesTheOldOneAndLeavesTheOthersAlone() {
        this.watch(this.one, A, B);
        this.watch(this.two, A, B);
        this.watch(this.one, B);
        this.changed(A);
        this.tick();
        assertEquals(0, this.one.woken);
        assertEquals(1, this.two.woken);
        this.changed(B);
        this.tick();
        assertEquals(1, this.one.woken);
        assertEquals(2, this.two.woken);
    }

    @Test
    void whoeverLeftBeforeTheTickIsNotWoken() {
        this.watch(this.one, A);
        this.changed(A);
        this.paths.unwatch(this.one);
        this.tick();
        assertEquals(0, this.one.woken);
    }

    private void watch(final PathWatcher.Watcher watcher, final BlockPos... blocks) {
        this.paths.watch(watcher, null, Arrays.asList(blocks), CABLE, Collections.emptyList());
    }

    private void changed(final BlockPos pos) {
        final Object state = Proxy.newProxyInstance(IBlockState.class.getClassLoader(),
                new Class<?>[] { IBlockState.class }, (proxy, method, args) -> null);
        this.paths.notifyBlockUpdate(null, pos, null, (IBlockState) state, 3);
    }

    private void tick() {
        this.paths.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
        this.paths.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.END));
    }

    private static final class Counter implements PathWatcher.Watcher {

        int woken;

        @Override
        public void wake() {
            this.woken++;
        }
    }
}

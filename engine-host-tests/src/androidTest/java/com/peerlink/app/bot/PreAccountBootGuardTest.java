package com.peerlink.app.bot;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class PreAccountBootGuardTest {
    @Test public void productionAndAnAlreadyUsedProcessCannotStartTheProbe() {
        PreAccountBootGuard guard = new PreAccountBootGuard();
        assertFalse(guard.claim(false, true));
        assertFalse(guard.claim(true, false));
        assertFalse(guard.blocksMatchPreparation());
    }

    @Test public void labProbeIsOneShotAndBlocksNormalMatchPreparation() {
        PreAccountBootGuard guard = new PreAccountBootGuard();
        assertTrue(guard.claim(true, true));
        assertTrue(guard.blocksMatchPreparation());
        assertFalse(guard.claim(true, true));
    }

    @Test public void concurrentRequestsCanClaimTheFreshProcessOnlyOnce() throws Exception {
        PreAccountBootGuard guard = new PreAccountBootGuard();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(12);
        AtomicInteger accepted = new AtomicInteger();
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                    if (guard.claim(true, true)) accepted.incrementAndGet();
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                } finally {
                    finished.countDown();
                }
            });
            workers.add(worker);
            worker.start();
        }
        start.countDown();
        assertTrue("Workers did not finish", finished.await(5, TimeUnit.SECONDS));
        for (Thread worker : workers) worker.join(1000);
        assertEquals(1, accepted.get());
        assertTrue(guard.blocksMatchPreparation());
    }
}

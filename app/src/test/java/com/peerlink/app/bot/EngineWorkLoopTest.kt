package com.peerlink.app.bot

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class EngineWorkLoopTest {
    @Test fun startupIsSeparateThenCommandsPollPlayAndReleaseUseTheOriginalRuntime() {
        val loop = EngineWorkLoop()
        val native = loop.call { Thread.currentThread() }
        val events = ArrayList<String>()
        val released = CompletableFuture<Thread>()
        val pollSeen = CompletableFuture<Thread>()
        val setup = CompletableFuture<Thread>()
        loop.Controls().use { controls ->
            controls.execute {
                events += "prepare"
                loop.call { events += "engine" }
                controls.prepared()
                setup.complete(Thread.currentThread())
            }
            controls.execute {
                events += "start"
                controls.schedule({
                    events += "play"
                    loop.call { events += "read" }
                    controls.schedule({
                        loop.call { events += "release" }
                        released.complete(Thread.currentThread())
                    }, 1, TimeUnit.MILLISECONDS)
                }, 0, TimeUnit.MILLISECONDS)
            }
            assertNotSame(native, setup.get(5, TimeUnit.SECONDS))
            assertSame(native, released.get(5, TimeUnit.SECONDS))
            assertEquals(listOf("prepare", "engine", "start", "play", "read", "release"), events)
            val poll = controls.scheduleWithFixedDelay({
                pollSeen.complete(Thread.currentThread())
            }, 0, 500, TimeUnit.MILLISECONDS)
            assertSame(native, pollSeen.get(5, TimeUnit.SECONDS))
            poll.cancel(false)
        }
    }

    @Test fun nestedNativeWorkDoesNotRequeueBehindDiagnostics() {
        val loop = EngineWorkLoop()
        val order = mutableListOf<Int>()
        val done = CountDownLatch(1)
        loop.call {
            loop.execute { order += 4; done.countDown() }
            order += 1
            loop.call { order += 2 }
            order += 3
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(1, 2, 3, 4), order)
    }

    @Test fun failedPreparationCanRetryAndQueuedCommandsStayOrdered() {
        val loop = EngineWorkLoop()
        val owner = loop.call { Thread.currentThread() }
        val all = CompletableFuture<List<Int>>()
        val received = mutableListOf<Int>()
        val attempts = mutableListOf<Thread>()
        loop.Controls().use { controls ->
            controls.execute { attempts += Thread.currentThread() }
            controls.execute {
                attempts += Thread.currentThread()
                controls.prepared()
            }
            repeat(256) { i ->
                controls.execute {
                    if (Thread.currentThread() === owner) received += i
                    if (i == 255) all.complete(received)
                }
            }
            assertEquals((0..255).toList(), all.get(5, TimeUnit.SECONDS))
            assertNotSame(owner, attempts.first())
            assertSame(attempts.first(), attempts.last())
        }
    }

    @Test fun closingDropsPendingControlsButStillAllowsNativeCleanup() {
        val loop = EngineWorkLoop()
        val started = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val calls = AtomicInteger()
        val controls = loop.Controls()
        val owner = loop.call { Thread.currentThread() }
        loop.execute { started.countDown(); unblock.await(5, TimeUnit.SECONDS) }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            controls.schedule({ calls.incrementAndGet() }, 0, TimeUnit.MILLISECONDS)
            controls.scheduleWithFixedDelay({ calls.incrementAndGet() }, 0, 100, TimeUnit.MILLISECONDS)
        } finally {
            controls.close()
            unblock.countDown()
        }
        assertTrue(controls.isShutdown)
        assertSame(owner, loop.call { Thread.currentThread() })
        assertEquals(0, calls.get())
    }
}

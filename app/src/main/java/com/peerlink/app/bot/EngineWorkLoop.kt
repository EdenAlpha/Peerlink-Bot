package com.peerlink.app.bot

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Native calls and the controller that consumes their results share one serial
 * worker. This worker is separate from the engine's simulation thread.
 */
internal class EngineWorkLoop {
    @Volatile private var owner: Thread? = null
    private val runtime = ScheduledThreadPoolExecutor(1) { job ->
        Thread(job, "engine-runtime").apply { isDaemon = true; owner = this }
    }.apply { removeOnCancelPolicy = true }

    fun <T> call(action: () -> T): T {
        if (Thread.currentThread() === owner) return action()
        return runtime.submit(Callable { action() }).get(60, TimeUnit.SECONDS)
    }

    fun execute(action: Runnable) = runtime.execute(action)

    // Preparation waits for the Android main thread to create the host.
    // Keep that work interruptible and outside the native queue. The inbox
    // preserves command order across the handover, including a queued STOP.
    inner class Controls : AutoCloseable {
        private val inbox = Executors.newSingleThreadExecutor { job ->
            Thread(job, "bot-engine-service").apply { isDaemon = true }
        }
        private var prepared = false // Written only during the inbox handover.
        val isShutdown get() = inbox.isShutdown

        fun execute(action: Runnable) {
            inbox.execute {
                if (!prepared) action.run()
                else runtime.execute { if (!isShutdown) action.run() }
            }
        }

        /** Repeated preparation on an already running engine keeps its owner. */
        fun prepared() {
            if (Thread.currentThread() !== owner) prepared = true
        }

        fun schedule(action: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            runtime.schedule({ if (!isShutdown) action.run() }, delay, unit)

        fun scheduleWithFixedDelay(action: Runnable, initial: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            runtime.scheduleWithFixedDelay({
                if (isShutdown) throw java.util.concurrent.CancellationException("Bot service closed")
                action.run()
            }, initial, delay, unit)

        override fun close() {
            // The host still has to release inputs and tear down native state
            // on the original runtime thread after service work has stopped.
            inbox.shutdownNow()
        }
    }
}

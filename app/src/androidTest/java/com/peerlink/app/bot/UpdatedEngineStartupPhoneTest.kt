package com.peerlink.app.bot

import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the updated engine only in the disposable test app, without creating a room. */
@RunWith(AndroidJUnit4::class)
class UpdatedEngineStartupPhoneTest {
    private external fun labLoad(path: String): Long
    private external fun labEnableHeadless(base: Long): Boolean
    private external fun labHeadlessState(base: Long): Int
    private external fun labHeadlessDiagnostics(): String
    private external fun labConfigureFiles(base: Long, assets: String): Boolean
    private external fun labApplicationReady(base: Long): Boolean
    private external fun labStartupInfo(base: Long): String
    private external fun labLoadDatabase(base: Long, directory: String): Boolean

    @Test(timeout = 240_000)
    fun initializesUpdatedEngineAndDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".enginetest"))
        val files = GameAssets.prepare(context, {}, allowMissingMatchResources = true,
            engineVersion = GameDatabaseSchema.CURRENT_VERSION)
        val engine = File(files.game.applicationInfo.nativeLibraryDir, "libUE4.so")
        assertEquals("1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
            GameFileIntegrity.fingerprintFile(engine).sha256)

        System.loadLibrary("peerlinkbackend")
        val base = labLoad(engine.absolutePath)
        assertNotEquals("Could not load the 11.2.0 engine", 0L, base)
        val enabled = labEnableHeadless(base)
        assertTrue("Graphics-free setup failed: ${labHeadlessDiagnostics()}", enabled)
        assertTrue(labConfigureFiles(base, File(files.root, "assets").absolutePath))
        val host = GameAndroidRuntime.create(context, files.game, files.root, engine)
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!labApplicationReady(base) && SystemClock.elapsedRealtime() < deadline) {
                check(labHeadlessState(base) >= 0) { labHeadlessDiagnostics() }
                Thread.sleep(200)
            }
            assertTrue(labStartupInfo(base), labApplicationReady(base))
            while (labHeadlessState(base) == 0 && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(200)
            }
            assertEquals(labHeadlessDiagnostics(), 1, labHeadlessState(base))
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_READY ${labStartupInfo(base)}")
            assertTrue("Updated database could not start", labLoadDatabase(base, files.database.absolutePath))
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_DATABASE_READY")
            // Production delivers the game-side resume after database startup.
            // Exercise the same lifecycle before ending this isolated test.
            host.engineReady()
            Thread.sleep(5_000)
            assertTrue("Engine stopped after resume: ${labStartupInfo(base)}", labApplicationReady(base))
            assertEquals(labHeadlessDiagnostics(), 1, labHeadlessState(base))
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_RESUME_READY")
            if (InstrumentationRegistry.getArguments().getString("gracefulClose") == "true") {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_CLOSE_START")
                host.close()
                val mainThreadAvailable = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post { mainThreadAvailable.countDown() }
                assertTrue("Offscreen host did not close within 15 seconds",
                    mainThreadAvailable.await(15, TimeUnit.SECONDS))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_CLOSE_COMPLETE")
            }
        } finally {
            // This disposable test runs the engine in the instrumentation
            // process. Production stops that isolated process on service
            // destruction, so let the test runner end it instead of blocking
            // its main thread in a synthetic surface teardown.
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_TEST_PROCESS_OWNS_CLEANUP")
        }
    }
}

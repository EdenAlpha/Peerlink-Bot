package com.peerlink.app.check

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.view.WindowManager
import com.peerlink.app.core.AppState
import com.peerlink.app.godmode.OffscreenRoomProtection
import com.peerlink.app.godmode.RoomDisplayActivity
import com.peerlink.app.play.BotRoomBackend
import com.peerlink.app.play.PlayRoomController
import com.peerlink.app.play.RoomState
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers

@Implements(className = "com.peerlink.app.godmode.PrimeClient", isInAndroidSdk = false)
class OffscreenPrimeShadow {
    companion object {
        data class Start(val token: String, val task: Int, val owner: Any = Any())
        val starts = LinkedBlockingQueue<Start>()
        val stops = LinkedBlockingQueue<String>()
        var activityDisplay = 8
        var allocatedDisplay = 8
    }

    @Implementation(methodName = "executeQuiet\$app_debug")
    fun reply(command: String, timeoutMs: Int): String? {
        val args = command.lineSequence().first().split(" ")
        val token = args[3]
        return when (args[2]) {
            "start" -> {
                val start = Start(token, args.last().toInt())
                starts.add(start)
                OffscreenRoomProtection.activityShown(token, activityDisplay, start.owner, true)
                "DISPLAY_ID=$allocatedDisplay"
            }
            "stop" -> {
                stops.add(token)
                "DISPLAY_CLOSED"
            }
            else -> null
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["com.peerlink.app.godmode"],
    shadows = [OffscreenPrimeShadow::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class OffscreenRoomProtectionTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        OffscreenPrimeShadow.starts.clear()
        OffscreenPrimeShadow.stops.clear()
        OffscreenPrimeShadow.activityDisplay = 8
        OffscreenPrimeShadow.allocatedDisplay = 8
        shadowOf(context.packageManager)
            .setSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS, true)
        PlayRoomController.onRoomCreated("12345678")
    }

    @After fun stop() {
        AppState.isGodModeActive.set(false)
        PlayRoomController.onRoomFailed("test finished")
    }

    @Test fun visibleRoomRegistersOnceAndReleasesItsConnectionOnStop() = runBlocking {
        val displayId = ShadowDisplayManager.addDisplay("w320dp-h480dp")
        OffscreenPrimeShadow.activityDisplay = displayId
        OffscreenPrimeShadow.allocatedDisplay = displayId
        assertTrue(OffscreenRoomProtection.prepare(context, "12345678", 37))
        val token = OffscreenPrimeShadow.starts.remove().token
        val intent = Intent(context, RoomDisplayActivity::class.java).putExtra("room_token", token)
        val room = Robolectric.buildActivity(RoomDisplayActivity::class.java, intent)
        val activity = room.get()
        val display = requireNotNull(context.getSystemService(DisplayManager::class.java).getDisplay(displayId))
        val window = object : WindowManager by activity.windowManager {
            @Deprecated("RoomDisplayActivity uses the window manager's default display")
            override fun getDefaultDisplay() = display
        }
        ReflectionHelpers.setField(activity, "mWindowManager", window)
        val app = shadowOf(context)
        val before = app.boundServiceConnections.size
        room.create().start().resume()
        assertEquals(before + 1, app.boundServiceConnections.size)
        room.pause().resume()
        assertEquals(before + 1, app.boundServiceConnections.size)
        room.pause().stop()
        assertEquals(before, app.boundServiceConnections.size)
        room.destroy()
        Unit
    }

    @Test fun expiredRoomDoesNotBindTheEngine() {
        val app = shadowOf(context)
        val before = app.boundServiceConnections.size
        val room = Robolectric.buildActivity(RoomDisplayActivity::class.java).create().start().resume()
        assertEquals(before, app.boundServiceConnections.size)
        room.pause().stop().destroy()
    }

    @Test fun sameRoomUsesOneDisplayAndRoomFailureReleasesIt() = runBlocking {
        assertTrue(OffscreenRoomProtection.prepare(context, "12345678", 37))
        val token = OffscreenPrimeShadow.starts.remove().token
        assertNull(OffscreenRoomProtection.roomOnDisplay(token, 0))
        assertNull(OffscreenRoomProtection.roomOnDisplay("old token", 8))
        assertEquals("12345678", OffscreenRoomProtection.roomOnDisplay(token, 8))
        assertTrue(OffscreenRoomProtection.prepare(context, "12345678", 37))
        assertTrue(OffscreenPrimeShadow.starts.isEmpty())

        PlayRoomController.onRoomFailed("room closed")
        assertEquals(token, OffscreenPrimeShadow.stops.poll(2, TimeUnit.SECONDS))
        assertNull(OffscreenRoomProtection.roomOnDisplay(token, 8))
    }

    @Test fun launchReplacesStoppedActivityLeaseAndIgnoresLateCallbacks() = runBlocking {
        assertTrue(OffscreenRoomProtection.prepare(context, "12345678", 0))
        val old = OffscreenPrimeShadow.starts.remove()
        OffscreenRoomProtection.activityBindingReleased(old.token, old.owner)

        assertTrue(OffscreenRoomProtection.prepare(context, "12345678", 0))
        val fresh = OffscreenPrimeShadow.starts.remove()
        assertEquals(old.token, OffscreenPrimeShadow.stops.remove())
        assertEquals(0, fresh.task)
        OffscreenRoomProtection.activityBindingReleased(old.token, old.owner)

        val replacementActivity = Any()
        OffscreenRoomProtection.activityShown(fresh.token, 8, replacementActivity, true)
        OffscreenRoomProtection.activityBindingReleased(fresh.token, fresh.owner)
        assertTrue(OffscreenRoomProtection.prepare(context, "12345678", 0))
        assertTrue(OffscreenPrimeShadow.starts.isEmpty())
        assertTrue(OffscreenPrimeShadow.stops.isEmpty())
    }

    @Test fun wrongActivityDisplayReleasesTheHelperAndKeepsTheRoomReady() = runBlocking {
        OffscreenPrimeShadow.activityDisplay = 9
        assertFalse(OffscreenRoomProtection.prepare(context, "12345678", 37))
        assertEquals(OffscreenPrimeShadow.starts.remove().token, OffscreenPrimeShadow.stops.remove())
        assertTrue(OffscreenRoomProtection.roomReady("12345678"))
        assertEquals("Off-screen display unavailable", (PlayRoomController.state.value as RoomState.Ready).offscreenNote)
    }

    @Test fun unsupportedPhonesSkipPrimeAndLeaveTheRoomReady() = runBlocking {
        shadowOf(context.packageManager)
            .setSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS, false)
        assertFalse(OffscreenRoomProtection.prepare(context, "12345678", 37))
        assertTrue(OffscreenPrimeShadow.starts.isEmpty())
        assertTrue(OffscreenRoomProtection.roomReady("12345678"))
    }

    @Test fun primeRoomStartsDisplayWithNoActivityOrOpenGameTap() = runBlocking {
        PlayRoomController.onRoomFailed("reset")
        AppState.isGodModeActive.set(true)
        PlayRoomController.attach(object : BotRoomBackend {
            override suspend fun createRoom(ctx: Context, allowResourceDownload: Boolean,
                                            verifyEngine: ((Int) -> Unit)?, onMatchStarting: (() -> Unit)?, phoneNetwork: Boolean) = "87654321"
        }, context)
        PlayRoomController.createRoom()

        val ready = withTimeout(3_000) {
            PlayRoomController.state.filterIsInstance<RoomState.Ready>().first { it.offscreenNote == "Off-screen display active" }
        }
        val start = OffscreenPrimeShadow.starts.remove()
        assertEquals(0, start.task)
        assertEquals("87654321", ready.number)
        assertEquals(ready.number, OffscreenRoomProtection.roomOnDisplay(start.token, 8))
    }
}

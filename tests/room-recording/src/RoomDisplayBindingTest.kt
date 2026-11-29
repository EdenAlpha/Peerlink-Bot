package com.peerlink.app.godmode

import android.app.Application
import android.content.Intent
import org.junit.Assert.*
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

@Implements(OffscreenRoomProtection::class, isInAndroidSdk = false)
class BindingRoomLeaseShadow {
    @Implementation
    fun roomOnDisplay(token: String?, display: Int): String? = if (token == "active") "12345678" else null

    @Implementation
    fun activityShown(token: String?, display: Int) { }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["com.peerlink.app.godmode"],
    shadows = [BindingRoomLeaseShadow::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RoomDisplayBindingTest {
    @Test fun visibleRoomRegistersOnceAndReleasesItsConnectionOnStop() {
        val app = RuntimeEnvironment.getApplication()
        val bindings = shadowOf(app)
        val before = bindings.boundServiceConnections.size
        val intent = Intent(app, RoomDisplayActivity::class.java).putExtra("room_token", "active")
        val room = Robolectric.buildActivity(RoomDisplayActivity::class.java, intent).create().start().resume()
        assertEquals(before + 1, bindings.boundServiceConnections.size)
        room.pause().resume()
        assertEquals(before + 1, bindings.boundServiceConnections.size)
        room.pause().stop()
        assertEquals(before, bindings.boundServiceConnections.size)
        room.destroy()
    }

    @Test fun expiredRoomDoesNotBindTheEngine() {
        val app = RuntimeEnvironment.getApplication()
        val bindings = shadowOf(app)
        val before = bindings.boundServiceConnections.size
        val room = Robolectric.buildActivity(RoomDisplayActivity::class.java).create().start().resume()
        assertTrue(room.get().isFinishing)
        assertEquals(before, bindings.boundServiceConnections.size)
        room.pause().stop().destroy()
    }
}

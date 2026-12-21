package com.peerlink.app.godmode

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import com.peerlink.app.service.MatchScreenProbe
import com.peerlink.app.service.RoomScreen

/** Used only by the authenticated Prime process. No display other than the
 * focused game on display 0 is eligible. OEMs may omit any of the methods. */
internal object PrimeMatchDisplay {
    const val GAME = "jp.konami.pesam"
    const val CLOCK = "__match_clock__"
    const val LOBBY = "__match_lobby__"
    const val RESULT = "__match_result__"
    private const val CAP = "android.window.ScreenCapture"

    private class Focus {
        val service = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        val task = Class.forName("android.app.IActivityTaskManager").getMethod("getFocusedRootTaskInfo")
        val info = Class.forName("android.app.TaskInfo")
        val top = info.getField("topActivity")
        val display = info.getField("displayId")
        fun game(): Boolean {
            val current = task.invoke(service) ?: return false
            return display.getInt(current) == 0 && (top.get(current) as? ComponentName)?.packageName == GAME
        }
    }
    private val focus by lazy { runCatching { Focus() }.getOrNull() }
    fun foreground(): Boolean? = runCatching { focus?.game() }.getOrNull()

    private class WindowCapture {
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)
        val dm = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val display = dm.getMethod("getInstance").invoke(null)
        val info = dm.getMethod("getDisplayInfo", Integer.TYPE)
        val width = Class.forName("android.view.DisplayInfo").getField("logicalWidth")
        val height = Class.forName("android.view.DisplayInfo").getField("logicalHeight")
        val builder = Class.forName(CAP + "\$CaptureArgs\$Builder")
        val crop = builder.getMethod("setSourceCrop", Rect::class.java)
        val scale = builder.getMethod("setFrameScale", java.lang.Float.TYPE)
        val build = builder.getMethod("build")
        val listener = Class.forName(CAP).getMethod("createSyncCaptureListener")
        val capture = Class.forName("android.view.IWindowManager").getMethod(
            "captureDisplay", Integer.TYPE, Class.forName(CAP + "\$CaptureArgs"),
            Class.forName(CAP + "\$ScreenCaptureListener")
        )
        val getBuffer = Class.forName(CAP + "\$SynchronousScreenCaptureListener").getMethod("getBuffer")
        val screenshot = Class.forName(CAP + "\$ScreenshotHardwareBuffer")
        val hardware = screenshot.getMethod("getHardwareBuffer")
        val bitmap = screenshot.getMethod("asBitmap")

        fun read(mode: String): Bitmap? {
            val screen = info.invoke(display, 0) ?: return null
            val w = width.getInt(screen)
            val h = height.getInt(screen)
            if (w <= h || h < 240 || w > h*4) return null
            val args = builder.getConstructor().newInstance()
            val limit = when (mode) { CLOCK -> 540; LOBBY -> 720; else -> h }
            if (mode == CLOCK) crop.invoke(args, Rect(0, 0, w, h*34/100))
            if (h > limit) scale.invoke(args, limit.toFloat() / h)
            val waiter = listener.invoke(null) ?: return null
            capture.invoke(wm, 0, build.invoke(args), waiter)
            val buffer = getBuffer.invoke(waiter) ?: return null
            val handle = hardware.invoke(buffer) as? HardwareBuffer ?: return null
            return try {
                val image = bitmap.invoke(buffer) as? Bitmap ?: return null
                try { image.copy(Bitmap.Config.ARGB_8888, false) } finally { image.recycle() }
            } finally { handle.close() }
        }
    }
    private val modern by lazy {
        if (Build.VERSION.SDK_INT < 34) null else runCatching { WindowCapture() }.getOrNull()
    }
    fun read(mode: String) = runCatching { modern?.read(mode) }.getOrNull()

    // Called inside the server's screenshotBusy exclusion. No reference to a
    // live Bitmap survives a request. Only the small clock strip crosses this loop.
    fun clock(frame: Bitmap, cropped: Boolean): MatchScreenProbe.Sample {
        val w = frame.width
        val h = if (cropped) frame.height else frame.height*34/100
        val band = if (cropped) frame else Bitmap.createBitmap(frame, 0, 0, w, h)
        val limit = 540*34/100
        try {
            val small = if (h <= limit) band else Bitmap.createScaledBitmap(band, w*limit/h, limit, true)
            try {
                val rgb = IntArray(small.width*small.height)
                small.getPixels(rgb, 0, small.width, 0, 0, small.width, small.height)
                return MatchScreenProbe.read(rgb, small.width, small.height)
            } finally { if (small !== band) small.recycle() }
        } finally { if (band !== frame) band.recycle() }
    }

    fun lobby(frame: Bitmap): RoomScreen.View? {
        val w = (frame.width.toLong()*360/frame.height).toInt()
        if (w !in 360..1440) return null
        val small = Bitmap.createScaledBitmap(frame, w, 360, true)
        return try {
            val pixels = IntArray(w*360)
            small.getPixels(pixels, 0, w, 0, 0, w, 360)
            val view = RoomScreen.inspect(pixels, w, 360) ?: return null
            val rect = view.number ?: return view
            view.copy(number = RoomScreen.Crop(rect.x*frame.width/w, rect.y*frame.height/360,
                rect.width*frame.width/w, rect.height*frame.height/360))
        } finally { if (small !== frame) small.recycle() }
    }
}

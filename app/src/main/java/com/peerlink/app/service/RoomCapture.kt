package com.peerlink.app.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.peerlink.app.godmode.PrimeClient

/**
 * Only runs while both the Wi-Fi session and the user's automatic room
 * reader are active. No screenshots go to the diagnostic dump or peer.
 */
internal object RoomCapture {
    fun read(): RoomScreen.Reading? {
        val game = PeerLinkVpnService.EFOOTBALL_PACKAGE
        if (PrimeClient.isPackageForeground(game, 800) != true) return null
        val jpeg = PrimeClient.captureFullFrame(1_700) ?: return null
        if (jpeg.width <= jpeg.height || jpeg.height < 240 || jpeg.width > 4 * jpeg.height) return null
        if (PrimeClient.isPackageForeground(game, 800) != true) return null
        val image = BitmapFactory.decodeByteArray(jpeg.bytes, 0, jpeg.bytes.size) ?: return null
        try {
            val h = 360
            val w = (image.width.toLong() * h / image.height).toInt()
            if (w !in h..(4*h)) return null
            val pixels = IntArray(w * h)
            val small = Bitmap.createScaledBitmap(image, w, h, true)
            try {
                small.getPixels(pixels, 0, w, 0, 0, w, h)
            } finally {
                if (small !== image) small.recycle()
            }
            val view = RoomScreen.inspect(pixels, w, h) ?: return null
            val code = view.number?.let {
                val x = it.x * image.width / w
                val y = it.y * image.height / h
                val cw = it.width * image.width / w
                val ch = it.height * image.height / h
                val band = IntArray(cw * ch)
                image.getPixels(band, 0, cw, x, y, cw, ch)
                // Isolate the yellow ID line on the dark lobby, or deepen
                // the faint grey digits on the white Enter sheet.
                for (i in band.indices) {
                    val p = band[i]
                    val r = p shr 16 and 255
                    val g = p shr 8 and 255
                    val b = p and 255
                    val gray = if (view.kind == RoomScreen.Kind.LOBBY) {
                        255 - (minOf(r, g) - b) * 2
                    } else (g - 126) * 2
                    band[i] = -0x1000000 or (gray.coerceIn(0, 255) * 0x010101)
                }
                val src = Bitmap.createBitmap(band, cw, ch, Bitmap.Config.ARGB_8888)
                try {
                    val out = Bitmap.createScaledBitmap(src, 96 * cw / ch, 96, true)
                    try {
                        PrimeScreenScoreDetector.readRoomNumber(out)
                    } finally {
                        if (out !== src) out.recycle()
                    }
                } finally {
                    src.recycle()
                }
            }
            return RoomScreen.Reading(view, code)
        } finally {
            image.recycle()
        }
    }
}

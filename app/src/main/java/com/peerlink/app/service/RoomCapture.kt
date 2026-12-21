package com.peerlink.app.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.peerlink.app.godmode.PrimeClient
import com.peerlink.app.godmode.PrimeMatchDisplay

/** Only automatic Wi-Fi sessions call these methods. No image goes to the
 * diagnostic dump or to the other phone. On v8 only the ID strip needs OCR. */
internal object RoomCapture {
    data class Probe(val room: RoomScreen.Reading? = null, val minute: Int? = null)
    fun read(): Probe? {
        if (PrimeClient.protocolVersion == 0 && !PrimeClient.isAlive()) return null
        if (PrimeClient.protocolVersion >= 8) {
            val data = PrimeClient.matchLobby() ?: return null
            val kind = RoomScreen.Kind.entries.firstOrNull { it.name == data.optString("kind") }
                ?: return Probe(minute = data.optInt("minute", -1).takeIf { it in 0..130 })
            val row = MatchControlChannel.Side.entries.firstOrNull { it.name == data.optString("row") }
            val view = RoomScreen.View(kind, row)
            val code = data.optString("band").takeIf { it.isNotEmpty() }?.let {
                val bytes = Base64.decode(it, Base64.NO_WRAP)
                val band = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@let null
                try { number(band, kind) } finally { band.recycle() }
            }
            return Probe(RoomScreen.Reading(view, code))
        }
        return legacy { image ->
            val view = PrimeMatchDisplay.lobby(image)
                ?: return@legacy Probe(minute = PrimeMatchDisplay.clock(image, false).minute)
            val code = view.number?.let {
                val band = Bitmap.createBitmap(image, it.x, it.y, it.width, it.height)
                try { number(band, view.kind) } finally { if (image !== band) band.recycle() }
            }
            Probe(RoomScreen.Reading(view, code))
        }
    }

    fun clock(): MatchScreenProbe.Sample? {
        if (PrimeClient.protocolVersion >= 8) return PrimeClient.matchClock()
        return legacy { PrimeMatchDisplay.clock(it, false).copy(slow = true) }
    }

    private inline fun <T> legacy(read: (Bitmap) -> T?): T? {
        val game = PeerLinkVpnService.EFOOTBALL_PACKAGE
        if (PrimeClient.isPackageForeground(game, 800) != true) return null
        val jpeg = PrimeClient.captureFullFrame(1_700) ?: return null
        if (jpeg.width <= jpeg.height || jpeg.height < 240 || jpeg.width > 4 * jpeg.height) return null
        if (PrimeClient.isPackageForeground(game, 800) != true) return null
        val image = BitmapFactory.decodeByteArray(jpeg.bytes, 0, jpeg.bytes.size) ?: return null
        return try { read(image) } finally { image.recycle() }
    }

    private fun number(image: Bitmap, kind: RoomScreen.Kind): String? {
        val w = image.width
        val h = image.height
        if (w !in 8..4096 || h !in 4..512 || w > h*20) return null
        val band = IntArray(w*h)
        image.getPixels(band, 0, w, 0, 0, w, h)
        for (i in band.indices) {
            val p = band[i]
            val r = p shr 16 and 255
            val g = p shr 8 and 255
            val b = p and 255
            val gray = if (kind == RoomScreen.Kind.LOBBY) {
                255 - (minOf(r, g) - b) * 2
            } else (g - 126) * 2
            band[i] = -0x1000000 or (gray.coerceIn(0, 255) * 0x010101)
        }
        val src = Bitmap.createBitmap(band, w, h, Bitmap.Config.ARGB_8888)
        try {
            val out = Bitmap.createScaledBitmap(src, 96*w/h, 96, true)
            try {
                return PrimeScreenScoreDetector.readRoomNumber(out)
            } finally { if (out !== src) out.recycle() }
        } finally { src.recycle() }
    }
}

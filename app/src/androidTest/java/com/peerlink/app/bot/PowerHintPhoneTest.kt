package com.peerlink.app.bot

import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PowerHintPhoneTest {
    @Test fun efficiencyPreferenceCanBeReversed() {
        assumeTrue(Build.VERSION.SDK_INT >= 35)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = ctx.getSystemService(PerformanceHintManager::class.java)
        val session = manager?.createHintSession(intArrayOf(Process.myTid()),16_666_666L)
        if (session == null) Log.i("PeerlinkPowerTest", "SESSION_UNAVAILABLE")
        assumeTrue(session != null)
        requireNotNull(session).use {
            it.setPreferPowerEfficiency(true)
            it.setPreferPowerEfficiency(false)
        }
        Log.i("PeerlinkPowerTest", "PREFERENCE_CALLS_RETURNED")
    }
}

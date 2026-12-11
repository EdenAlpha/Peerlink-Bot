package com.peerlink.app.godmode

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.conscrypt.Conscrypt
import java.security.Security
import java.security.PrivateKey
import java.security.cert.Certificate

/**
 * Each ADB operation owns its connection and uses the install's saved key.
 */
class PeerLinkAdbManager(context: Context) :
    AbsAdbConnectionManager() {

    companion object {
        private const val TAG = "PeerLinkAdbManager"

        /**
         * Install Conscrypt as the first security provider.
         * Call once from Application.onCreate() or before first ADB operation.
         * Safe to call multiple times — checks if already installed.
         */
        fun installConscrypt() {
            if (Security.getProviders().none { it.name == "Conscrypt" }) {
                Security.insertProviderAt(Conscrypt.newProvider(), 1)
                Log.i(TAG, "Conscrypt installed as security provider #1")
            }
        }

    }

    private val appContext = context.applicationContext

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
        Log.d(TAG, "PeerLinkAdbManager created (API ${Build.VERSION.SDK_INT})")
    }

    override fun getPrivateKey(): PrivateKey {
        return AdbKeyManager.getPrivateKey(appContext)
    }

    override fun getCertificate(): Certificate {
        return AdbKeyManager.getCertificate(appContext)
    }

    override fun getDeviceName(): String {
        return "PeerLink"
    }
}

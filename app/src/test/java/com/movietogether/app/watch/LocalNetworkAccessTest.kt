package com.movietogether.app.watch

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkAccessTest {
    private val token = "A".repeat(32)
    private fun join(host: String, sdk: Int = 37, granted: Boolean = false, secure: Boolean = false) =
        LocalNetworkAccess.neededToJoin(sdk, granted, RoomAddress(host, 8787, token, secure))

    @Test fun localRoomsNeedPermissionOnAndroid17() {
        listOf("192.168.1.8", "10.0.0.5", "172.16.0.2", "100.100.22.3", "device.local", "fd00::1")
            .forEach { assertTrue("Should ask for $it", join(it)) }
        assertTrue("TLS does not lift the block", join("192.168.1.8", secure = true))
        assertTrue(LocalNetworkAccess.neededToHost(37, false))
    }

    @Test fun nothingIsAskedWhenItIsNotNeeded() {
        assertFalse("Older Android", join("192.168.1.8", sdk = 36))
        assertFalse("Already allowed", join("192.168.1.8", granted = true))
        assertFalse("Public proxy", join("watch.example.org", secure = true))
        assertFalse("This phone", join("localhost"))
        assertFalse("This phone", join("127.0.0.1"))
        assertFalse(LocalNetworkAccess.neededToHost(36, false))
        assertFalse(LocalNetworkAccess.neededToHost(37, true))
    }

    private fun src(p: String) = listOf(File(p), File("../$p")).first { it.isFile }.readText()

    @Test fun permissionIsDeclaredAndAskedBeforeConnectingAndHosting() {
        assertTrue(src("app/src/main/AndroidManifest.xml").contains(LocalNetworkAccess.PERMISSION))
        val main = src("app/src/main/java/com/movietogether/app/MainActivity.kt")
        val ask = main.indexOf("LocalNetworkAccess.neededToJoin(context, address)")
        assertTrue(ask in 0 until main.indexOf("RoomRuntime.joinRoom(address)"))
        assertTrue(main.contains("LocalNetworkAccess.neededToHost(context)"))
    }
}

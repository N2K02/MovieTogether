package com.movietogether.app.watch

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Android 17 blocks apps that target it from reaching or serving devices on the local network until
 * the user allows it. Without the permission, rooms fail with a plain "Host unreachable".
 */
object LocalNetworkAccess {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val FIRST_SDK = 37

    /** Hosting always accepts connections from the local network. */
    fun neededToHost(sdk: Int, granted: Boolean): Boolean = sdk >= FIRST_SDK && !granted

    /** Joining needs it for private and VPN addresses, with or without TLS, but not for public proxies. */
    fun neededToJoin(sdk: Int, granted: Boolean, address: RoomAddress): Boolean =
        neededToHost(sdk, granted) && !isThisDevice(address.host) && RoomTransportPolicy.isPrivateOrVpnHost(address.host)

    private fun isThisDevice(host: String): Boolean {
        val h = host.lowercase()
        return h == "localhost" || h == "::1" || h.startsWith("127.")
    }

    fun granted(context: Context): Boolean =
        Build.VERSION.SDK_INT < FIRST_SDK || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun neededToHost(context: Context): Boolean = neededToHost(Build.VERSION.SDK_INT, granted(context))
    fun neededToJoin(context: Context, address: RoomAddress): Boolean = neededToJoin(Build.VERSION.SDK_INT, granted(context), address)

    const val BLOCKED_MESSAGE = "Android is blocking local network access, so this room cannot be reached. Allow it to continue."
}

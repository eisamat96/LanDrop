package dev.emili.landrop

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

object Permissions {
    /** Android 17 (API 37) local network protection: required to connect to LAN addresses. */
    const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    fun localNetworkGranted(context: Context) =
        Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    /** Runtime permissions LanDrop still needs on this Android version. */
    fun missing(context: Context): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 37) add(LOCAL_NETWORK)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
}

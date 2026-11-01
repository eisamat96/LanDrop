package dev.emili.landrop

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** Puts the paired desktop in the share sheet's top row (direct share), or removes it when unpaired. */
object ShareShortcut {
    private const val ID = "desktop"
    private const val CATEGORY = "dev.emili.landrop.SHARE_TARGET"

    fun update(context: Context, desktopName: String?) {
        if (desktopName == null) {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            return
        }
        val shortcut = ShortcutInfoCompat.Builder(context, ID)
            .setShortLabel(desktopName)
            .setLongLabel("Send to $desktopName")
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
            .setLongLived(true)
            .setCategories(setOf(CATEGORY))
            .build()
        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
    }

    /** Helps the share sheet rank it higher. */
    fun used(context: Context) = ShortcutManagerCompat.reportShortcutUsed(context, ID)
}

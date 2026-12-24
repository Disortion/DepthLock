package com.depthlock.xposed.data

import android.content.Context
import android.net.Uri

object DepthContract {
    const val AUTHORITY = "com.depthlock.xposed.provider"
    const val PREFS_NAME = "depthlock_prefs"

    // Readable before the first unlock after a reboot
    fun storage(context: Context): Context = context.createDeviceProtectedStorageContext()

    val MASK_URI: Uri = Uri.parse("content://$AUTHORITY/mask")
    val CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/config")

    const val MASK_FILE_NAME = "subject_mask.png"
    const val BG_FILE_NAME = "wallpaper_bg.jpg"

    const val KEY_ENABLED = "enabled"
    const val KEY_HIDE_ON_AOD = "hide_on_aod"
    const val KEY_OFFSET_X = "offset_x"
    const val KEY_OFFSET_Y = "offset_y"
    const val KEY_SCALE = "scale"
    const val KEY_OPACITY = "opacity"
    const val KEY_UPDATED_AT = "updated_at"

    const val COL_KEY = "key"
    const val COL_VALUE = "value"
}

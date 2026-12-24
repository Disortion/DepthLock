package com.depthlock.xposed.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only ContentProvider that exposes the generated foreground cutout PNG
 * and current preferences to SystemUI without needing world-readable filesystem paths.
 */
class DepthContentProvider : ContentProvider() {

    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(DepthContract.AUTHORITY, "mask", CODE_MASK)
        addURI(DepthContract.AUTHORITY, "config", CODE_CONFIG)
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("Read-only provider")
        val ctx = context ?: return null
        if (matcher.match(uri) != CODE_MASK) {
            throw FileNotFoundException("Unsupported URI: $uri")
        }
        val file = File(DepthContract.storage(ctx).filesDir, DepthContract.MASK_FILE_NAME)
        if (!file.exists()) throw FileNotFoundException("Mask not generated yet")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val ctx = context ?: return null
        if (matcher.match(uri) != CODE_CONFIG) return null

        val prefs = DepthContract.storage(ctx).getSharedPreferences(DepthContract.PREFS_NAME, Context.MODE_PRIVATE)
        val cursor = MatrixCursor(arrayOf(DepthContract.COL_KEY, DepthContract.COL_VALUE))
        cursor.addRow(arrayOf(DepthContract.KEY_ENABLED, prefs.getBoolean(DepthContract.KEY_ENABLED, true).toString()))
        cursor.addRow(arrayOf(DepthContract.KEY_HIDE_ON_AOD, prefs.getBoolean(DepthContract.KEY_HIDE_ON_AOD, true).toString()))
        for (key in listOf(DepthContract.KEY_OFFSET_X, DepthContract.KEY_OFFSET_Y, DepthContract.KEY_SCALE)) {
            val default = if (key == DepthContract.KEY_SCALE) 1f else 0f
            cursor.addRow(arrayOf(key, prefs.getFloat(key, default).toString()))
        }
        cursor.addRow(arrayOf(DepthContract.KEY_OPACITY, prefs.getInt(DepthContract.KEY_OPACITY, 100).toString()))
        cursor.addRow(arrayOf(DepthContract.KEY_UPDATED_AT, prefs.getLong(DepthContract.KEY_UPDATED_AT, 0L).toString()))
        return cursor
    }

    override fun getType(uri: Uri): String? = when (matcher.match(uri)) {
        CODE_MASK -> "image/png"
        CODE_CONFIG -> "vnd.android.cursor.dir/vnd.depthlock.config"
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val CODE_MASK = 1
        private const val CODE_CONFIG = 2
    }
}

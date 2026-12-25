package com.deqin.inout.host.android

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns

/** Only a temporary URI grant from the foreground installer exposes one verified APK, never the parent directory. */
class UpdatePackageProvider : ContentProvider() {
    companion object { const val MIME = "application/vnd.android.package-archive" }

    override fun onCreate() = true
    override fun getType(uri: Uri) = MIME
    private fun archive(uri: Uri): java.io.File {
        val name = uri.pathSegments.single()
        require(name.endsWith(".apk"))
        return UpdateBridge.packageFile(requireNotNull(context), name.removeSuffix(".apk"), "APK")
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r")
        return ParcelFileDescriptor.open(archive(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        val file = archive(uri)
        val fields = mapOf(OpenableColumns.DISPLAY_NAME to file.name, OpenableColumns.SIZE to file.length())
        val names = projection?.filter { it in fields } ?: fields.keys.toList()
        return MatrixCursor(names.toTypedArray()).also { it.addRow(names.map { key -> fields[key] }) }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = throw UnsupportedOperationException()
}

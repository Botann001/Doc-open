// SPDX-License-Identifier: GPL-3.0-or-later
package dev.offlineoffice.office

import android.content.Context
import java.io.File

/**
 * Memeriksa apakah biner native LibreOfficeKit (`libandroidapp.so`) dan aset front-end
 * Collabora Online (`dist/cool.html`) tersedia dalam APK pada perangkat/ABI saat ini.
 */
object OfficeEngineAvailability {
    @Volatile
    private var cached: Boolean? = null

    fun isAvailable(context: Context): Boolean {
        cached?.let { return it }
        val available = checkNow(context)
        cached = available
        return available
    }

    private fun checkNow(context: Context): Boolean {
        val hasFrontEnd = runCatching {
            context.assets.open("dist/cool.html").use { true }
        }.getOrDefault(false)
        if (!hasFrontEnd) return false

        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (!nativeDir.isNullOrBlank() && File(nativeDir, "libandroidapp.so").isFile) {
            return true
        }
        // Cadangan bila native libs tidak diekstrak ke nativeLibraryDir
        return runCatching {
            context.classLoader.javaClass.getMethod("findLibrary", String::class.java)
                .invoke(context.classLoader, "androidapp") != null
        }.getOrDefault(false)
    }
}

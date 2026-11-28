package com.serverbox.download

import com.serverbox.engine.Core
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Shared HTTP helpers for every catalog and download source (jars, Modrinth, icons).
 *  The byte-moving half lives in Rust (`native/serverbox-core/src/http.rs`). */
internal object Http {

    const val UA = "NyxHost/0.1"

    private val destLocks = ConcurrentHashMap<String, Any>()

    fun get(url: String): String = Core.nativeHttpGet(url)

    fun getBytes(url: String): ByteArray = Core.nativeHttpGetBytes(url)

    fun downloadTo(
        dest: File,
        url: String,
        expectedHash: String,
        onProgress: (String, Float) -> Unit,
        hashAlgorithm: String = "SHA-256",
        expectedSize: Long = -1,
    ) {
        // Two parallel addon downloads must never append to the same .part file.
        val lock = destLocks.computeIfAbsent(dest.absolutePath) { Any() }
        synchronized(lock) {
            Core.nativeHttpDownload(
                url, dest.absolutePath, expectedHash, hashAlgorithm, expectedSize,
                Core.Progress { fraction -> onProgress("", fraction) },
            )
        }
    }
}

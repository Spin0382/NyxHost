package com.serverbox.runtime

import com.serverbox.engine.Core
import java.io.File

/**
 * Extracts Termux .deb packages into an app-private prefix.
 *
 * A .deb is an `ar` archive containing `data.tar.{xz,gz}`; we unpack the latter and map
 * `data/data/com.termux/files/usr/...` onto `<prefix>/usr/...` so Termux-built binaries
 * (OpenJDK, Mono) run from our own directory. The unpacking itself lives in Rust
 * (`native/serverbox-core/src/deb.rs`).
 */
object DebExtractor {

    /** Extracts [deb] into [prefixRoot], returning the number of entries written. */
    fun extract(deb: File, prefixRoot: File): Int =
        Core.nativeDebExtract(deb.absolutePath, prefixRoot.absolutePath).toInt()
}

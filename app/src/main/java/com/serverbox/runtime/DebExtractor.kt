package com.serverbox.runtime

import com.serverbox.engine.Core
import java.io.File

/** Extracts Termux .deb files into the private prefix; unpacking lives in Rust. */
object DebExtractor {

    fun extract(deb: File, prefixRoot: File): Int =
        Core.nativeDebExtract(deb.absolutePath, prefixRoot.absolutePath).toInt()
}

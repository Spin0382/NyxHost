package com.serverbox.runtime

import com.serverbox.engine.Core
import java.io.File

/** Extrae .deb de Termux al prefix privado; el desempaquetado vive en Rust. */
object DebExtractor {

    fun extract(deb: File, prefixRoot: File): Int =
        Core.nativeDebExtract(deb.absolutePath, prefixRoot.absolutePath).toInt()
}

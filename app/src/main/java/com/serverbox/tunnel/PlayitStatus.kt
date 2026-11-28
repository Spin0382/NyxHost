package com.serverbox.tunnel

import com.serverbox.engine.Core

/** Parsing rules for `playit-cli status` output; the scanner lives in Rust
 *  (`native/serverbox-core/src/playit.rs`). */
internal object PlayitStatus {
    fun address(raw: String): String? = Core.nativePlayitAddress(raw)
}

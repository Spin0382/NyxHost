package com.serverbox.engine

import java.io.File

/**
 * Process-tree helper for Android. The tree kill itself moved to the Rust core
 * (killpg on a process group), but the tests still need to see whether a pid is alive.
 */
internal object ProcessTree {

    /** True while [pid] still shows up in /proc (a zombie counts until it is reaped). */
    fun exists(pid: Int, procRoot: File = File("/proc")): Boolean =
        File(procRoot, pid.toString()).isDirectory
}

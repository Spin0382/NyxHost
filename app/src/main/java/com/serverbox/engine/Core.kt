package com.serverbox.engine

/**
 * JNI boundary with libserverbox_core (Rust). The child is spawned as a process-group
 * leader, so one killpg stops the whole tree: no shell wrapper, no pidfiles, no /proc.
 */
object Core {
    /** Called from Rust threads; must never block the caller's thread. */
    interface Listener {
        fun onLines(isError: Boolean, lines: Array<String>)
        fun onExit(pid: Int, code: Int)
    }

    init {
        System.loadLibrary("serverbox_core")
    }

    /** Returns the child pid, or throws with the exec failure in the message. */
    external fun nativeStart(
        argv: Array<String>,
        workDir: String,
        envKeys: Array<String>,
        envValues: Array<String>,
        listener: Listener,
    ): Int

    external fun nativeWriteStdin(pid: Int, line: String): Boolean

    /** TERM to the group, 5 s grace, KILL; blocks until the process is reaped. */
    external fun nativeStop(pid: Int)

    // --- server index (opaque per-instance handles) ---

    external fun nativeRepoOpen(path: String): Long
    external fun nativeRepoList(handle: Long): String
    external fun nativeRepoStageSave(handle: Long, configJson: String)
    external fun nativeRepoFlush(handle: Long)
    external fun nativeRepoDelete(handle: Long, id: String)

    // --- network and downloads ---

    /** Called on the thread that started the download. */
    fun interface Progress {
        fun onProgress(fraction: Float)
    }

    external fun nativeHttpGet(url: String): String
    external fun nativeHttpGetBytes(url: String): ByteArray
    // --- runtimes ---

    external fun nativeDebExtract(debPath: String, prefixPath: String): Long

    // --- tunnel ---

    /** Public address from `playit-cli status`, or null while there is none. */
    external fun nativePlayitAddress(raw: String): String?

    // --- SAF imports ---

    /** Copies [fd] (detached from Kotlin, so the core owns it) into [destPath]. */
    external fun nativeImportFd(fd: Int, destPath: String): Long

    external fun nativeHttpDownload(
        url: String,
        destPath: String,
        expectedHash: String,
        algorithm: String,
        expectedSize: Long,
        progress: Progress,
    )
}

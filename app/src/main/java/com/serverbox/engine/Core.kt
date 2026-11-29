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

    // --- índice de servidores (handles opacos por instancia) ---

    external fun nativeRepoOpen(path: String): Long
    external fun nativeRepoList(handle: Long): String
    external fun nativeRepoStageSave(handle: Long, configJson: String)
    external fun nativeRepoFlush(handle: Long)
    external fun nativeRepoDelete(handle: Long, id: String)

    // --- red y descargas ---

    /** Progreso fino de descarga; se invoca en el hilo que inició la descarga. */
    fun interface Progress {
        fun onProgress(fraction: Float)
    }

    external fun nativeHttpGet(url: String): String
    external fun nativeHttpGetBytes(url: String): ByteArray
    // --- runtimes ---

    external fun nativeDebExtract(debPath: String, prefixPath: String): Long

    // --- túnel ---

    /** Dirección pública en la salida de `playit-cli status`, o null si aún no hay. */
    external fun nativePlayitAddress(raw: String): String?

    // --- importación SAF ---

    /**
     * Copia el archivo abierto en [fd] (Kotlin llama antes a `detachFd()`, así que el
     * descriptor pasa a ser del core) dentro de [destPath]. Devuelve los bytes copiados.
     */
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

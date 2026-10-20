package com.serverbox.engine

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Linux process-tree helpers for Android, where [Process.toHandle] and [Process.pid]
 * are deliberately unsupported. Child PIDs are discovered through /proc and signalled
 * with android.os.Process (via reflection, so JVM unit tests still work) or `kill`.
 */
internal object ProcessTree {

    private const val PROC = "/proc"

    /** Reads the PID written by the shell wrapper. */
    fun readPid(pidFile: File): Int? =
        runCatching { pidFile.readText().trim().substringBefore(' ').toIntOrNull() }.getOrNull()

    fun waitForPid(pidFile: File, timeoutMs: Long): Int? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            readPid(pidFile)?.let { return it }
            try {
                Thread.sleep(20)
            } catch (_: InterruptedException) {
                return null
            }
        }
        return readPid(pidFile)
    }

    /** Start time (field 22 of /proc/<pid>/stat); used to detect PID reuse. */
    fun startTicks(pid: Int, procRoot: File = File(PROC)): Long? {
        val text = statText(pid, procRoot) ?: return null
        return fieldsAfterComm(text).getOrNull(19)?.toLongOrNull()
    }

    fun exists(pid: Int, procRoot: File = File(PROC)): Boolean =
        File(procRoot, pid.toString()).isDirectory

    /** Descendants of [root], breadth-first. Empty when /proc is unavailable. */
    fun descendants(root: Int, procRoot: File = File(PROC)): List<Int> {
        val children = HashMap<Int, MutableList<Int>>()
        procRoot.listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            val stat = statText(pid, procRoot) ?: return@forEach
            val ppid = ppidOf(stat) ?: return@forEach
            children.getOrPut(ppid) { ArrayList() }.add(pid)
        }
        val result = ArrayList<Int>()
        val queue = ArrayDeque<Int>()
        queue.add(root)
        val seen = HashSet<Int>()
        while (queue.isNotEmpty()) {
            val parent = queue.removeFirst()
            children[parent]?.forEach { child ->
                if (seen.add(child)) {
                    result.add(child)
                    queue.add(child)
                }
            }
        }
        return result
    }

    /** Sends a signal to [pid]; production uses the Android API, tests fall back to kill. */
    fun signal(pid: Int, signal: Int) {
        if (pid <= 0) return
        val android = runCatching {
            val clazz = Class.forName("android.os.Process")
            clazz.getMethod("sendSignal", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(null, pid, signal)
            true
        }.getOrDefault(false)
        if (android) return
        runCatching {
            ProcessBuilder("sh", "-c", "kill -$signal $pid")
                .redirectErrorStream(true)
                .start()
                .waitFor(2, TimeUnit.SECONDS)
        }
    }

    private fun statText(pid: Int, procRoot: File): String? =
        runCatching { File(File(procRoot, pid.toString()), "stat").readText() }.getOrNull()

    /** Field 4 (PPID): the command name may contain spaces and parentheses. */
    internal fun ppidOf(stat: String): Int? = fieldsAfterComm(stat).getOrNull(1)?.toIntOrNull()

    /**
     * /proc/<pid>/stat is `pid (comm) state ppid ...`; comm can contain spaces and `)`.
     * Everything after the last ')' is whitespace-separated, starting at field 3.
     */
    private fun fieldsAfterComm(stat: String): List<String> {
        val end = stat.lastIndexOf(')')
        if (end < 0 || end + 1 >= stat.length) return emptyList()
        return stat.substring(end + 1).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }
}

package com.serverbox.engine

import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Servers started by this app, remembered so that a killed app (low memory, crash) does not
 * leave them running and holding their ports forever.
 *
 * Each line stores the pid plus the kernel start time of that process. Pids get reused, so a
 * pid alone is not enough: only a matching start time means the process is ours.
 */
class OrphanTracker(
    private val file: File,
    private val procRoot: File = File("/proc"),
    private val killGroup: (Int) -> Unit = { pid -> Os.kill(-pid, OsConstants.SIGKILL) },
) {

    fun record(pid: Int) {
        val start = startTime(pid) ?: return
        synchronized(this) {
            runCatching { file.appendText("$pid $start\n") }
        }
    }

    fun forget(pid: Int) = synchronized(this) {
        val kept = read().filter { it.first != pid }
        if (kept.isEmpty()) {
            runCatching { file.delete() }
        } else {
            runCatching { file.writeText(kept.joinToString("") { "${it.first} ${it.second}\n" }) }
        }
        Unit
    }

    /** Kills groups left behind by a previous app process. Called once, at startup. */
    fun reap() = synchronized(this) {
        for ((pid, start) in read()) {
            if (startTime(pid) == start) runCatching { killGroup(pid) }
        }
        runCatching { file.delete() }
        Unit
    }

    private fun read(): List<Pair<Int, Long>> = runCatching {
        file.readLines().mapNotNull { line ->
            val pid = line.substringBefore(' ').toIntOrNull()
            val start = line.substringAfter(' ', "").toLongOrNull()
            if (pid == null || start == null) null else pid to start
        }
    }.getOrDefault(emptyList())

    /** Field 22 of /proc/<pid>/stat, in clock ticks since boot. */
    private fun startTime(pid: Int): Long? = runCatching {
        File(procRoot, "$pid/stat").readText()
            .substringAfterLast(')')
            .trim()
            .split(' ')[19]
            .toLong()
    }.getOrNull()
}

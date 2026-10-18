package com.serverbox.engine

import android.content.Context
import com.serverbox.runtime.Elf
import java.io.File

/**
 * Locates a JVM that can run on-device.
 *
 * Anvil-MC style apps embed an OpenJDK build compiled against bionic/arm64. We look for
 * an extracted runtime under `<filesDir>/runtimes/<any>/bin/java`. Dropping a JRE there
 * (or setting one up in code) is enough for Minecraft servers to boot.
 */
object JvmLocator {

    fun locate(context: Context): String? {
        val filesDir = context.filesDir
        val candidates = ArrayList<File>(4)

        File(filesDir, "runtimes").listFiles()?.filter { it.isDirectory }?.forEach { runtime ->
            candidates += File(runtime, "bin/java")
        }
        candidates += File(filesDir, "runtimes/bin/java")
        // Prefix populated by RuntimeInstaller (Termux OpenJDK). usr/bin/java is a
        // symlink we create; the jvm path is the fallback for older installs.
        candidates += File(filesDir, "prefix/usr/bin/java")
        File(filesDir, "prefix/usr/lib/jvm").listFiles()?.sortedBy { it.name }?.forEach { jdk ->
            candidates += File(jdk, "bin/java")
        }

        // jniLibs trick fallback: a runtime shipped inside the APK lands in nativeLibraryDir.
        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (nativeDir.isNotBlank()) {
            candidates += File(nativeDir, "libjava_runtime.so")
            candidates += File(nativeDir, "java")
        }

        return candidates.firstOrNull { candidate ->
            candidate.isFile &&
                !Elf.isForeign(candidate) &&
                (candidate.canExecute() || candidate.setExecutable(true))
        }?.absolutePath
    }
}

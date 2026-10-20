package com.serverbox.engine

import android.content.Context
import android.os.Build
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
        File(filesDir, "prefix/usr/lib/jvm").listFiles()
            ?.sortedByDescending { jdk ->
                Regex("(?:java|jdk|openjdk)-(\\d+)").find(jdk.name)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            }
            ?.forEach { jdk -> candidates += File(jdk, "bin/java") }

        // jniLibs trick fallback: a runtime shipped inside the APK lands in nativeLibraryDir.
        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (nativeDir.isNotBlank()) {
            candidates += File(nativeDir, "libjava_runtime.so")
            candidates += File(nativeDir, "java")
        }

        val nativeRoot = nativeDir.takeIf { it.isNotBlank() }?.let { File(it).absolutePath }
        return candidates.firstOrNull { candidate ->
            candidate.isFile &&
                // APK jniLibs are shared objects, not standalone launchers; exec()ing them
                // fails with ENOEXEC/EACCES on modern Android even though the file exists.
                !(Build.VERSION.SDK_INT > 0 &&
                    (candidate.name.endsWith(".so") ||
                        (nativeRoot != null && candidate.absolutePath.startsWith("$nativeRoot/")))) &&
                !Elf.isForeign(candidate) &&
                (candidate.canExecute() || candidate.setExecutable(true))
        }?.absolutePath
    }
}

package com.serverbox.runtime

import android.os.Build
import java.io.File

/**
 * ELF helpers used to keep native runtimes on the device ABI.
 *
 * Android reports every ABI the ROM can run in [Build.SUPPORTED_ABIS]. An app restored
 * from another phone (or installed before a ROM change) can still hold an arm64 prefix
 * on an armv7-only system, and exec() then fails with ENOEXEC. Reading the ELF header is
 * the cheapest reliable check and also catches mismatches the package manager hides.
 */
object Elf {
    const val ARM = 0x28
    const val AARCH64 = 0xB7
    const val X86 = 0x03
    const val X86_64 = 0x3E

    /** ABI directory used by the Termux apt repository (binary-<arch>). */
    val aptArch: String by lazy {
        when (primaryAbi()) {
            "arm64-v8a" -> "aarch64"
            "x86_64" -> "x86_64"
            "x86" -> "i686"
            else -> "arm"
        }
    }

    /** Release suffix used by the playit.gg GitHub assets (playit-linux-<arch>). */
    val playitArch: String by lazy {
        when (primaryAbi()) {
            "arm64-v8a" -> "aarch64"
            "x86_64" -> "amd64"
            "x86" -> "i686"
            else -> "armv7"
        }
    }

    /** True for 64-bit ABIs, whose playit GitHub assets are static musl and run on Android. */
    val is64Bit: Boolean by lazy {
        primaryAbi() == "arm64-v8a" || primaryAbi() == "x86_64"
    }

    val expectedMachine: Int by lazy {
        when (primaryAbi()) {
            "arm64-v8a" -> AARCH64
            "x86_64" -> X86_64
            "x86" -> X86
            else -> ARM
        }
    }

    fun primaryAbi(): String =
        Build.SUPPORTED_ABIS?.firstOrNull()?.lowercase() ?: "armeabi-v7a"

    /** e_machine of [file], or null when it is missing or not an ELF (scripts). */
    fun machine(file: File): Int? {
        if (!file.isFile) return null
        return try {
            file.inputStream().use { input ->
                val header = ByteArray(20)
                var read = 0
                while (read < header.size) {
                    val count = input.read(header, read, header.size - read)
                    if (count <= 0) return null
                    read += count
                }
                val elf = header[0] == 0x7F.toByte() &&
                    header[1] == 'E'.code.toByte() &&
                    header[2] == 'L'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
                if (!elf) return null
                (header[18].toInt() and 0xFF) or ((header[19].toInt() and 0xFF) shl 8)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** True when [file] is a native binary built for a different CPU. */
    fun isForeign(file: File): Boolean {
        val machine = machine(file) ?: return false
        return machine != expectedMachine
    }

    /**
     * PT_INTERP of [file]: the dynamic loader a binary requests. null when it is static
     * or not an ELF. A Linux build asks for /lib/ld-linux*.so*, which Android lacks, so a
     * non-bionic interpreter means the binary can never exec here.
     */
    fun interpreter(file: File): String? {
        if (!file.isFile) return null
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(64)
                raf.readFully(header)
                val elf = header[0] == 0x7F.toByte() &&
                    header[1] == 'E'.code.toByte() &&
                    header[2] == 'L'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
                if (!elf) return null
                val is64 = header[4].toInt() == 2
                val phoff = if (is64) le64(header, 32) else le32(header, 28)
                val phentsize = le16(header, if (is64) 54 else 42)
                val phnum = le16(header, if (is64) 56 else 44)
                for (i in 0 until phnum) {
                    raf.seek(phoff + i.toLong() * phentsize)
                    val ph = ByteArray(phentsize)
                    raf.readFully(ph)
                    if (le32(ph, 0) != 3L) continue
                    val offset = if (is64) le64(ph, 8) else le32(ph, 4)
                    val size = (if (is64) le64(ph, 32) else le32(ph, 16)).coerceAtMost(4096)
                    raf.seek(offset)
                    val bytes = ByteArray(size.toInt())
                    raf.readFully(bytes)
                    return bytes.decodeToString().substringBefore('\u0000')
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** True when [file] is an Android-runnable binary: static or using Android's linker. */
    fun isAndroidNative(file: File): Boolean {
        val interp = interpreter(file) ?: return true
        return interp.startsWith("/system/bin/")
    }

    private fun le16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or
            ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or
            ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun le64(b: ByteArray, o: Int): Long {
        var value = 0L
        for (i in 7 downTo 0) value = (value shl 8) or (b[o + i].toLong() and 0xFF)
        return value
    }
}

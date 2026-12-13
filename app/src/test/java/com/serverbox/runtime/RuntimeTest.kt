package com.serverbox.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackageIndexTest {

    private val fixture = """
        Package: openjdk-17-headless
        Version: 17.0.9-1
        Depends: libc (>= 2.36), libx11 | x11-proto, libstdc++
        Filename: pool/main/o/openjdk-17-headless/openjdk-17-headless_17.0.9-1_aarch64.deb

        Package: libc
        Version: 2.39
        Filename: pool/main/l/libc/libc_2.39_aarch64.deb

        Package: libstdc++
        Version: 14.2
        Depends: libc
        Filename: pool/main/lib/libstdc++/libstdc++_14.2_aarch64.deb

        Package: x11-proto
        Version: 7.7
        Filename: pool/main/x/x11-proto/x11-proto_7.7_aarch64.deb

        Package: mono
        Version: 6.12
        Depends: libc, libstdc++
        Filename: pool/main/m/mono/mono_6.12_aarch64.deb
        Size: 2005468
        SHA256: 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
    """.trimIndent()

    @Test
    fun `streams a large index and honours the deadline`() {
        val builder = StringBuilder()
        repeat(4000) { i ->
            builder.append("Package: pkg-$i\n")
            builder.append("Version: 1.$i\n")
            builder.append("Description: línea de relleno $i\n")
            builder.append("Filename: pool/p/pkg-$i/pkg-${i}_1.${i}_aarch64.deb\n")
            builder.append("Size: ${i + 10}\n")
            builder.append("\n")
        }
        val text = builder.toString()

        val index = PackageIndex.read(text.byteInputStream())
        assertEquals("pkg-3999", index.get("pkg-3999")?.name)
        assertEquals(4009L, index.get("pkg-3999")?.size)

        // An expired deadline must abort immediately (slow-mirror guard).
        val failed = runCatching {
            PackageIndex.read(text.byteInputStream(), deadline = System.currentTimeMillis() - 1)
        }
        assertTrue(failed.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun `parses stanzas with depends and filename`() {
        val index = PackageIndex.parse(fixture)
        val pkg = index.get("openjdk-17-headless")
        assertNotNull(pkg)
        assertEquals("17.0.9-1", pkg!!.version)
        // "libc", "libx11", "x11-proto" (alternativa), "libstdc++"
        assertEquals(4, pkg.depends.size)
        assertTrue(pkg.filename.endsWith("aarch64.deb"))
    }

    @Test
    fun `resolve returns full dependency closure without duplicates`() {
        val index = PackageIndex.parse(fixture)
        val closure = index.resolve(listOf("openjdk-17-headless")).map { it.name }.toSet()

        assertTrue(closure.containsAll(listOf("openjdk-17-headless", "libc", "libstdc++", "x11-proto")))
        assertEquals(4, closure.size)
    }

    @Test
    fun `resolve skips missing and virtual packages`() {
        val index = PackageIndex.parse(fixture)
        val closure = index.resolve(listOf("mono")).map { it.name }.toSet()
        assertEquals(setOf("mono", "libc", "libstdc++"), closure)
    }

    @Test
    fun `resolve installs only the first available alternative`() {
        val index = PackageIndex.parse(
            """
            Package: app
            Version: 1
            Depends: backend-a | backend-b
            Filename: pool/app.deb

            Package: backend-a
            Version: 1
            Filename: pool/a.deb

            Package: backend-b
            Version: 1
            Filename: pool/b.deb
            """.trimIndent(),
        )
        val closure = index.resolve(listOf("app")).map { it.name }.toSet()
        assertEquals(setOf("app", "backend-a"), closure)
    }

    @Test
    fun `firstAvailable picks first existing candidate`() {
        val index = PackageIndex.parse(fixture)
        val picked = index.firstAvailable(listOf("openjdk-99-headless", "mono"))
        assertEquals("mono", picked?.name)
        assertNull(index.firstAvailable(listOf("nope")))
    }

    @Test
    fun `parses the size and sha256 used to reject corrupted debs`() {
        val index = PackageIndex.parse(fixture)
        assertEquals(2005468L, index.get("mono")?.size)
        assertEquals(
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            index.get("mono")?.sha256,
        )
        assertEquals(0L, index.get("libc")?.size)
    }
}

class ElfTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `reads e_machine from 32 and 64 bit headers`() {
        assertEquals(Elf.ARM, machineOf(Elf.ARM, elfClass = 1))
        assertEquals(Elf.AARCH64, machineOf(Elf.AARCH64, elfClass = 2))
        assertEquals(Elf.X86_64, machineOf(Elf.X86_64, elfClass = 2))
    }

    @Test
    fun `returns null for scripts and short files`() {
        val script = tmp.newFile("script.sh").apply { writeText("#!/bin/sh\n") }
        assertNull(Elf.machine(script))
        val short = tmp.newFile("short").apply { writeBytes(byteArrayOf(0x7F, 0x45, 0x4C)) }
        assertNull(Elf.machine(short))
        val missing = File(tmp.root, "missing")
        assertNull(Elf.machine(missing))
    }

    @Test
    fun `isForeign compares against the device abi`() {
        val foreign = tmp.newFile("foreign").apply {
            writeBytes(header(if (Elf.expectedMachine == Elf.ARM) Elf.AARCH64 else Elf.ARM, 1))
        }
        assertTrue(Elf.isForeign(foreign))
        val native = tmp.newFile("native").apply { writeBytes(header(Elf.expectedMachine, 1)) }
        assertTrue(!Elf.isForeign(native))
    }

    @Test
    fun `interpreter reads PT_INTERP for 32 and 64 bit`() {
        val arm = tmp.newFile("arm").apply { writeBytes(dynamicElf("/lib/ld-linux-armhf.so.3", elfClass = 1)) }
        assertEquals("/lib/ld-linux-armhf.so.3", Elf.interpreter(arm))
        val a64 = tmp.newFile("a64").apply { writeBytes(dynamicElf("/lib/ld-linux-aarch64.so.1", elfClass = 2)) }
        assertEquals("/lib/ld-linux-aarch64.so.1", Elf.interpreter(a64))
    }

    @Test
    fun `interpreter is null for static binaries`() {
        val static = tmp.newFile("static").apply { writeBytes(header(Elf.ARM, 1)) }
        assertNull(Elf.interpreter(static))
    }

    @Test
    fun `isAndroidNative accepts bionic and static, rejects glibc`() {
        val glibc = tmp.newFile("glibc").apply { writeBytes(dynamicElf("/lib/ld-linux-armhf.so.3", 1)) }
        assertTrue(!Elf.isAndroidNative(glibc))
        val bionic = tmp.newFile("bionic").apply { writeBytes(dynamicElf("/system/bin/linker", 1)) }
        assertTrue(Elf.isAndroidNative(bionic))
        val static = tmp.newFile("static").apply { writeBytes(header(Elf.ARM, 1)) }
        assertTrue(Elf.isAndroidNative(static))
    }

    private fun machineOf(machine: Int, elfClass: Int): Int? =
        Elf.machine(tmp.newFile().apply { writeBytes(header(machine, elfClass)) })

    /** Minimal ELF with a single PT_INTERP program header pointing at [interp]. */
    private fun dynamicElf(interp: String, elfClass: Int): ByteArray {
        val is64 = elfClass == 2
        val phentsize = if (is64) 56 else 32
        val phoff = if (is64) 64 else 52
        val interpOffset = phoff + phentsize
        val interpBytes = interp.toByteArray() + 0
        val size = interpOffset + interpBytes.size
        val bytes = ByteArray(size)
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = elfClass.toByte()
        putInt(bytes, if (is64) 32 else 28, phoff.toLong(), is64)
        putShort(bytes, if (is64) 54 else 42, phentsize)
        putShort(bytes, if (is64) 56 else 44, 1)
        putInt(bytes, phoff, 3L, is64) // p_type = PT_INTERP
        putInt(bytes, phoff + if (is64) 8 else 4, interpOffset.toLong(), is64) // p_offset
        putInt(bytes, phoff + if (is64) 32 else 16, interpBytes.size.toLong(), is64) // p_filesz
        interpBytes.copyInto(bytes, interpOffset)
        return bytes
    }

    private fun putInt(bytes: ByteArray, offset: Int, value: Long, is64: Boolean) {
        val count = if (is64) 8 else 4
        for (i in 0 until count) bytes[offset + i] = ((value shr (8 * i)) and 0xFF).toByte()
    }

    private fun putShort(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun header(machine: Int, elfClass: Int): ByteArray {
        val bytes = ByteArray(20)
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = elfClass.toByte()
        bytes[18] = (machine and 0xFF).toByte()
        bytes[19] = ((machine shr 8) and 0xFF).toByte()
        return bytes
    }
}

class JavaRuntimeSelectionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun installer() = RuntimeInstaller(File(tmp.root, "prefix"), File(tmp.root, "cache"))

    @Test
    fun `candidates follow Mojang java requirements`() {
        val installer = installer()
        assertEquals(listOf("openjdk-25"), installer.javaCandidates("26.3"))
        assertEquals(listOf("openjdk-25"), installer.javaCandidates("1.21.1", 25))
        assertEquals(listOf("openjdk-21", "openjdk-25"), installer.javaCandidates("1.21.11"))
        assertEquals(listOf("openjdk-21", "openjdk-25"), installer.javaCandidates("1.20.5"))
        assertEquals(listOf("openjdk-17", "openjdk-21", "openjdk-25"), installer.javaCandidates("1.20.4"))
    }

    @Test
    fun `offline fallback maps calendar and classic versions`() {
        val installer = installer()
        assertEquals(25, installer.recommendedJavaMajor(""))
        assertEquals(25, installer.recommendedJavaMajor("26.3"))
        assertEquals(21, installer.recommendedJavaMajor("1.21.11"))
        assertEquals(21, installer.recommendedJavaMajor("1.20.5"))
        assertEquals(17, installer.recommendedJavaMajor("1.20.4"))
    }

    @Test
    fun `installed major follows the usr bin symlink`() {
        val prefix = File(tmp.root, "prefix")
        val jdk = File(prefix, "usr/lib/jvm/java-25-openjdk/bin/java").apply {
            parentFile.mkdirs()
            writeText("stub")
        }
        File(prefix, "usr/bin").mkdirs()
        Files.createSymbolicLink(
            File(prefix, "usr/bin/java").toPath(),
            File("../lib/jvm/${jdk.parentFile.parentFile.name}/bin/java").toPath(),
        )

        assertEquals(25, installer().installedJavaMajor())
    }

    @Test
    fun `fallback picks the newest installed jdk`() {
        val prefix = File(tmp.root, "prefix")
        listOf("java-17-openjdk", "java-25-openjdk").forEach { name ->
            File(prefix, "usr/lib/jvm/$name/bin/java").apply {
                parentFile.mkdirs()
                writeText("stub")
            }
        }

        assertEquals(25, installer().installedJavaMajor())
    }
}

class DebExtractorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `extracts files dirs and symlinks from deb`() {
        val dataTarXz = xzOf(
            tarOf(
                tarEntry("./data/data/com.termux/files/usr/", type = '5'),
                tarEntry("./data/data/com.termux/files/usr/bin/", type = '5'),
                tarEntry("./data/data/com.termux/files/usr/bin/java", "#!/bin/sh\n".toByteArray(), mode = 0b111_101_101),
                tarEntry("./data/data/com.termux/files/usr/lib/libx.so.1", "elf".toByteArray()),
                tarEntry(
                    "./data/data/com.termux/files/usr/bin/java-alt",
                    type = '2',
                    link = "/data/data/com.termux/files/usr/bin/java",
                ),
            ),
        )
        val debFile = tmp.newFile("pkg.deb")
        debFile.writeBytes(
            arOf(
                "debian-binary" to "2.0\n".toByteArray(),
                "data.tar.xz" to dataTarXz,
            ),
        )

        val prefix = File(tmp.root, "prefix")
        val written = DebExtractor.extract(debFile, prefix)

        assertEquals(5, written)
        val java = File(prefix, "usr/bin/java")
        assertTrue(java.isFile)
        assertEquals("#!/bin/sh\n", java.readText())
        assertTrue("binario con permisos de ejecución", java.canExecute())
        assertTrue(File(prefix, "usr/lib/libx.so.1").isFile)
        val link = File(prefix, "usr/bin/java-alt")
        assertTrue("symlink creado", link.exists() || Files.isSymbolicLink(link.toPath()))
    }

    @Test
    fun `replaces a dangling symlink and applies a GNU long link`() {
        val prefix = File(tmp.root, "prefix")
        val dangling = File(prefix, "usr/bin/mono")
        dangling.parentFile!!.mkdirs()
        Files.createSymbolicLink(dangling.toPath(), File("/does/not/exist").toPath())

        val longTarget = "/data/data/com.termux/files/usr/lib/" + "x".repeat(140) + "/libmono.so"
        val deb = tmp.newFile("links.deb")
        deb.writeBytes(
            arOf(
                "debian-binary" to "2.0\n".toByteArray(),
                "data.tar.xz" to xzOf(
                    tarOf(
                        tarEntry("./data/data/com.termux/files/usr/bin/", type = '5'),
                        tarEntry("././@LongLink", longTarget.toByteArray(), type = 'K'),
                        tarEntry("./data/data/com.termux/files/usr/bin/mono", type = '2', link = ""),
                    ),
                ),
            ),
        )

        DebExtractor.extract(deb, prefix)

        val link = File(prefix, "usr/bin/mono")
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals(
            File(prefix, "usr/lib/" + "x".repeat(140) + "/libmono.so").toPath(),
            Files.readSymbolicLink(link.toPath()),
        )
    }


    // --- fixture builders ----------------------------------------------------

    private fun arOf(vararg members: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("!<arch>\n".toByteArray())
        for ((name, data) in members) {
            val header = ByteArray(60)
            name.padEnd(16).toByteArray().copyInto(header, destinationOffset = 0)
            data.size.toString().padStart(10).toByteArray().copyInto(header, destinationOffset = 48)
            "`\n".toByteArray().copyInto(header, destinationOffset = 58)
            out.write(header)
            out.write(data)
            if (data.size and 1 == 1) out.write(0)
        }
        return out.toByteArray()
    }

    private fun tarOf(vararg entries: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (entry in entries) {
            out.write(entry, 0, entry.size)
        }
        repeat(1024) { out.write(0) } // end-of-archive blocks
        return out.toByteArray()
    }

    private fun xzOf(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        XZOutputStream(out, LZMA2Options()).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun tarEntry(
        name: String,
        data: ByteArray = ByteArray(0),
        mode: Int = 0b110_100_100, // 644
        type: Char = '0',
        link: String = "",
    ): ByteArray {
        val header = ByteArray(512)
        name.toByteArray().copyInto(header, destinationOffset = 0, endIndex = minOf(100, name.length))
        octal(mode, 7).copyInto(header, destinationOffset = 100)
        octal(data.size, 11).copyInto(header, destinationOffset = 124)
        header[156] = type.code.toByte()
        link.toByteArray().copyInto(header, destinationOffset = 157, endIndex = minOf(256, link.length))
        // GNU magic ("ustar  \u0000"): the L/K types .deb files use only exist there.
        "ustar  \u0000".toByteArray().copyInto(header, destinationOffset = 257)
        // cksum: sum of the header bytes with the field itself taken as spaces.
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        val sum = header.sumOf { it.toInt() and 0xff }
        (sum.toString(8).padStart(6, '0').toByteArray() + byteArrayOf(0, 32))
            .copyInto(header, destinationOffset = 148)
        val padding = (512 - data.size % 512) % 512
        return header + data + ByteArray(padding)
    }

    private fun octal(value: Int, digits: Int): ByteArray =
        value.toString(8).padStart(digits, '0').toByteArray() + 0
}

class TerrariaInstallerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `keeps Linux folder and drops the bundled mono runtime`() {
        val cache = File(tmp.root, "cache").apply { mkdirs() }
        val zip = File(cache, "terraria-server-1458.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            fun write(name: String, content: String) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
            write("1458/Linux/TerrariaServer.exe", "stub")
            write("1458/Linux/TerrariaServer.dll", "stub")
            write("1458/Linux/changelog.txt", "notes")
            write("1458/Linux/System.dll", "bundled-bcl")
            write("1458/Linux/mscorlib.dll", "bundled-bcl")
            write("1458/Windows/TerrariaServer.exe", "other-os")
            write("1458/changelog.txt", "top-level")
        }

        val installer = TerrariaInstaller(cache)
        val serverDir = File(tmp.root, "server")
        installer.installInto(serverDir, "1458") { _, _ -> }

        assertTrue("server.exe bajo Linux/", File(serverDir, "Linux/TerrariaServer.exe").isFile)
        assertTrue(File(serverDir, "Linux/TerrariaServer.dll").isFile)
        assertTrue(File(serverDir, "Linux/changelog.txt").isFile)
        assertTrue("System.dll del runtime bundleado se omite", !File(serverDir, "Linux/System.dll").exists())
        assertTrue("mscorlib.dll bundleado se omite", !File(serverDir, "Linux/mscorlib.dll").exists())
        assertTrue("otras plataformas se ignoran", !File(serverDir, "Windows/TerrariaServer.exe").exists())
        assertTrue("contenido fuera de Linux/ se ignora", !File(serverDir, "changelog.txt").exists())
        assertTrue("isInstalled detecta el build extraído", installer.isInstalled(serverDir, "1458"))
    }

    @Test
    fun `catalogue is newest first and unknown builds fall back to latest`() {
        val installer = TerrariaInstaller(File(tmp.root, "cache"))
        val builds = installer.releases.map { it.build.toInt() }
        assertTrue("el catálogo va de más nuevo a más viejo", builds.zipWithNext().all { (newer, older) -> newer > older })

        // A build this app has never seen must resolve to the latest known release,
        // and its zip name/URL must follow from that build — never from a literal.
        val resolved = installer.release("99999")
        assertEquals(installer.releases.first(), resolved)
        assertEquals("terraria-server-${resolved.build}.zip", resolved.zipName)
        assertTrue(resolved.zipUrl.endsWith(resolved.zipName))
    }

    @Test
    fun `extracts whatever build the catalogue resolves and skips escapes`() {
        val cache = File(tmp.root, "cache").apply { mkdirs() }
        val installer = TerrariaInstaller(cache)
        // The fixture takes its build number from the catalogue, so adding a new
        // Terraria release to the list cannot silently stale-date this test.
        val build = installer.releases.first().build
        val zip = File(cache, "terraria-server-$build.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            fun write(name: String, content: String) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
            write("$build/Linux/TerrariaServer.exe", "stub")
            write("$build/Linux/sub/keep.txt", "keep")
            write("$build/Linux/../evil.txt", "escape")
        }

        val serverDir = File(tmp.root, "server")
        // Unknown build on purpose: resolution must fall back to the catalogue's latest.
        installer.installInto(serverDir, "99999") { _, _ -> }

        assertTrue(File(serverDir, "Linux/TerrariaServer.exe").isFile)
        assertTrue(File(serverDir, "Linux/sub/keep.txt").isFile)
        assertTrue("una entrada con .. nunca sale del directorio", !File(tmp.root, "evil.txt").exists())
        assertTrue("isInstalled acepta el mismo build desconocido", installer.isInstalled(serverDir, "99999"))
    }
}

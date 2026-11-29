package com.serverbox.baselineprofile

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * CPU and frame cost while navigating: opens the app once and swipes a long screen.
 * Writes `CPU_MEDIA`, `FRAMES`, `JANK` and `VENTANA` to logcat under the NyxBench tag.
 */
@RunWith(AndroidJUnit4::class)
class CpuBenchmark {

    private val device: UiDevice
        get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test
    fun cpuWhileNavigating() {
        device.executeShellCommand("am force-stop $PACKAGE")
        device.executeShellCommand("am start -W -n $PACKAGE/.MainActivity")
        Thread.sleep(3_000)

        // Without servers the app opens the wizard: walk to the version list, which is
        // long and scrollable, without creating or installing anything.
        if (device.findObject(By.text("Omitir")) != null) {
            device.findObject(By.text("Minecraft"))?.click()
            device.findObject(By.text("Siguiente"))?.click()
            Thread.sleep(1_500)
            device.findObject(By.text("Siguiente"))?.click()
            Thread.sleep(2_000)
        } else {
            // With servers present, the settings form is the longest screen.
            device.findObject(By.desc("Ajustes del servidor"))?.click()
            Thread.sleep(1_500)
        }

        val pid = device.executeShellCommand("pidof $PACKAGE").trim().split(" ").first()
        assertTrue("sin proceso para $PACKAGE", pid.isNotEmpty())

        device.executeShellCommand("dumpsys gfxinfo $PACKAGE reset")
        val ticksBefore = cpuTicks(pid)
        val startMs = SystemClock.elapsedRealtime()

        // Swipe without pause: each gesture paints ~20 frames and the process stays warm.
        val deadline = startMs + SECONDS * 1_000
        while (SystemClock.elapsedRealtime() < deadline) {
            device.swipe(360, 1_300, 360, 400, 20)
            device.swipe(360, 400, 360, 1_300, 20)
        }

        val wallMs = SystemClock.elapsedRealtime() - startMs
        val cpuMs = (cpuTicks(pid) - ticksBefore) * 1_000.0 / HZ
        val gfx = device.executeShellCommand("dumpsys gfxinfo $PACKAGE")

        Log.i(TAG, "CPU_MEDIA=" + "%.1f".format(cpuMs / wallMs * 100) + "%")
        Log.i(
            TAG,
            "FRAMES=" + (
                gfx.lineSequence().firstOrNull { it.contains("Total frames rendered") }
                    ?.substringAfter(":")?.trim() ?: "?"
                )
        )
        Log.i(
            TAG,
            "JANK=" + (
                gfx.lineSequence().firstOrNull { it.contains("Janky frames") }
                    ?.substringAfter(":")?.trim()?.substringBefore("(")?.trim() ?: "?"
                )
        )
        Log.i(TAG, "VENTANA=${wallMs}ms")
    }

    /** utime + stime of the process, in system clock ticks (HZ per second). */
    private fun cpuTicks(pid: String): Long {
        val stat = device.executeShellCommand("cat /proc/$pid/stat").trim()
        // The comm field can hold spaces and parentheses: cut after the last ')'.
        val fields = stat.substringAfterLast(')').trim().split(" ")
        // After ')' the first field is state (index 0), so utime=11 and stime=12.
        return fields[11].toLong() + fields[12].toLong()
    }

    private companion object {
        const val PACKAGE = "com.serverbox"
        const val SECONDS = 12
        const val HZ = 100.0
        const val TAG = "NyxBench"
    }
}

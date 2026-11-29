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
 * Cuánto CPU y cuántos frames cuesta moverse por la app.
 *
 * Abre la app una sola vez (nada de relanzarla en bucle) y desliza una pantalla larga de forma
 * continua durante [SECONDS] segundos, que es donde de verdad se dibuja: la lista de versiones
 * del asistente o el formulario de ajustes, según el estado de la app. Del proceso se leen
 * utime+stime de /proc y de gfxinfo los frames totales y los que se saltaron el vsync.
 *
 * Imprime `CPU_MEDIA=..%`, `FRAMES=..`, `JANK=..` y `VENTANA=..ms`.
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

        // Sin servidores la app abre el asistente: se avanza hasta la lista de versiones, que es
        // larga y desplazable, sin crear ni instalar nada.
        if (device.findObject(By.text("Omitir")) != null) {
            device.findObject(By.text("Minecraft"))?.click()
            device.findObject(By.text("Siguiente"))?.click()
            Thread.sleep(1_500)
            device.findObject(By.text("Siguiente"))?.click()
            Thread.sleep(2_000)
        } else {
            // Con servidores, el formulario de ajustes es la pantalla más larga.
            device.findObject(By.desc("Ajustes del servidor"))?.click()
            Thread.sleep(1_500)
        }

        val pid = device.executeShellCommand("pidof $PACKAGE").trim().split(" ").first()
        assertTrue("sin proceso para $PACKAGE", pid.isNotEmpty())

        device.executeShellCommand("dumpsys gfxinfo $PACKAGE reset")
        val ticksBefore = cpuTicks(pid)
        val startMs = SystemClock.elapsedRealtime()

        // Deslizar sin pausa: cada gesto pinta ~20 frames y el proceso no se enfría.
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

    /** utime + stime del proceso, en ticks de reloj del sistema (HZ por segundo). */
    private fun cpuTicks(pid: String): Long {
        val stat = device.executeShellCommand("cat /proc/$pid/stat").trim()
        // El campo comm puede llevar espacios y paréntesis: se corta tras el último ')'.
        val fields = stat.substringAfterLast(')').trim().split(" ")
        // Tras el ')' el primer campo es state (índice 0), así que utime=11 y stime=12.
        return fields[11].toLong() + fields[12].toLong()
    }

    private companion object {
        const val PACKAGE = "com.serverbox"
        const val SECONDS = 12
        const val HZ = 100.0
        const val TAG = "NyxBench"
    }
}

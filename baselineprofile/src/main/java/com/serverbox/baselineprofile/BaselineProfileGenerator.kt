package com.serverbox.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Genera un baseline profile del arranque en frío y de la primera interacción con la
 * lista. Sólo ejercita el camino de inicio (sin arrancar ningún servidor) para que el
 * perfil sea estable y no dependa del contenido del usuario.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() = rule.collect(packageName = PACKAGE) {
        pressHome()
        startActivityAndWait()
        device.waitForIdle()

        // Ruta de primer uso: abrir el diálogo de crear servidor y volver.
        device.findObject(By.text("serverbox"))?.let {
            device.wait(Until.hasObject(By.text("Túnel")), 5_000)
        }
        device.waitForIdle()
    }

    private companion object {
        const val PACKAGE = "com.serverbox"
    }
}

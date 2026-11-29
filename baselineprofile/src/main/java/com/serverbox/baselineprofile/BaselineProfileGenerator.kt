package com.serverbox.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates a baseline profile for startup, the list, the detail/console, the wizard and the
 * tunnel sheet. It never creates, installs or modifies servers: it only walks the UI.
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

        // First run opens the wizard; skipping is in-memory, so no persisted state changes.
        device.findObject(By.text("Omitir por ahora"))?.click()
        device.wait(Until.hasObject(By.text("Túnel")), 5_000)
        device.waitForIdle()

        // List -> detail -> console. Only reads an existing server, if there is one.
        device.findObjects(By.textContains("jugadores")).firstOrNull()?.click()
        device.waitForIdle()
        if (device.wait(Until.hasObject(By.text("CONSOLA")), 3_000)) {
            device.waitForIdle()
            device.pressBack()
            device.waitForIdle()
        }

        // Create wizard: step 1 (game) and step 2 (software/mods). No install is triggered.
        device.findObject(By.desc("Nuevo servidor"))?.click()
        device.waitForIdle()
        device.findObject(By.text("Minecraft"))?.click()
        device.waitForIdle()
        device.findObject(By.textContains("SIGUIENTE"))?.click()
        device.waitForIdle()
        device.pressBack()
        device.pressBack()
        device.waitForIdle()

        // Tunnel sheet.
        device.findObject(By.text("Túnel"))?.click()
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
    }

    private companion object {
        const val PACKAGE = "com.serverbox"
    }
}

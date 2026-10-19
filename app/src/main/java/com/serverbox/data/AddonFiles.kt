package com.serverbox.data

/**
 * Naming rules for mods/plugins folders. Disabled files keep the original name plus a
 * `.disabled` suffix, which every server loader ignores, so enabling/disabling is a
 * reversible rename that never deletes the jar.
 */
object AddonFiles {

    const val DISABLED_SUFFIX = ".disabled"

    const val MODS_DIR = "mods"
    const val PLUGINS_DIR = "plugins"

    fun isDisabled(name: String): Boolean = name.endsWith(DISABLED_SUFFIX, ignoreCase = true)

    fun stripDisabled(name: String): String =
        if (isDisabled(name)) name.dropLast(DISABLED_SUFFIX.length) else name

    fun toggleName(name: String): String =
        if (isDisabled(name)) stripDisabled(name) else name + DISABLED_SUFFIX

    /** SAF display names can carry slashes and control characters; keep them filesystem-safe. */
    fun sanitize(name: String): String {
        val cleaned = name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001F/\\\\]"), "_")
            .trim()
            .take(120)
        return cleaned.ifBlank { "addon.jar" }
    }

    /** `lithium.jar` + {`lithium.jar`} -> `lithium (1).jar` */
    fun uniqueName(existing: Set<String>, wanted: String): String {
        if (wanted !in existing) return wanted
        val dot = wanted.lastIndexOf('.')
        val base = if (dot > 0) wanted.substring(0, dot) else wanted
        val extension = if (dot > 0) wanted.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = "$base ($index)$extension"
            if (candidate !in existing) return candidate
            index++
        }
    }
}

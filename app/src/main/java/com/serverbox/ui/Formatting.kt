package com.serverbox.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared label formatting. Formatters are created once and list rows receive preformatted
 * labels, so scrolling never allocates a [SimpleDateFormat] per row and composition.
 */
private val DATE_FORMAT = SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault())

internal fun formatDate(millis: Long): String =
    if (millis <= 0) "—" else synchronized(DATE_FORMAT) { DATE_FORMAT.format(Date(millis)) }

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

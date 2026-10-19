package com.serverbox.download

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Tiny icon loader for Modrinth project logos: memory LRU + disk cache, honoring the same
 * "no third-party libraries" line as the rest of the downloads. Icons are 96 px webp.
 */
object ModrinthIcons {

    private val memory = LruCache<String, Bitmap>(48)
    private val lock = Any()

    suspend fun load(context: Context, url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        synchronized(lock) { memory.get(url) }?.let { return@withContext it.asImageBitmap() }
        val dir = File(context.cacheDir, "modrinth-icons").apply { mkdirs() }
        val file = File(dir, sha1(url) + ".webp")
        val bitmap = try {
            if (file.exists()) {
                BitmapFactory.decodeFile(file.absolutePath)
            } else {
                val bytes = Http.getBytes(url)
                file.writeBytes(bytes)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return@withContext null
        synchronized(lock) { memory.put(url, bitmap) }
        bitmap.asImageBitmap()
    }

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

package dev.opencoms.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Character

/**
 * Loads the W5 starter cast bundled from characters/ into assets/characters/
 * at build time (see copyCharacters in build.gradle.kts). Kept identical in
 * phone and wear modules.
 */
object CharacterAssets {
    private val cache = HashMap<String, Bitmap?>()

    fun install(context: Context) {
        Cast.install { path ->
            try {
                context.assets.open("characters/$path").bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                null
            }
        }
        Log.i("OpenComs", "cast: ${Cast.all.joinToString { it.id + if (it.sprites != null) "*" else "" }}")
    }

    fun sheet(context: Context, c: Character): Bitmap? = c.sprites?.let { load(context, c, it.file) }

    fun headshot(context: Context, c: Character): Bitmap? = load(context, c, "headshot.png")

    fun icon(context: Context, c: Character): Bitmap? = load(context, c, "icon.png")

    private fun load(context: Context, c: Character, file: String): Bitmap? {
        val dir = c.assetDir ?: return null
        val key = "$dir/$file"
        synchronized(cache) {
            if (cache.containsKey(key)) return cache[key]
        }
        val bmp = try {
            context.assets.open("characters/$key").use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        }
        synchronized(cache) { cache[key] = bmp }
        return bmp
    }
}

package com.ndev.calmit

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shows a song's own cover, or a plain note when it has none. */
class Covers(context: Context, private val scope: CoroutineScope) {
    private val resolver = context.applicationContext.contentResolver
    private val side = (56 * context.resources.displayMetrics.density).toInt()
    private val found = LruCache<Long, Bitmap>(80)
    private val missing = HashSet<Long>()

    fun show(song: Song, view: ImageView) {
        (view.tag as? Job)?.cancel()
        view.tag = null
        val ready = found.get(song.id)
        view.setImageBitmap(ready)
        if (ready != null || song.id in missing) return
        view.tag = scope.launch {
            val cover = withContext(Dispatchers.IO) {
                runCatching { resolver.loadThumbnail(song.uri, Size(side, side), null) }.getOrNull()
            }
            if (cover == null) missing += song.id
            else {
                found.put(song.id, cover)
                view.setImageBitmap(cover)
            }
        }
    }
}

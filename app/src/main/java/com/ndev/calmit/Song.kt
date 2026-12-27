package com.ndev.calmit

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

data class Song(val id: Long, val title: String, val artist: String, val durationMs: Long) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

    fun toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id.toString())
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).build())
        .build()

    companion object {
        /** Two matching colours that always belong to the same song. */
        fun colors(id: Long): IntArray = PALETTES[(id % PALETTES.size).toInt()]

        private val PALETTES = arrayOf(
            intArrayOf(0xFF7B61FF.toInt(), 0xFFFF7A9C.toInt()),
            intArrayOf(0xFF2F7BFF.toInt(), 0xFF35E0E6.toInt()),
            intArrayOf(0xFFFF4D6D.toInt(), 0xFFFF9A4D.toInt()),
            intArrayOf(0xFF12B5A6.toInt(), 0xFF3D7BFF.toInt()),
            intArrayOf(0xFFB14DFF.toInt(), 0xFFFF5FA8.toInt()),
            intArrayOf(0xFFFF8A3D.toInt(), 0xFFFFD27A.toInt()),
            intArrayOf(0xFF1FC98B.toInt(), 0xFF4DE3FF.toInt()),
            intArrayOf(0xFFE0364F.toInt(), 0xFF8A4DFF.toInt()),
        )

        fun loadAll(context: Context): List<Song> {
            val songs = ArrayList<Song>()
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION
                ),
                "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 5000",
                null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE"
            )?.use { c ->
                while (c.moveToNext()) {
                    val artist = c.getString(2).takeUnless { it == null || it == MediaStore.UNKNOWN_STRING }
                    songs += Song(c.getLong(0), c.getString(1).orEmpty(), artist.orEmpty(), c.getLong(3))
                }
            }
            return songs
        }
    }
}

fun formatTime(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

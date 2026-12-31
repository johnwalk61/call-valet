package spam.blocker.util

import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * Index of Walker Call Answer recordings, for marking history entries that
 * were answered+recorded by the Assistant. Recordings live in MediaStore
 * under Recordings/Walker Call Answer (and the legacy AM Call Assistant
 * folder for pre-fork recordings). Filenames carry no phone number, so
 * matching to a history entry is by time: a recording starts shortly after
 * screening (record.time), with no duration stored on the history side.
 */
object CallRecordings {

    data class Entry(val startMs: Long, val uri: Uri)

    private val FOLDERS = listOf(
        "Recordings/Walker Call Answer",
        "Recordings/AM Call Assistant",
    )

    fun load(context: Context): List<Entry> {
        val out = mutableListOf<Entry>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATE_ADDED,
        )
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        for (folder in FOLDERS) {
            runCatching {
                context.contentResolver.query(
                    base,
                    projection,
                    "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf("$folder%"),
                    "${MediaStore.Audio.Media.DATE_ADDED} ASC",
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val addedSec = cursor.getLong(dateIdx)
                        if (id > 0 && addedSec > 0) {
                            out += Entry(addedSec * 1000L, Uri.withAppendedPath(base, id.toString()))
                        }
                    }
                }
            }
        }
        return out.sortedBy { it.startMs }
    }

    /**
     * The recording for a call screened at [callTimeMs], if any: the earliest
     * recording starting in [callTime-10s, callTime+180s]. Screening happens
     * at ring start; the answer (and its recording) follows within seconds.
     */
    fun find(entries: List<Entry>, callTimeMs: Long): Entry? =
        entries.firstOrNull { it.startMs >= callTimeMs - 10_000L && it.startMs <= callTimeMs + 180_000L }
}

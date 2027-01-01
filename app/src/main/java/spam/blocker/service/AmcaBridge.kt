package spam.blocker.service

import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.widget.Toast
import spam.blocker.util.spf
import com.walker.callvalet.R
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * Bridge to AM Call Assistant (com.adiraimaji.amcallassistant, Apache-2.0):
 * fires its Locale "AM Answering Machine" one-shot action so it answers
 * the ringing call at once, plays a silent greeting and records the
 * caller. No AMCA code is copied here — only its public plugin protocol
 * (com.twofortyfouram.locale.intent.action.FIRE_SETTING + FIELD_CONFIG
 * v8 serialisation, see PluginContract in AMCA) is spoken.
 */
object AmcaBridge {

    const val AMCA_PACKAGE = "com.walker.callanswer"


    private const val ACTION_FIRE = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
    private const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    private const val FIELD_CONFIG = "com.adiraimaji.amcallassistant.tasker.config"
    private const val FIELD_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"

    private const val SILENT_NAME = "callvalet-silent-greeting.wav"
    private const val SILENT_RELATIVE_PATH = "Music/CallValet"

    // ---- "X calls handled" shade counter ---------------------------------
    // One cumulative, low-importance notification (shade only, no popup),
    // incremented on every Assistant fire and cleared when Call Valet is
    // opened (MainActivity onCreate/onNewIntent via clearHandled).
    const val HANDLED_CHANNEL_ID = "callvalet_handled"
    const val HANDLED_NOTIF_ID = 77001
    private const val HANDLED_PREFS = "callvalet_handled_counts"
    private const val KEY_HANDLED_COUNT = "handled_count"

    fun handledCount(context: Context): Int =
        context.getSharedPreferences(HANDLED_PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_HANDLED_COUNT, 0)

    fun noteHandled(context: Context) {
        val prefs = context.getSharedPreferences(HANDLED_PREFS, Context.MODE_PRIVATE)
        val count = prefs.getInt(KEY_HANDLED_COUNT, 0) + 1
        prefs.edit().putInt(KEY_HANDLED_COUNT, count).apply()

        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        mgr.createNotificationChannel(
            NotificationChannel(
                HANDLED_CHANNEL_ID, "Calls handled", NotificationManager.IMPORTANCE_LOW
            ).apply { setSound(null, null) }
        )
        val openIntent = Intent(context, spam.blocker.ui.main.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (count == 1) "1 call handled" else "$count calls handled"
        val notification = Notification.Builder(context, HANDLED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle("Call Valet")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { mgr.notify(HANDLED_NOTIF_ID, notification) }
    }

    fun clearHandled(context: Context) {
        context.getSharedPreferences(HANDLED_PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_HANDLED_COUNT, 0).apply()
        context.getSystemService(NotificationManager::class.java)?.cancel(HANDLED_NOTIF_ID)
    }

    // ---- Prerecorded spoken greeting -------------------------------------
    // The spoken greeting is synthesized here, in Call Valet, as soon as
    // the text is entered (debounced in the settings UI) — so at fire time
    // it is an audio file like any other, with no TTS latency on the call
    // path. Keyed by a hash of the text so edits re-record.
    private const val PRE_NAME = "callvalet-greeting.wav"
    private const val PRE_PREFS = "callvalet_greeting_pre"
    private const val KEY_PRE_HASH = "pre_hash"

    private fun greetingHash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(16)

    /** The prerecorded file for exactly this text, or null. */
    fun prerecordedUriFor(context: Context, textRaw: String): Uri? {
        val text = textRaw.trim()
        if (text.isEmpty()) return null
        val stored = context.getSharedPreferences(PRE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PRE_HASH, null)
        if (stored != greetingHash(text)) return null
        return findMediaByName(context, PRE_NAME)
    }

    private fun findMediaByName(context: Context, name: String): Uri? {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        return runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ?",
                arrayOf(name),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
            }
        }.getOrNull()
    }

    /** Synthesizes [text] with the system TTS voice into MediaStore and
     *  remembers its hash. No-op (returns the existing URI) if current. */
    suspend fun prerecordGreetingText(context: Context, textRaw: String): Uri? =
        withContext(Dispatchers.IO) {
            val text = textRaw.trim()
            if (text.isEmpty()) return@withContext null
            prerecordedUriFor(context, text)?.let { return@withContext it }

            val ready = CompletableDeferred<Boolean>()
            val tts = TextToSpeech(context.applicationContext) { status ->
                ready.complete(status == TextToSpeech.SUCCESS)
            }
            try {
                if (withTimeoutOrNull(10_000) { ready.await() } != true) return@withContext null
                val done = CompletableDeferred<Boolean>()
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) { done.complete(true) }
                    @Deprecated("deprecated")
                    override fun onError(id: String?) { done.complete(false) }
                    override fun onError(id: String?, code: Int) { done.complete(false) }
                })
                val wav = File(context.cacheDir, "callvalet-greeting-tts.wav")
                val started = tts.synthesizeToFile(text, null, wav, "callvalet-greeting") ==
                    TextToSpeech.SUCCESS
                if (!started) return@withContext null
                if (withTimeoutOrNull(20_000) { done.await() } != true) return@withContext null
                val bytes = wav.readBytes()
                if (bytes.isEmpty()) return@withContext null
                val uri = writeMediaAudio(context, PRE_NAME, "audio/x-wav", bytes)
                if (uri != null) {
                    context.getSharedPreferences(PRE_PREFS, Context.MODE_PRIVATE)
                        .edit().putString(KEY_PRE_HASH, greetingHash(text)).apply()
                }
                uri
            } finally {
                runCatching { tts.shutdown() }
            }
        }

    /** Writes [bytes] as Music/CallValet/<name>, replacing any existing copy. */
    private fun writeMediaAudio(context: Context, name: String, mime: String, bytes: ByteArray): Uri? {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        findMediaByName(context, name)?.let { existing ->
            val written = runCatching {
                context.contentResolver.openOutputStream(existing, "wt")?.use { it.write(bytes) }
                true
            }.getOrDefault(false)
            if (written) return existing
        }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, SILENT_RELATIVE_PATH)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = runCatching { context.contentResolver.insert(collection, values) }.getOrNull()
            ?: return null
        return runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
            uri
        }.getOrNull()
    }

    fun isInstalled(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(AMCA_PACKAGE, 0) }.isSuccess

    private fun escape(value: String): String =
        value.replace("|", "%7C").replace("\n", "%0A").replace("\r", "")

    /** Walker Call Answer PluginContract.Config.serialise() v9, kind=answer (one-shot). */
    private fun answerConfig(
        delaySec: Int,
        longestSec: Int,
        greetingKind: String,
        greetingText: String,
        audioPath: String,
        reason: String = "",
    ): String = listOf(
        "9",
        "answer",
        "0", // revert
        "1", // mainOn (unused for answer kind)
        "0", // answerOn (unused; one-shot is always on)
        delaySec.toString(),
        "default", // dnd -> app setting
        longestSec.toString(),
        escape(greetingText),
        Base64.getEncoder().encodeToString("default".toByteArray(Charsets.UTF_8)), // voiceId
        escape(audioPath),
        escape(""), // callNumber
        escape("message"), // callDuration
        escape("wait"), // callBusy
        "1000", // callDelayMs
        escape(greetingKind),
        escape(""), // answerProfileId (custom fields above)
        escape(""), // callProfileId
        escape(""), // customGreetingId
        escape(reason),
    ).joinToString("|")

    /** 2 seconds of silence, 48 kHz mono 16-bit WAV (AMCA decodes to 48 kHz PCM). */
    private fun silentWavBytes(): ByteArray {
        val sampleRate = 48000
        val seconds = 2
        val dataSize = sampleRate * seconds * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        fun w32(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        fun w16(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        }
        out.write(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        w32(36 + dataSize)
        out.write(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))
        out.write(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
        w32(16); w16(1); w16(1); w32(sampleRate); w32(sampleRate * 2); w16(2); w16(16)
        out.write(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
        w32(dataSize)
        out.write(ByteArray(dataSize))
        return out.toByteArray()
    }

    /** Finds (or writes once via MediaStore) the silent greeting; returns its content URI. */
    fun ensureSilentGreeting(context: Context): Uri? {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ?",
                arrayOf(SILENT_NAME),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    return ContentUris.withAppendedId(collection, cursor.getLong(0))
                }
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, SILENT_NAME)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, SILENT_RELATIVE_PATH)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = runCatching { context.contentResolver.insert(collection, values) }.getOrNull() ?: return null
        return runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(silentWavBytes()) }
            val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
            uri
        }.getOrNull()
    }

    /**
     * Fires Walker Call Answer's one-shot answering action: answer now (delay 0s, immediate), play
     * the greeting (silent file / spoken text / audio file), record up
     * to longestSec. [grantUri] (file greetings) is attached to the
     * intent so AMCA can read it.
     */
    fun fireAssistantAnswer(
        context: Context,
        longestSec: Int,
        greetingKind: String,
        greetingText: String,
        audioPath: String,
        grantUri: Uri?,
        reason: String = "",
    ) {
        val bundle = Bundle().apply {
            putString(
                FIELD_CONFIG,
                answerConfig(
                    delaySec = 0,
                    longestSec = longestSec,
                    greetingKind = greetingKind,
                    greetingText = greetingText,
                    audioPath = audioPath,
                    reason = reason,
                )
            )
            putString(FIELD_BLURB, "Call Valet assistant")
        }
        val intent = Intent(ACTION_FIRE).apply {
            setPackage(AMCA_PACKAGE)
            putExtra(EXTRA_BUNDLE, bundle)
            if (grantUri != null) {
                // No intent.data: with a data URI set, system delivery to a
                // manifest receiver whose filter declares no data scheme is
                // silently dropped (measured 2026-12-31: file-mode greetings
                // never arrived). The ClipData alone carries the URI grant;
                // the receiver reads the path from the config string.
                clipData = ClipData.newUri(context.contentResolver, "Call Valet greeting", grantUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.sendBroadcast(intent)
        noteHandled(context)
        runCatching {
            if (spf.BlockType(context).assistantToast) {
                val message = if (reason.isNotBlank()) "Call intercepted: $reason" else "Call intercepted"
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

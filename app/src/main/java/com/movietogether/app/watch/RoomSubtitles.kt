package com.movietogether.app.watch

import android.content.Context
import android.net.Uri
import android.os.BatteryManager
import android.os.Process
import android.util.Log
import com.movietogether.app.SessionAdmission
import com.movietogether.app.RoomPreferences
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class SubtitleState(
    val cues: List<SubtitleCue> = emptyList(),
    val phase: Phase = Phase.IDLE,
    val language: SpeechLanguage = SpeechLanguage.ENGLISH,
    val progress: Float = 0f,
    val problem: String = "",
) {
    enum class Phase { IDLE, DOWNLOADING, LISTENING, DONE, FAILED }
    val busy: Boolean get() = phase == Phase.DOWNLOADING || phase == Phase.LISTENING
}

/** What is said at a moment of the movie, and how the host's phone passes it on. */
internal object SubtitleWire {
    fun at(cues: List<SubtitleCue>, positionMs: Long): String? {
        val found = cues.binarySearchBy(positionMs) { it.startMs }
        val cue = cues.getOrNull(if (found >= 0) found else -found - 2) ?: return null
        return cue.text.takeIf { positionMs < cue.endMs }
    }

    /** Only the new subtitles travel: [from] is how many the viewers already have. */
    fun encode(cues: List<SubtitleCue>, from: Int = 0): JSONObject = JSONObject().put("type", "subtitles").put("from", from)
        .put("cues", JSONArray().apply {
            cues.drop(from).forEach { put(JSONArray().put(it.startMs).put(it.endMs).put(it.text)) }
        })

    /** @return the longer list, or null when something before it is missing or the message is broken. */
    fun merge(known: List<SubtitleCue>, message: JSONObject): List<SubtitleCue>? {
        val from = message.optInt("from", -1)
        val list = message.optJSONArray("cues") ?: return null
        if (from < 0 || from > known.size || from + list.length() > MAX_CUES) return null
        val added = (0 until list.length()).map { i ->
            val cue = list.optJSONArray(i) ?: return null
            SubtitleCue(cue.optLong(0), cue.optLong(1), cue.optString(2).take(MAX_TEXT))
        }
        return known.take(from) + added
    }

    private const val MAX_CUES = 20_000
    private const val MAX_TEXT = 200
}

/** When subtitles may be made without asking: never at the cost of an empty battery. */
internal object AutoSubtitles {
    const val MIN_BATTERY = 30

    fun shouldStart(enabled: Boolean, hasSubtitles: Boolean, languageReady: Boolean, charging: Boolean, batteryPercent: Int): Boolean =
        enabled && !hasSubtitles && languageReady && (charging || batteryPercent >= MIN_BATTERY)
}

/**
 * Subtitles for the whole room. The host's phone listens to its own movie; viewers only receive text.
 * The room's foreground service keeps this going while the host's screen is off.
 */
object RoomSubtitles {
    private const val TAG = "RoomSubtitles"
    val state = MutableStateFlow(SubtitleState())
    private var work: AtomicBoolean? = null

    /** A room opened: use what was made earlier for this movie, or make it if the host wants that. */
    fun openRoom(context: Context, movie: Uri) {
        clear()
        val app = context.applicationContext
        val made = MadeSubtitles(app)
        val saved = made.of(movie.toString())?.let { file ->
            runCatching { SubtitleWire.merge(emptyList(), JSONObject(file.readText())) }.getOrNull()
        }
        if (!saved.isNullOrEmpty()) {
            state.value = SubtitleState(saved, SubtitleState.Phase.DONE)
            return
        }
        if (!RoomPreferences.autoSubtitles(app)) return
        val ticket = SessionAdmission.beginWork("room-language") ?: return
        try {
            thread(name = "language") {
                try {
                    val language = suggestedLanguage(app, movie)
                    val battery = app.getSystemService(BatteryManager::class.java)
                    if (AutoSubtitles.shouldStart(true, made.declined(movie.toString()), SpeechModels(app).ready(language),
                            battery.isCharging, battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)) &&
                        RoomRuntime.host.value.running) make(app, movie, language)
                } finally { ticket.close() }
            }
        } catch (t: RuntimeException) { ticket.close(); throw t }
    }

    /** The file may name its language; otherwise the last one used is the best guess. */
    internal fun suggestedLanguage(context: Context, movie: Uri): SpeechLanguage =
        SpeechLanguage.of(SubtitleMaker(context).spokenLanguage(movie)) ?: RoomPreferences.speechLanguage(context)

    @Synchronized fun make(context: Context, movie: Uri, language: SpeechLanguage) {
        if (state.value.busy) return
        val ticket = SessionAdmission.beginWork("room-subtitles") ?: return
        val app = context.applicationContext
        val cancelled = AtomicBoolean()
        work = cancelled
        publish(emptyList())
        state.value = SubtitleState(phase = SubtitleState.Phase.LISTENING, language = language)
        try {
            thread(name = "subtitles") {
                try { listen(app, movie, language, cancelled) } finally { ticket.close() }
            }
        } catch (t: RuntimeException) { ticket.close(); throw t }
    }

    private fun listen(context: Context, movie: Uri, language: SpeechLanguage, cancelled: AtomicBoolean) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        fun change(edit: (SubtitleState) -> SubtitleState) = synchronized(this) {
            if (!cancelled.get()) state.value = edit(state.value)
        }
        var phase = SubtitleState.Phase.LISTENING
        fun progress(done: Float) {
            // Whole percents: more would only redraw the screen.
            if ((done * 100).toInt() != (state.value.progress * 100).toInt() || state.value.phase != phase) {
                change { it.copy(phase = phase, progress = done) }
            }
        }
        try {
            val models = SpeechModels(context)
            if (!models.ready(language)) {
                phase = SubtitleState.Phase.DOWNLOADING
                progress(0f)
                models.download(language, cancelled::get, ::progress)
                phase = SubtitleState.Phase.LISTENING
                progress(0f)
            }
            val words = mutableListOf<SpokenWord>()
            SubtitleMaker(context).listen(movie, models.folder(language), cancelled::get, ::progress) { heard ->
                if (heard.isNotEmpty()) {
                    words += heard
                    // The last one may still grow with the next words.
                    synchronized(this) { if (!cancelled.get()) publish(SpokenSubtitles.cues(words).dropLast(1)) }
                }
            }
            val cues = SpokenSubtitles.cues(words, onNative = { Log.i("SpeechPcm", "actual Rust subtitle segmentation used") })
            synchronized(this) {
                if (cancelled.get()) return
                publish(cues)
                val made = MadeSubtitles(context)
                if (cues.isEmpty()) {
                    made.decline(movie.toString())
                    state.value = state.value.copy(phase = SubtitleState.Phase.FAILED, problem = "Nobody seems to speak ${language.label} in this movie.")
                } else {
                    made.save(movie.toString(), SubtitleWire.encode(cues).toString())
                    state.value = state.value.copy(phase = SubtitleState.Phase.DONE, progress = 1f)
                }
            }
        } catch (_: InterruptedException) {
            // Cancelled: whoever did that has already updated the screen.
        } catch (error: Throwable) { // Also a missing or unsupported native library: the room itself must go on.
            Log.w(TAG, "Subtitles failed", error)
            change {
                it.copy(phase = SubtitleState.Phase.FAILED, problem =
                    if (phase == SubtitleState.Phase.DOWNLOADING) "The language could not be downloaded. Check your internet connection."
                    else error.message?.takeIf { error is IOException } ?: "The sound of this movie can't be read.")
            }
        }
    }

    private fun publish(cues: List<SubtitleCue>) {
        val known = state.value.cues
        if (cues.isNotEmpty() && cues.size == known.size) return
        state.value = state.value.copy(cues = cues)
        RoomRuntime.broadcast(SubtitleWire.encode(cues, from = if (cues.size > known.size) known.size else 0).toString())
    }

    /** Stops making them; what is ready stays for this room. */
    @Synchronized fun cancel() {
        work?.set(true)
        state.value = state.value.copy(phase = SubtitleState.Phase.IDLE, progress = 0f)
    }

    /** The host threw them away for everyone. */
    @Synchronized fun remove(context: Context, movie: Uri) {
        cancel()
        MadeSubtitles(context.applicationContext).decline(movie.toString())
        publish(emptyList())
    }

    @Synchronized fun clear() {
        work?.set(true)
        state.value = SubtitleState()
    }

    /** For a viewer who joins or returns. */
    fun wire(): String? = state.value.cues.takeIf { it.isNotEmpty() }?.let { SubtitleWire.encode(it).toString() }

    @Synchronized fun receive(message: JSONObject) {
        SubtitleWire.merge(state.value.cues, message)?.let { state.value = state.value.copy(cues = it) }
    }
}

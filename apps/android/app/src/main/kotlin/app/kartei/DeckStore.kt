// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kartei.core.Backend
import app.kartei.core.CollectionMethods
import app.kartei.core.DeckConfigMethods
import app.kartei.core.StatsMethods
import app.kartei.core.DecksMethods
import app.kartei.core.ImportExportMethods
import android.net.Uri
import app.kartei.core.ConfigMethods
import java.io.File
import java.time.LocalDate
import org.json.JSONObject
import app.kartei.core.configJson
import app.kartei.core.setConfigJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

data class DeckRow(val id: Long, val name: String, val depth: Int, val new: Int, val learning: Int, val due: Int, val filtered: Boolean = false)

/** The deck "Study now" opens: the first in the list that has something to study today (a parent counts its subdecks). */
fun List<DeckRow>.firstToStudy(): DeckRow? = firstOrNull { it.new + it.learning + it.due > 0 }

sealed interface Phase {
    data class Loading(val what: String) : Phase
    data object Ready : Phase
    data class Failed(val why: String) : Phase
}

private const val EXAM_KEY = "kartei.examDates"
private const val LANG_KEY = "kartei.deckLang"

/** Finding a deck's top-level ancestor in the flattened deck list (rows in tree order, children after their parent). */
object DeckRows {
    fun topLevel(rows: List<DeckRow>, deck: Long): Long? {
        val at = rows.indexOfFirst { it.id == deck }
        if (at < 0) return null
        return (at downTo 0).firstOrNull { rows[it].depth == 0 }?.let { rows[it].id }
    }
}

/**
 * The collection and what the screens show of it. One per process, owned by KarteiApp: Anki opens the collection
 * exclusively, so a second backend on the same file fails. All backend work runs on [scope] (Dispatchers.IO).
 * [openBackend] is the native backend on the device; tests pass a stand-in.
 */
class DeckStore(val app: Application, private val openBackend: () -> Backend = { Backend() }) {
    /** Lives as long as the process, like the store; never cancelled, so a save started on a screen that closes still finishes. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Settings writes in the order they were made (Pace, exam dates, languages, study settings). */
    val saves = SerialWork(scope)
    var phase by mutableStateOf<Phase>(Phase.Loading("Opening your collection")); private set
    var rows by mutableStateOf(listOf<DeckRow>()); private set
    var new by mutableStateOf(0); private set
    var learning by mutableStateOf(0); private set
    var due by mutableStateOf(0); private set
    var topLevelDecks by mutableStateOf(0); private set
    var ankiVersion by mutableStateOf(""); private set
    @Volatile var backend: Backend? = null; private set
    /** Kartei's study settings, kept in the collection config and read with it (also after a sync). */
    val prefs = StudyPrefs(saves)
    /** Exam dates per deck, kept in the collection's config under "kartei.examDates" as {"deckId": "yyyy-MM-dd"}. */
    var examDates by mutableStateOf(mapOf<Long, LocalDate>()); private set
    /** Card language per top-level deck, in the collection's config under "kartei.deckLang" as {"deckId": "de"}; no entry means automatic. */
    var deckLang by mutableStateOf(mapOf<Long, String>()); private set
    var importMessage by mutableStateOf<String?>(null); private set
    /** What the last collection export did, for Settings. */
    var exportMessage by mutableStateOf<String?>(null); private set
    val mediaFolder: File get() = File(app.filesDir, "collection/media")
    /** The hour Anki's day starts (4 by default) and today as Anki counts it; see AnkiDay. */
    var rolloverHour by mutableStateOf(4); private set
    val today: LocalDate get() = AnkiDay.today(rolloverHour = rolloverHour)

    /** Average answer time of the last 30 days, or 8 s until there are 50 answers. */
    var secondsPerCard by mutableStateOf(8.0); private set
    /** Days with at least one answer, as offsets from today (0 = today, -1 = yesterday), over the last five weeks. */
    var studiedDays by mutableStateOf(setOf<Int>()); private set
    /** Share of review cards remembered on the first try over the last 30 days; null until there are 20 such reviews. */
    var retention by mutableStateOf<Double?>(null); private set
    var retentionTarget by mutableStateOf(0.9); private set

    val cardsToday get() = new + learning + due
    val minutesToday get() = if (cardsToday == 0) 0 else maxOf(1, ((cardsToday * secondsPerCard + 30) / 60).toInt())

    /** Packages picked or opened before the collection was ready; imported once it is. */
    private val waiting = mutableListOf<Uri>()

    init { scope.launch { load() } }

    private fun tree(backend: Backend) = backend.call(
        DecksMethods.deckTree,
        anki.decks.DeckTreeRequest.newBuilder().setNow(System.currentTimeMillis() / 1000).build(),
        anki.decks.DeckTreeNode.parser(),
    )

    private val collectionDir get() = File(app.filesDir, "collection")

    private fun openCollection(backend: Backend) {
        val dir = collectionDir
        backend.run(
            CollectionMethods.openCollection,
            anki.collection.OpenCollectionRequest.newBuilder()
                .setCollectionPath(File(dir, "collection.anki2").path)
                .setMediaFolderPath(File(dir, "media").path)
                .setMediaDbPath(File(dir, "media.db").path).build(),
        )
    }

    private fun load() {
        var opened: Backend? = null
        try {
            phase = Phase.Loading("Opening your collection")
            collectionDir.mkdirs()
            File(collectionDir, "media").mkdirs()
            // The backend writes temporary files (imports, exports, sync) to $TMPDIR. Android sets it for apps only from
            // version 13 on; before that Rust falls back to /data/local/tmp, which an app may not write to.
            runCatching { android.system.Os.setenv("TMPDIR", app.cacheDir.absolutePath, true) }
            val backend = openBackend().also { opened = it }
            runCatching { ankiVersion = Backend.ankiVersion }
            openCollection(backend)
            this.backend = backend
            // First run starts empty: onboarding asks which course decks to bring in (Courses.kt).
            show(tree(backend))
            loadConfig(backend)
            phase = Phase.Ready
        } catch (e: Throwable) {
            // Nothing half-open stays behind: the next try (retry) starts from a fresh backend.
            backend = null
            opened?.let { b -> runCatching { b.close() } }
            phase = Phase.Failed(e.message ?: e.toString())
            val dropped = synchronized(waiting) { waiting.isNotEmpty().also { waiting.clear() } }
            if (dropped) importMessage = "Could not import: the collection didn't open."
            return
        }
        val queued = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
        queued.forEach { importPackage(it) }
    }

    /** Try opening the collection again after it failed. */
    fun retry() {
        if (phase !is Phase.Failed) return
        phase = Phase.Loading("Opening your collection")
        scope.launch { load() }
    }

    /** Everything Kartei keeps in the collection's config; read after opening and after each sync. */
    private fun loadConfig(backend: Backend) {
        examDates = readExams(backend)
        deckLang = readLangs(backend)
        prefs.load(backend)
    }

    /** After a sync: counts, and the settings another device may have changed. */
    fun afterSync() {
        val backend = backend ?: return
        scope.launch { runCatching { show(tree(backend)); loadConfig(backend) } }
    }

    private fun readExams(backend: Backend): Map<Long, LocalDate> {
        val obj = backend.configJson(EXAM_KEY)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        return obj.keys().asSequence().mapNotNull { k ->
            val id = k.toLongOrNull(); val day = runCatching { LocalDate.parse(obj.getString(k)) }.getOrNull()
            if (id != null && day != null) id to day else null
        }.toMap()
    }

    private fun readLangs(backend: Backend): Map<Long, String> {
        val obj = backend.configJson(LANG_KEY)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        return obj.keys().asSequence().mapNotNull { k ->
            val id = k.toLongOrNull(); val lang = obj.optString(k)
            if (id != null && lang.isNotEmpty()) id to lang else null
        }.toMap()
    }

    /** The card language of [deck]: that of its top-level ancestor, or null when none is set. */
    fun langFor(deck: Long): String? = deckLang[DeckRows.topLevel(rows, deck) ?: deck]

    /** Set or clear (null: automatic) the card language of a top-level deck. */
    fun setLang(lang: String?, deck: Long) = setLangs(mapOf(deck to lang))

    /**
     * Read-modify-write on the collection's current value, not on what this screen last saw: a sync may have brought
     * entries for other decks in the meantime, and writing the old map back would delete them.
     */
    private fun setLangs(changes: Map<Long, String?>) {
        val backend = backend ?: return
        if (changes.isEmpty()) return
        deckLang = deckLang.toMutableMap().apply { changes.forEach { (deck, lang) -> if (lang == null) remove(deck) else put(deck, lang) } }
        saves.submit {
            try {
                val langs = readLangs(backend).toMutableMap().apply { changes.forEach { (deck, lang) -> if (lang == null) remove(deck) else put(deck, lang) } }
                backend.setConfigJson(LANG_KEY, JSONObject().apply { langs.forEach { (k, v) -> put(k.toString(), v) } }.toString())
                deckLang = langs
            } catch (e: Throwable) {
                importMessage = "Could not save the card language: ${e.message ?: e}"
                deckLang = runCatching { readLangs(backend) }.getOrDefault(deckLang)
            }
        }
    }

    /** Set or clear (null) the exam date of a deck; read-modify-write like [setLangs]. */
    fun setExam(date: LocalDate?, deck: Long) {
        val backend = backend ?: return
        examDates = examDates.toMutableMap().apply { if (date == null) remove(deck) else put(deck, date) }
        saves.submit {
            try {
                val dates = readExams(backend).toMutableMap().apply { if (date == null) remove(deck) else put(deck, date) }
                backend.setConfigJson(EXAM_KEY, JSONObject().apply { dates.forEach { (k, v) -> put(k.toString(), v.toString()) } }.toString())
                examDates = dates
            } catch (e: Throwable) {
                importMessage = "Could not save the exam date: ${e.message ?: e}"
                examDates = runCatching { readExams(backend) }.getOrDefault(emptyMap())
            }
        }
    }

    /** Bring in course decks from the assets (onboarding's picker or Home's Add cards), then [done] on the main thread. */
    fun importCourses(courses: List<Course>, done: (Int) -> Unit = {}) {
        val backend = backend ?: return done(0)
        if (courses.isEmpty()) return done(0)
        val ctx = app
        importMessage = "Importing " + (if (courses.size == 1) courses[0].title else "${courses.size} courses")
        scope.launch {
            val added = try {
                CourseCatalogue.importCourses(ctx, backend, courses) { i, n -> if (n > 1) importMessage = "Importing deck $i of $n" }
                    .also { importMessage = "Added $it notes." }
            } catch (e: Throwable) {
                importMessage = "Could not import: ${e.message ?: e}"; 0
            }
            runCatching {
                val root = tree(backend)
                show(root)
                // A course knows its language; a choice already made for that deck is kept.
                setLangs(courses.mapNotNull { c -> root.childrenList.firstOrNull { it.name == c.root }?.deckId?.takeIf { it !in deckLang }?.let { it to c.lang } }.toMap())
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) { done(added) }
        }
    }

    /** Delete a deck with its subdecks and cards (Anki's RemoveDecks), then show what went. */
    fun deleteDeck(row: DeckRow) {
        val backend = backend ?: return
        scope.launch {
            importMessage = try {
                val n = backend.call(DecksMethods.removeDecks, anki.decks.DeckIds.newBuilder().addDids(row.id).build(),
                    anki.collection.OpChangesWithCount.parser()).count
                "Deleted ${row.name} and $n cards."
            } catch (e: Throwable) {
                "Could not delete ${row.name}: ${e.message ?: e}"
            }
            runCatching { show(tree(backend)) }
        }
    }

    /** Import a deck package. Picked or opened before the collection is ready, it waits and is imported once it is. */
    fun importPackage(uri: Uri) {
        val backend = backend ?: run {
            if (phase is Phase.Failed) { importMessage = "Could not import: the collection isn't open."; return }
            synchronized(waiting) { waiting += uri }
            importMessage = "Importing deck once your collection is open"
            // The collection may have become ready between the check and the queueing.
            if (this.backend != null) synchronized(waiting) { waiting.toList().also { waiting.clear() } }.forEach { importPackage(it) }
            return
        }
        val ctx = app
        importMessage = "Importing deck"
        scope.launch {
            val local = File(ctx.cacheDir, "import-${System.currentTimeMillis()}.apkg")
            try {
                ctx.contentResolver.openInputStream(uri)!!.use { input -> local.outputStream().use { input.copyTo(it) } }
                val result = backend.call(
                    ImportExportMethods.importAnkiPackage,
                    anki.import_export.ImportAnkiPackageRequest.newBuilder().setPackagePath(local.path)
                        .setOptions(anki.import_export.ImportAnkiPackageOptions.newBuilder().setMergeNotetypes(true).setWithScheduling(true)).build(),
                    anki.import_export.ImportResponse.parser(),
                )
                val updated = result.log.updatedCount
                importMessage = "Added ${result.log.newCount} notes" + (if (updated > 0) ", updated $updated" else "") + "."
                show(tree(backend))
            } catch (e: Throwable) {
                importMessage = "Could not import: ${e.message ?: e}"
            } finally {
                local.delete()
            }
        }
    }

    /**
     * Save the whole collection with its media as a .colpkg (Anki's backup format, which Anki and AnkiDroid open)
     * to [uri], a document the person created with the system file picker. Anki closes the collection to write
     * the package, so it is opened again afterwards.
     */
    fun exportCollection(uri: Uri) {
        val backend = backend ?: run { exportMessage = "Your collection isn't open yet. Try again in a moment."; return }
        exportMessage = "Saving your collection"
        scope.launch {
            val local = File(app.cacheDir, "export-${System.currentTimeMillis()}.colpkg")
            try {
                try {
                    backend.run(ImportExportMethods.exportCollectionPackage, anki.import_export.ExportCollectionPackageRequest.newBuilder()
                        .setOutPath(local.path).setIncludeMedia(true).setLegacy(false).build())
                } finally {
                    reopen(backend)
                }
                val out = app.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("the chosen file can't be written")
                out.use { o -> local.inputStream().use { it.copyTo(o) } }
                exportMessage = "Saved your collection (${android.text.format.Formatter.formatShortFileSize(app, local.length())})."
            } catch (e: Throwable) {
                exportMessage = "Could not save the collection: ${e.message ?: e}"
            } finally {
                local.delete()
            }
        }
    }

    /**
     * Open the collection again after an export. Anki's export takes the collection out of the backend before
     * writing, so it is closed whether the export worked or not. If opening fails, Home says so and offers a retry.
     */
    private fun reopen(backend: Backend) {
        try {
            openCollection(backend)
            show(tree(backend))
        } catch (e: Throwable) {
            this.backend = null
            runCatching { backend.close() }
            phase = Phase.Failed(e.message ?: e.toString())
        }
    }

    /** Read the deck tree again, after a study session changed the counts. */
    fun refresh() {
        val backend = backend ?: return
        scope.launch { runCatching { show(tree(backend)) } }
    }

    /** Review history from Anki's stats service: which days had answers, average answer time, true retention. */
    private fun history(backend: Backend) {
        val g = runCatching {
            backend.call(StatsMethods.graphs, anki.stats.GraphsRequest.newBuilder().setSearch("").setDays(35).build(), anki.stats.GraphsResponse.parser())
        }.getOrNull() ?: return
        val days = mutableSetOf<Int>()
        var answers = 0; var millis = 0L
        for ((day, c) in g.reviews.countMap) {
            val n = c.learn + c.relearn + c.young + c.mature + c.filtered
            if (n > 0 && day > -35) days += day
            if (day > -30) answers += n
        }
        for ((day, t) in g.reviews.timeMap) if (day > -30) millis += (t.learn + t.relearn + t.young + t.mature + t.filtered).toLong()
        studiedDays = days
        if (answers >= 50) secondsPerCard = (millis.toDouble() / answers / 1000).coerceIn(2.0, 60.0)
        val m = g.trueRetention.month
        val passed = m.youngPassed + m.maturePassed
        val total = passed + m.youngFailed + m.matureFailed
        retention = if (total >= 20) passed.toDouble() / total else null
        runCatching {
            backend.call(DeckConfigMethods.getDeckConfig, anki.deck_config.DeckConfigId.newBuilder().setDcid(1).build(), anki.deck_config.DeckConfig.parser())
        }.getOrNull()?.config?.desiredRetention?.takeIf { it > 0 }?.let { retentionTarget = it.toDouble() }
    }

    private fun show(root: anki.decks.DeckTreeNode) {
        backend?.let { b ->
            history(b)
            runCatching { b.timing().nextDayAt }.getOrNull()?.takeIf { it > 0 }?.let { rolloverHour = AnkiDay.rolloverHour(it) }
        }
        run {
            val out = mutableListOf<DeckRow>()
            fun walk(n: anki.decks.DeckTreeNode, depth: Int) {
                // Like Anki, leave out an empty top-level deck (the unused "Default").
                if (depth == 0 && n.totalIncludingChildren == 0) return
                out += DeckRow(n.deckId, n.name, depth, n.newCount, n.learnCount, n.reviewCount, n.filtered)
                n.childrenList.forEach { walk(it, depth + 1) }
            }
            root.childrenList.forEach { walk(it, 0) }
            val top = root.childrenList.filter { it.totalIncludingChildren > 0 }
            rows = out
            topLevelDecks = top.size
            new = top.sumOf { it.newCount }
            learning = top.sumOf { it.learnCount }
            due = top.sumOf { it.reviewCount }
        }
    }
}

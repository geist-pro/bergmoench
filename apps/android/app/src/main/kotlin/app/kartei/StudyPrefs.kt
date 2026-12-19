// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kartei.core.Backend
import app.kartei.core.configJson
import app.kartei.core.setConfigJson

/**
 * Kartei's own study settings, stored in the collection config. Defaults follow docs/science-defaults.md:
 * Simple (Forgot / Got it) for new users, since two and four buttons are equally accurate for FSRS.
 * Changes show at once and are written through [saves], off the main thread: a write can wait behind a sync or an
 * import that holds the collection, and the main thread must not wait with it.
 */
class StudyPrefs(private val saves: SerialWork) {
    enum class Detail { Simple, Full }

    var detail by mutableStateOf(Detail.Simple); private set
    var onboarded by mutableStateOf(true); private set
    var loaded by mutableStateOf(false); private set
    /** Set when a change could not be saved. */
    var error by mutableStateOf<String?>(null); private set
    @Volatile private var backend: Backend? = null

    /** Read the settings from the collection. Blocks: DeckStore calls it off the main thread, after opening and after a sync. */
    fun load(backend: Backend) {
        // As on Apple (Config.swift): on the first read, a collection that already has cards (it arrived by sync,
        // or was used before onboarding existed) counts as onboarded, or onboarding's start defaults would
        // overwrite its deck options and sync them out. Later reads (after a sync) never send someone who has
        // finished onboarding back into it, even when a full download replaced the config.
        val first = this.backend !== backend
        val known = loaded && onboarded
        this.backend = backend
        detail = if (backend.configJson(DETAIL_KEY)?.trim('"') == "full") Detail.Full else Detail.Simple
        var done = backend.configJson(ONBOARDED_KEY)?.let { it == "true" }
        if (done == null && (if (first) backend.hasCards() else known)) {
            done = true
            runCatching { markOnboarded(backend) }  // only saves the inference; the next read infers the same again
        }
        onboarded = done ?: false
        loaded = true
    }

    fun updateDetail(d: Detail) { detail = d; write(DETAIL_KEY, if (d == Detail.Full) "\"full\"" else "\"simple\"") }
    fun finishOnboarding() { onboarded = true; write(ONBOARDED_KEY, "true") }

    private fun write(key: String, json: String) {
        val backend = backend ?: return
        saves.submit {
            runCatching { backend.setConfigJson(key, json) }
                .onSuccess { error = null }
                .onFailure { error = "Could not save this setting: ${it.message ?: it}" }
        }
    }

    companion object {
        /** Record that this collection needs no onboarding. It also keeps its scheduler: no one-time FSRS switch. */
        fun markOnboarded(backend: Backend) {
            backend.setConfigJson(ONBOARDED_KEY, "true")
            if (backend.configJson(FirstRunDefaults.FSRS_KEY) == null) backend.setConfigJson(FirstRunDefaults.FSRS_KEY, "true")
        }

        const val DETAIL_KEY = "kartei.detail"
        const val ONBOARDED_KEY = "kartei.onboarded"
    }
}

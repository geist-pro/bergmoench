// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import android.app.Application

/**
 * Owns the one DeckStore, and with it the one backend, of the process. Anki opens the collection exclusively, so a
 * backend that belonged to an activity broke as soon as a second activity existed, and was never closed.
 * The store lives as long as the process does; the system closing the process closes the collection file.
 */
class KarteiApp : Application() {
    val store: DeckStore by lazy { DeckStore(this) }
}

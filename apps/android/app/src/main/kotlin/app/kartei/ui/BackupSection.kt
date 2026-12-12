// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.kartei.DeckStore
import app.kartei.Phase
import java.time.LocalDate

/**
 * Settings › Backup: the whole collection with its media as a .colpkg, saved wherever the person picks (Files,
 * a cloud drive, a USB stick). Android's own backup is off for Bergmönch, so this is the way to take the cards along;
 * Anki and AnkiDroid open the file.
 */
@Composable
fun BackupSection(store: DeckStore) {
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) store.exportCollection(uri)
    }
    Column {
        KSectionHead("Backup")
        KCaption("Save all your decks, review history and media as one file. Anki and AnkiDroid can open it.",
            Modifier.padding(bottom = 10.dp))
        KButton("Export collection", primary = false, enabled = store.phase == Phase.Ready) {
            save.launch("Bergmönch ${LocalDate.now()}.colpkg")
        }
        store.exportMessage?.let { KCaption(it, Modifier.padding(top = 8.dp)) }
    }
}

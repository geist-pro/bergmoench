// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.kartei.core.CollectionMethods
import app.kartei.core.ConfigMethods
import app.kartei.core.ImportExportMethods
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeckStoreTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun ready(fake: FakeAnki) = DeckStore(app) { fake.backend() }.also { s -> eventually { s.phase == Phase.Ready } }

    @Test fun examDatesLanguagesAndStudySettingsAreReadAgainAfterSync() {
        val fake = FakeAnki()
        fake.config["kartei.examDates"] = """{"1":"2027-02-01"}"""
        val s = ready(fake)
        assertEquals(mapOf(1L to LocalDate.parse("2027-02-01")), s.examDates)
        // what a sync brought in from another device
        fake.config["kartei.examDates"] = """{"1":"2027-02-01","2":"2027-03-01"}"""
        fake.config["kartei.deckLang"] = """{"2":"de"}"""
        fake.config[StudyPrefs.DETAIL_KEY] = "\"full\""
        s.afterSync()
        eventually { s.examDates.size == 2 && s.deckLang[2L] == "de" && s.prefs.detail == StudyPrefs.Detail.Full }
    }

    @Test fun settingAnExamKeepsDatesWrittenElsewhere() {
        val fake = FakeAnki()
        fake.config["kartei.examDates"] = """{"1":"2027-02-01"}"""
        val s = ready(fake)
        // arrived by sync and not reloaded yet: must survive this write
        fake.config["kartei.examDates"] = """{"1":"2027-02-01","2":"2027-03-01"}"""
        s.setExam(LocalDate.parse("2027-04-01"), 3)
        eventually { JSONObject(fake.config["kartei.examDates"]!!).length() == 3 }
        eventually { s.examDates.keys == setOf(1L, 2L, 3L) }
    }

    @Test fun aFailedExamWriteIsShown() {
        val fake = FakeAnki()
        val s = ready(fake)
        fake.fail(ConfigMethods.setConfigJsonNoUndo, "database is locked")
        s.setExam(LocalDate.parse("2027-04-01"), 3)
        eventually { s.importMessage?.contains("exam date") == true }
        eventually { s.examDates.isEmpty() }
    }

    @Test fun aPackagePickedBeforeTheCollectionIsOpenIsImportedOnceItIs() {
        val gate = CountDownLatch(1)
        val fake = FakeAnki()
        val s = DeckStore(app) { gate.await(); fake.backend() }
        val file = File(app.cacheDir, "deck.apkg").apply { writeText("apkg") }
        s.importPackage(Uri.fromFile(file))
        gate.countDown()
        eventually { fake.count(ImportExportMethods.importAnkiPackage) == 1 }
    }

    @Test fun aFailedOpenClosesTheBackendAndCanBeRetried() {
        val fake = FakeAnki()
        var first = true
        fake.on(CollectionMethods.openCollection) {
            if (first) { first = false; throw IllegalStateException("database is locked") }
            anki.generic.Empty.getDefaultInstance()
        }
        val s = DeckStore(app) { fake.backend() }
        eventually { s.phase is Phase.Failed }
        assertEquals("the half-open backend must be closed", 1, fake.closed)
        assertNull(s.backend)
        s.retry()
        eventually { s.phase == Phase.Ready }
    }

    @Test fun exportWritesAColpkgAndReopensTheCollection() {
        val fake = FakeAnki()
        fake.on(ImportExportMethods.exportCollectionPackage) { input ->
            val r = anki.import_export.ExportCollectionPackageRequest.parseFrom(input)
            assertTrue("media belongs in a backup", r.includeMedia)
            File(r.outPath).writeText("colpkg")
            anki.generic.Empty.getDefaultInstance()
        }
        val s = ready(fake)
        val target = File(app.cacheDir, "backup.colpkg").apply { delete() }
        s.exportCollection(Uri.fromFile(target))
        eventually { target.exists() && target.readText() == "colpkg" }
        // Anki closes the collection to write the package; Bergmönch must open it again.
        eventually { fake.count(CollectionMethods.openCollection) == 2 && s.phase == Phase.Ready }
        eventually { s.exportMessage?.startsWith("Saved") == true }
    }

    @Test fun studySettingsAreWrittenOffTheCallingThread() {
        val fake = FakeAnki()
        val s = ready(fake)
        s.prefs.updateDetail(StudyPrefs.Detail.Full)
        assertEquals(StudyPrefs.Detail.Full, s.prefs.detail)
        eventually { fake.config[StudyPrefs.DETAIL_KEY] == "\"full\"" }
        assertNotSame(Thread.currentThread(), fake.callsOf(ConfigMethods.setConfigJsonNoUndo).last().thread)
        s.prefs.finishOnboarding()
        eventually { fake.config[StudyPrefs.ONBOARDED_KEY] == "true" }
        assertNotSame(Thread.currentThread(), fake.callsOf(ConfigMethods.setConfigJsonNoUndo).last().thread)
    }
}

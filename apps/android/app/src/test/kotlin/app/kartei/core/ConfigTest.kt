// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei.core

import app.kartei.FakeAnki
import app.kartei.FirstRunDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigTest {
    @Test fun aFailedConfigWriteIsReported() {
        val fake = FakeAnki()
        fake.fail(ConfigMethods.setConfigJsonNoUndo, "database is locked")
        assertTrue(runCatching { fake.backend().setConfigJson("kartei.detail", "\"full\"") }.isFailure)
    }

    @Test fun fsrsIsNotMarkedDoneWhenSwitchingItOnFailed() {
        val fake = FakeAnki()
        fake.fail(DeckConfigMethods.updateDeckConfigs, "database is locked")
        runCatching { FirstRunDefaults.enableFsrsOnce(fake.backend()) }
        assertNull("a failed attempt must be retried next start", fake.config[FirstRunDefaults.FSRS_KEY])
    }

    @Test fun fsrsIsMarkedDoneOnceItIsOn() {
        val fake = FakeAnki()
        FirstRunDefaults.enableFsrsOnce(fake.backend())
        assertEquals("true", fake.config[FirstRunDefaults.FSRS_KEY])
        assertEquals(1, fake.count(DeckConfigMethods.updateDeckConfigs))
    }
}

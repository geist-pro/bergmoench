// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html
package app.kartei.ui

import app.kartei.CardAudioPlayer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CardLinksTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun onlyOurOwnOriginIsServed() {
        assertEquals(CardLinks.Request.Ours, CardLinks.request("https://kartei.invalid/media/fig.png"))
        assertEquals(CardLinks.Request.Ours, CardLinks.request("https://kartei.invalid/app/kartei-card.js"))
        // inline images in a deck's HTML keep working
        assertEquals(CardLinks.Request.Inline, CardLinks.request("data:image/png;base64,iVBORw0KGgo="))
        // a card must not phone home or reach the device's files
        for (url in listOf("https://tracker.example/pixel.gif", "http://kartei.invalid/media/a.png", "http://192.168.1.1/",
                "file:///data/data/pro.geist.bergmoench/files/collection/collection.anki2", "content://media/external/images/1", "ftp://x/y"))
            assertEquals(url, CardLinks.Request.Blocked, CardLinks.request(url))
    }

    @Test fun ourResponsesAreNotReadableByOtherOrigins() {
        assertFalse(CardLinks.headers.keys.any { it.equals("Access-Control-Allow-Origin", ignoreCase = true) })
    }

    @Test fun linksOpenOutsideTheCardOrNotAtAll() {
        assertEquals(CardLinks.Navigation.External, CardLinks.navigation("https://en.wikipedia.org/wiki/Spaced_repetition"))
        assertEquals(CardLinks.Navigation.External, CardLinks.navigation("http://example.org/"))
        for (url in listOf("https://kartei.invalid/media/x.html", "javascript:alert(1)", "intent://scan/#Intent;scheme=zxing;end",
                "file:///sdcard/x", "content://x/y", "market://details?id=x"))
            assertEquals(url, CardLinks.Navigation.Blocked, CardLinks.navigation(url))
    }

    @Test fun soundTagsStayInsideTheMediaFolder() {
        val media = File(tmp.root, "media").apply { mkdirs() }
        File(tmp.root, "collection.anki2").writeText("private")
        File(media, "word.mp3").writeText("mp3")
        assertEquals(File(media, "word.mp3"), CardAudioPlayer.soundFile("word.mp3", media))
        assertNull(CardAudioPlayer.soundFile("../collection.anki2", media))
        assertNull(CardAudioPlayer.soundFile("missing.mp3", media))
    }
}

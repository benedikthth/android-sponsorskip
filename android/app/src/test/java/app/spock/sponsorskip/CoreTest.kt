package app.spock.sponsorskip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    private val html = javaClass.getResource("/search_fixture.txt")!!.readText()

    @Test fun parsesRealSearchPage() {
        val c = Core.parseSearch(html)
        assertEquals(2, c.size)
        val first = c.first()
        assertEquals("EA68LdZFr7w", first.id)
        assertEquals("8 PC Upgrades That Are Still Cheap", first.title)
        assertEquals("Linus Tech Tips", first.channel)
        assertEquals(17 * 60 + 22, first.seconds)
    }

    @Test fun picksOnlyOnTitleAndLength() {
        val c = Core.parseSearch(html)
        assertEquals("EA68LdZFr7w", Core.pick(c, "8 PC Upgrades That Are Still Cheap", "Linus Tech Tips", 1042)?.id)
        // Length is off by a minute: probably another upload. Do nothing.
        assertNull(Core.pick(c, "8 PC Upgrades That Are Still Cheap", "Linus Tech Tips", 1100))
        assertNull(Core.pick(c, "A video that is not there", "Linus Tech Tips", 1042))
    }

    @Test fun hashPrefixIsFourHex() {
        val h = Core.hashPrefix("EA68LdZFr7w")
        assertEquals(4, h.length)
        assertTrue(h.all { it in "0123456789abcdef" })
    }

    @Test fun segmentsFilterByVideoAndCategory() {
        val body = """[
          {"videoID":"other","segments":[{"category":"sponsor","actionType":"skip","segment":[1,20],"UUID":"x"}]},
          {"videoID":"EA68LdZFr7w","segments":[
            {"category":"selfpromo","actionType":"skip","segment":[107.5,130.6],"UUID":"b"},
            {"category":"sponsor","actionType":"skip","segment":[71.9,98.4],"UUID":"a"},
            {"category":"outro","actionType":"skip","segment":[1000,1040],"UUID":"c"},
            {"category":"sponsor","actionType":"mute","segment":[200,230],"UUID":"d"}]}
        ]"""
        val s = Core.parseSegments(body, "EA68LdZFr7w")
        assertEquals(listOf("a", "b"), s.map { it.uuid })
    }

    private val segs = listOf(Segment("a", "sponsor", 72.0, 98.0), Segment("b", "selfpromo", 107.0, 130.0))

    @Test fun decisions() {
        assertEquals(Action.WaitMs(22_000), Core.next(segs, 50.0, 1f, emptySet()))
        assertEquals(Action.WaitMs(11_000), Core.next(segs, 50.0, 2f, emptySet()))
        assertEquals(Action.Skip(segs[0]), Core.next(segs, 80.0, 1f, emptySet()))
        // Already skipped once, so a rewind into it plays; wait for the next one.
        assertEquals(Action.WaitMs(27_000), Core.next(segs, 80.0, 1f, setOf("a")))
        assertEquals(Action.Idle, Core.next(segs, 131.0, 1f, emptySet()))
        // At the very end of a segment there is nothing to gain.
        assertEquals(Action.WaitMs(9_400), Core.next(segs, 97.6, 1f, emptySet()))
    }

    @Test fun downloadTitleKeepsOnlyExactTitles() {
        val c = Core.parseSearch(html)
        assertEquals(listOf("EA68LdZFr7w"), Core.sameTitle(c, "8 pc upgrades that are still cheap").map { it.id })
        assertTrue(Core.sameTitle(c, "8 PC Upgrades").isEmpty())
    }

    @Test fun savedRoundTripAndOfflinePick() {
        val v = Candidate("EA68LdZFr7w", "8 PC Upgrades That Are Still Cheap", "Linus Tech Tips", 1042)
        val other = Candidate("zzzzzzzzzzz", "8 PC Upgrades That Are Still Cheap", "Someone", 600)
        val saved = listOf(Saved(v, segs, 5), Saved(other, emptyList(), 5))
        val back = Core.decodeSaved(Core.encodeSaved(saved))
        assertEquals(saved, back)
        // Offline, the length chooses between two uploads with the same title.
        assertEquals(segs, Core.pickSaved(back, v.title, "Linus Tech Tips", 1041)?.segments)
        assertEquals("zzzzzzzzzzz", Core.pickSaved(back, v.title, "", 601)?.video?.id)
        assertNull(Core.pickSaved(back, v.title, "", 800))
    }

    @Test fun mergeReplacesAndCaps() {
        val a = Saved(Candidate("a", "A", "", 1), emptyList(), 1)
        val b = Saved(Candidate("b", "B", "", 1), emptyList(), 1)
        val a2 = a.copy(at = 2)
        assertEquals(listOf(a2, b), Core.merge(listOf(a, b), listOf(a2)))
        assertEquals(listOf(a2), Core.merge(listOf(a, b), listOf(a2), max = 1))
    }
}

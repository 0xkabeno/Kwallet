package app.kwallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.99.55 (audit W4): native PIN retry counter */
class KwPinTriesTest {
    private val B = 7

    @Test fun fiveFreeTriesThenDoublingDelay() {
        var s = KwPinTries.ok(B); var now = 1_000_000L
        repeat(4) { val (go, s2) = KwPinTries.begin(s, now, B); assertTrue(go); s = s2; assertEquals(0L, KwPinTries.wait(s, now, B)) }
        val (go5, s5) = KwPinTries.begin(s, now, B); assertTrue("5th try is checked", go5); s = s5
        assertEquals(30_000L, KwPinTries.wait(s, now, B))
        val (refused, s6) = KwPinTries.begin(s, now + 10_000, B); assertFalse("no try while waiting", refused); assertEquals(5, s6.n)
        now += 30_001
        val (go6, s7) = KwPinTries.begin(s6, now, B); assertTrue(go6); assertEquals(60_000L, KwPinTries.wait(s7, now, B))
        assertEquals(30_000L * 32, KwPinTries.delayFor(20))
    }

    @Test fun countedBeforeTheCheck() {
        val (go, s) = KwPinTries.begin(KwPinTries.ok(B), 5_000L, B)
        assertTrue(go); assertEquals("the try is in the state that is committed before the PIN is checked", 1, s.n)
    }

    @Test fun wallClockDoesNotMatterOnlyUptime() {
        var s = KwPinTries.ok(B); repeat(5) { s = KwPinTries.begin(s, 100_000L, B).second }
        assertTrue(KwPinTries.wait(s, 100_000L + 29_000, B) > 0)
    }

    @Test fun rebootRestartsThePendingDelay() {
        var s = KwPinTries.ok(B); repeat(5) { s = KwPinTries.begin(s, 500_000L, B).second }
        // after a reboot the uptime clock starts again near 0 and the boot count changes
        assertEquals(30_000L, KwPinTries.wait(s, 2_000L, B + 1))
        // even long after the reboot (uptime past the old deadline) the delay restarts in full on the new boot
        assertEquals(30_000L, KwPinTries.wait(s, 900_000L, B + 1))
        // no boot count on this phone: the clock going back still counts as a reboot
        val s2 = KwPinTries.St(s.n, s.until, s.seen, -1)
        assertEquals(30_000L, KwPinTries.wait(s2, 1_000L, -1))
    }

    @Test fun onlyAGoodPinResets() {
        var s = KwPinTries.ok(B); repeat(6) { s = KwPinTries.begin(s, 1_000_000L + it * 10_000_000L, B).second }
        assertTrue(s.n == 6)
        val r = KwPinTries.ok(B); assertEquals(0, r.n); assertEquals(0L, KwPinTries.wait(r, 5L, B))
    }
}

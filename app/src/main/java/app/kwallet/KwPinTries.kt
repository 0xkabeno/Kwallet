package app.kwallet

import android.content.Context
import android.os.SystemClock

/**
 * v3.99.55 (audit W4): the PIN retry counter and its delay live here, natively, instead of in the page's localStorage.
 *  - every try is counted and written with commit() BEFORE the PIN is checked, so killing the app mid-check still counts it;
 *  - the delay is timed with SystemClock.elapsedRealtime() (changing the phone's clock does not shorten it);
 *  - after a reboot (the uptime clock went back) a pending delay starts again from the full length;
 *  - only a correct PIN resets it.
 * Same numbers as before: 5 free tries, then 30 s doubling up to 16 min.
 */
object KwPinTries {
    const val FREE = 5

    /** pure state machine, unit tested (KwPinTriesTest). now = elapsedRealtime in ms, boot = the phone's boot count (or -1) */
    data class St(val n: Int, val until: Long, val seen: Long, val boot: Int)

    fun delayFor(n: Int): Long = if (n < FREE) 0L else 30_000L * (1L shl minOf(n - FREE, 5))

    /** state as of now. Another boot (boot count changed, or the uptime clock went back) restarts a pending delay in full */
    fun at(s: St, now: Long, boot: Int): St {
        val rebooted = (boot >= 0 && s.boot >= 0 && boot != s.boot) || now < s.seen
        if (!rebooted) return St(s.n, s.until, now, if (boot >= 0) boot else s.boot)
        return St(s.n, if (s.n >= FREE) now + delayFor(s.n) else 0L, now, boot)
    }

    fun wait(s: St, now: Long, boot: Int): Long { val a = at(s, now, boot); return maxOf(0L, a.until - now) }

    /** a try starts: refused (state unchanged but brought up to date) while waiting, else counted */
    fun begin(s: St, now: Long, boot: Int): Pair<Boolean, St> {
        val a = at(s, now, boot)
        if (a.until - now > 0) return false to a
        val n = a.n + 1
        return true to St(n, if (n >= FREE) now + delayFor(n) else 0L, now, a.boot)
    }

    fun ok(boot: Int): St = St(0, 0L, 0L, boot)

    // ------------------------------------------------------------------ storage (SharedPreferences, commit)

    private const val P = "kw_pin_tries"

    private fun bootCount(ctx: Context): Int = try {
        android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT)
    } catch (_: Exception) { -1 }

    private fun load(ctx: Context): St {
        val sp = ctx.getSharedPreferences(P, Context.MODE_PRIVATE)
        return St(sp.getInt("n", 0), sp.getLong("until", 0L), sp.getLong("seen", 0L), sp.getInt("boot", -1))
    }

    private fun save(ctx: Context, s: St): Boolean =
        ctx.getSharedPreferences(P, Context.MODE_PRIVATE).edit().putInt("n", s.n).putLong("until", s.until).putLong("seen", s.seen).putInt("boot", s.boot).commit()

    @Synchronized fun gateJson(ctx: Context): String {
        val now = SystemClock.elapsedRealtime(); val s = load(ctx); val a = at(s, now, bootCount(ctx))
        if (a.until != s.until || a.boot != s.boot || a.n != s.n) save(ctx, a)
        return "{\"n\":${a.n},\"wait\":${maxOf(0L, a.until - now)}}"
    }

    /** true = the try is counted (committed) and the PIN may be checked now */
    @Synchronized fun begin(ctx: Context): Boolean {
        val (go, s) = begin(load(ctx), SystemClock.elapsedRealtime(), bootCount(ctx))
        return save(ctx, s) && go
    }

    @Synchronized fun reset(ctx: Context): Boolean = save(ctx, ok(bootCount(ctx)))
}

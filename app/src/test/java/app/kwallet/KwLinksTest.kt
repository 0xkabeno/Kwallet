package app.kwallet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v3.99.55 (audit W3): links leaving Kwallet */
class KwLinksTest {
    @Test fun explorersOverHttpsOnly() {
        assertTrue(KwLinks.allowed("https", "etherscan.io"))
        assertTrue(KwLinks.allowed("https", "Solscan.io"))
        assertTrue(KwLinks.allowed("https", "github.com"))
        assertFalse(KwLinks.allowed("http", "etherscan.io"))
        assertFalse(KwLinks.allowed("intent", "etherscan.io"))
        assertFalse(KwLinks.allowed("javascript", null))
        assertFalse(KwLinks.allowed("https", "evil.example"))
        assertFalse("no lookalike subdomains", KwLinks.allowed("https", "etherscan.io.evil.example"))
        assertFalse("no other subdomains", KwLinks.allowed("https", "api.etherscan.io"))
        assertFalse("no credentials in the URL", KwLinks.allowed("https", "etherscan.io", "user:pw"))
        assertFalse("no odd ports", KwLinks.allowed("https", "etherscan.io", null, 8443))
    }

    @Test fun signPageOpensNothing() {
        assertFalse(KwLinks.allowed("https", "etherscan.io", null, -1, signPage = true))
    }

    @Test fun everyExplorerThePageLinksIsListed() {
        var d = File("").absoluteFile; while (!File(d, "settings.gradle.kts").exists()) d = d.parentFile
        val w = File(d, "web/index.html").readText()
        val hrefs = Regex("href: 'https://([a-z0-9.-]+)/").findAll(w).map { it.groupValues[1] }.toSet()
        assertTrue("explorer links found", hrefs.size >= 20)
        for (h in hrefs) assertTrue("$h listed in KwLinks", KwLinks.allowed("https", h))
    }

    @Test fun activityConfirmsBeforeOpening() {
        var d = File("").absoluteFile; while (!File(d, "settings.gradle.kts").exists()) d = d.parentFile
        val a = File(d, "app/src/main/java/app/kwallet/KwActivity.kt").readText()
        assertTrue(a.contains("KwLinks.allowed(u.scheme, u.host, u.userInfo, u.port, signPage)"))
        assertTrue(a.contains("confirmOpen(u)"))
        assertTrue("ACTION_VIEW only inside the confirm", Regex("ACTION_VIEW").findAll(a).count() == 1 && a.indexOf("ACTION_VIEW") > a.indexOf("private fun confirmOpen"))
        val all = File(d, "app/src/main/java/app/kwallet").listFiles()!!.filter { it.name.endsWith(".kt") }.joinToString("\n") { it.readText() }
        assertTrue("no other ACTION_VIEW in Kwallet", Regex("ACTION_VIEW").findAll(all).count() == 1)
    }
}

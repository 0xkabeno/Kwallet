package app.kwallet

/**
 * v3.99.55 (audit W3): which links the Kwallet page may open outside the app. Only https, only the block explorers the page
 * really links to and the project's GitHub. Everything else is dropped. The full address is shown and must be confirmed
 * before the browser opens (a host list still lets data ride in a path), and the sign page never opens links at all.
 * Pure Kotlin (no android.net.Uri) so it is unit tested as is (KwLinksTest).
 */
object KwLinks {
    val HOSTS: Set<String> = setOf(
        "etherscan.io", "arbiscan.io", "bscscan.com", "basescan.org", "polygonscan.com", "optimistic.etherscan.io",
        "robinhoodchain.blockscout.com", "explorer.arc.io", "solscan.io", "explorer.solana.com", "mempool.space",
        "blockstream.info", "blockchair.com", "tronscan.org", "suiscan.xyz", "suivision.xyz", "livenet.xrpl.org",
        "xrpscan.com", "cardanoscan.io", "cexplorer.io", "xmrchain.net", "nearblocks.io", "pikespeak.ai", "tonviewer.com",
        "tonscan.org", "dashboard.internetcomputer.org", "www.icexplorer.io", "github.com"
    )

    /** scheme + host as the WebView parsed them; true = may be offered to the user (after the confirm) */
    fun allowed(scheme: String?, host: String?, userInfo: String? = null, port: Int = -1, signPage: Boolean = false): Boolean {
        if (signPage) return false
        if (scheme?.lowercase() != "https") return false
        if (!userInfo.isNullOrEmpty()) return false
        if (port != -1 && port != 443) return false
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h in HOSTS
    }

    /** what the confirm shows: the whole address, cut only if absurdly long */
    fun shown(url: String): String = if (url.length <= 600) url else url.take(600) + "…"
}

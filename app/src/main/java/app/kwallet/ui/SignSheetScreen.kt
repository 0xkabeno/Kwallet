package app.kwallet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kwallet.storage.KwStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Exact 1:1 native Jetpack Compose conversion of Kwallet's translucent graphite signing sheet
 * (`hwpop-css` / `index.html#sign`) opened over Hwallet or TextAuth.
 *
 * Palette matches v3.98.7 graphite sheet across themes:
 *  - Dim scrim behind sheet (rgba(0,0,0,0.48))
 *  - Sheet surface: #1C1D21, card: #25272C, border: #343740, lime K badge: #DDF869
 *  - Arming delay (450-700ms) on sheet open / fee change to prevent accidental taps
 *  - Optional PIN / Biometric gate when vault is locked or "Require PIN to sign" is enabled
 */
@Composable
fun SignSheetScreen(
    reqJson: String,
    callerPkg: String,
    feedTick: Int,
    latestFeedJson: String?,
    onSheetReady: () -> Unit,
    onStage: (String) -> Unit,
    onState: (String, String) -> Unit,
    onEngineKeep: (slot: String, m: String, i: String, n: String) -> Boolean,
    onRequestAuth: (title: String, onResult: (Boolean) -> Unit) -> Unit,
    onFinish: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { KwStore.get(ctx.applicationContext) }
    val scope = rememberCoroutineScope()

    val sheetBg = Color(0xFF1C1D21)
    val cardBg = Color(0xFF25272C)
    val borderCol = Color(0xFF343740)
    val textMain = Color(0xFFF3F4F6)
    val textMuted = Color(0xFF9AA3AE)
    val limeBg = Color(0xFFDDF869)
    val limeInk = Color(0xFF1A2208)
    val okGreen = Color(0xFF3FB950)
    val dangerRed = Color(0xFFF85149)

    var mergedReqJson by remember(reqJson) { mutableStateOf(reqJson) }
    var feeLevel by remember(reqJson) {
        mutableStateOf(
            try { JSONObject(reqJson).optJSONObject("fee")?.optString("level", "medium") ?: "medium" }
            catch (_: Exception) { "medium" }
        )
    }

    // Apply live feeds from Hwallet in place
    LaunchedEffect(feedTick, latestFeedJson) {
        val fStr = latestFeedJson ?: return@LaunchedEffect
        try {
            val f = JSONObject(fStr)
            val r = JSONObject(mergedReqJson)
            if (f.optString("id") == r.optString("id")) {
                f.optJSONObject("fee")?.optJSONObject("levels")?.let { lv ->
                    val feeObj = r.optJSONObject("fee") ?: JSONObject().also { r.put("fee", it) }
                    feeObj.put("levels", lv)
                }
                f.optJSONObject("balance")?.let { r.put("balance", it) }
                f.optJSONObject("prices")?.let { r.put("prices", it) }
                f.optJSONObject("feeMin")?.let { r.put("feeMin", it) }
                if (f.has("nonce")) r.put("nonce", f.optLong("nonce"))
                if (f.has("gasLimit")) r.put("gasLimit", f.optString("gasLimit"))
                if (f.has("l1Fee")) r.put("l1Fee", f.optString("l1Fee"))
                mergedReqJson = r.toString()
            }
        } catch (_: Exception) {}
    }

    val parsed = remember(mergedReqJson, callerPkg, feeLevel, store.isLocked()) {
        SignRequestEngine.parseAndValidate(store, mergedReqJson, callerPkg, feeLevel)
    }

    var armed by remember(mergedReqJson, feeLevel) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("Signing\u2026") }
    var runtimeErr by remember { mutableStateOf<String?>(null) }
    var detailsOpen by remember { mutableStateOf(false) }

    // Pairing sheet state
    var pairSeeds by remember { mutableStateOf<List<SignRequestEngine.SeedCandidate>>(emptyList()) }
    var pairLoaded by remember { mutableStateOf(false) }
    var pairNeedUnlock by remember { mutableStateOf(false) }
    var selectedSeedIdx by remember { mutableIntStateOf(0) }
    var accountNumber by remember { mutableIntStateOf(0) }

    // Reveal the translucent SignActivity window as soon as Compose mounts the sheet
    LaunchedEffect(Unit) {
        onStage("sheet mounted")
        onSheetReady()
    }

    // Arm button after 550ms anti-tapjacking delay
    LaunchedEffect(mergedReqJson, feeLevel) {
        armed = false
        delay(550)
        armed = true
    }

    // Load seeds when pairing sheet opens (asking for unlock first if vault is locked)
    LaunchedEffect(parsed.action) {
        if (parsed.action == "pair" || parsed.action == "pk_pair") {
            val isPkPair = parsed.action == "pk_pair"
            val wantSid = parsed.raw.optString("sid", "").takeIf { Regex("^\\d{10}$").matches(it) } ?: ""
            if (store.isLocked()) {
                pairNeedUnlock = true
                onRequestAuth("Unlock Kwallet to pair") { ok ->
                    if (!ok) {
                        onFinish(JSONObject().put("status", "rejected").put("error", "auth").toString())
                    } else {
                        pairNeedUnlock = false
                        pairSeeds = SignRequestEngine.collectSeedsForPairing(store, bip39Only = isPkPair, wantSid = wantSid)
                        pairLoaded = true
                        if (pairSeeds.isNotEmpty()) {
                            accountNumber = pairSeeds[0].recs.lastOrNull()?.optInt("index", 0) ?: 0
                        }
                    }
                }
            } else {
                pairSeeds = SignRequestEngine.collectSeedsForPairing(store, bip39Only = isPkPair, wantSid = wantSid)
                pairLoaded = true
                if (pairSeeds.isNotEmpty()) {
                    accountNumber = pairSeeds[0].recs.lastOrNull()?.optInt("index", 0) ?: 0
                }
            }
        }
    }

    fun rejectSheet() {
        if (busy) return
        val payload = parsed.errorPayload ?: JSONObject().put("status", "rejected")
        onFinish(payload.toString())
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f))
            .clickable(enabled = !busy) { rejectSheet() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            color = sheetBg,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {}
                .navigationBarsPadding()
                .testTag("sign_sheet_container"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                // Top bar: Kwallet badge + chain chip + close button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(limeBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("K", color = limeInk, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("Kwallet", color = textMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.weight(1f))
                    parsed.chainMeta?.let { cm ->
                        Surface(
                            color = cardBg,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.border(1.dp, borderCol, RoundedCornerShape(999.dp)),
                        ) {
                            Text(
                                cm.name,
                                color = textMain,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = { rejectSheet() },
                        enabled = !busy,
                        modifier = Modifier.testTag("sign_close_button"),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = textMuted)
                    }
                }

                // Scrollable body
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (parsed.subtitle.isNotEmpty()) {
                        Text(parsed.subtitle, color = textMuted, fontSize = 12.5.sp)
                    }
                    Text(
                        parsed.errorTitle ?: parsed.title,
                        color = textMain,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                    )

                    if (parsed.action == "error") {
                        Surface(
                            color = dangerRed.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().border(1.dp, dangerRed.copy(alpha = 0.5f), RoundedCornerShape(14.dp)),
                        ) {
                            Text(
                                parsed.errorBody ?: "Nothing was signed.",
                                color = textMain,
                                fontSize = 13.5.sp,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    } else if (parsed.action == "pair" || parsed.action == "pk_pair") {
                        PairBodyContent(
                            isPkPair = parsed.action == "pk_pair",
                            loaded = pairLoaded,
                            waitingUnlock = pairNeedUnlock,
                            seeds = pairSeeds,
                            selectedIdx = selectedSeedIdx,
                            accountNumber = accountNumber,
                            cardBg = cardBg,
                            borderCol = borderCol,
                            limeBg = limeBg,
                            textMain = textMain,
                            textMuted = textMuted,
                            onSelectSeed = { idx ->
                                selectedSeedIdx = idx
                                accountNumber = pairSeeds[idx].recs.lastOrNull()?.optInt("index", 0) ?: 0
                            },
                            onChangeAccount = { accountNumber = it.coerceIn(0, 2_147_483_647) },
                        )
                    } else {
                        // Sign or dApp request body
                        if (runtimeErr != null) {
                            Surface(
                                color = dangerRed.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().border(1.dp, dangerRed.copy(alpha = 0.55f), RoundedCornerShape(14.dp)),
                            ) {
                                Text(runtimeErr!!, color = textMain, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                            }
                        }

                        if (parsed.amountDisplay.isNotEmpty()) {
                            Surface(
                                color = cardBg,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth().border(1.dp, borderCol, RoundedCornerShape(16.dp)),
                            ) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(if (parsed.method == "trx-withdraw") "You receive" else "Amount", color = textMuted, fontSize = 12.sp)
                                    Spacer(Modifier.height(2.dp))
                                    Text(parsed.amountDisplay, color = textMain, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        if (parsed.messageText != null) {
                            Surface(
                                color = cardBg,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().border(1.dp, borderCol, RoundedCornerShape(14.dp)),
                            ) {
                                Text(
                                    parsed.messageText.take(2400),
                                    color = textMain,
                                    fontFamily = if (parsed.isHexMessage) FontFamily.Monospace else FontFamily.Default,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }

                        // Fee & speed selector card
                        if (parsed.feeDisplay.isNotEmpty()) {
                            val levelsObj = parsed.raw.optJSONObject("fee")?.optJSONObject("levels")
                            val speedKeys = listOf("slow", "medium", "fast").filter { levelsObj?.has(it) == true }
                            Surface(
                                color = cardBg,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().border(1.dp, borderCol, RoundedCornerShape(14.dp)),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Network fee", color = textMuted, fontSize = 13.sp)
                                        Text(parsed.feeDisplay, color = textMain, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    }
                                    if (speedKeys.size > 1) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            speedKeys.forEach { k ->
                                                val active = k == feeLevel
                                                val lab = when (k) {
                                                    "slow" -> "Slow"
                                                    "medium" -> "Normal"
                                                    "fast" -> "Fast"
                                                    else -> k
                                                }
                                                Surface(
                                                    color = if (active) limeBg else sheetBg,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clickable(enabled = !busy) { feeLevel = k },
                                                ) {
                                                    Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                                        Text(
                                                            lab,
                                                            color = if (active) limeInk else textMuted,
                                                            fontSize = 12.5.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Offline trust badge
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = okGreen, modifier = Modifier.size(16.dp))
                            Text("Signed offline in Kwallet", color = textMuted, fontSize = 12.5.sp)
                        }

                        // Collapsible details
                        if (parsed.detailRows.isNotEmpty() || parsed.warnings.isNotEmpty()) {
                            Surface(
                                color = cardBg,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().border(1.dp, borderCol, RoundedCornerShape(14.dp)),
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { detailsOpen = !detailsOpen },
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Details", color = textMain, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                                        Icon(
                                            if (detailsOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = "Toggle details",
                                            tint = textMuted,
                                        )
                                    }
                                    if (detailsOpen) {
                                        Spacer(Modifier.height(8.dp))
                                        HorizontalDivider(color = borderCol)
                                        Spacer(Modifier.height(8.dp))
                                        parsed.warnings.forEach { w ->
                                            Text(w, color = Color(0xFFF5C156), fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                                        }
                                        parsed.detailRows.forEach { (k, v) ->
                                            Column(Modifier.padding(vertical = 4.dp)) {
                                                Text(k, color = textMuted, fontSize = 11.5.sp)
                                                Text(
                                                    v,
                                                    color = textMain,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 12.sp,
                                                    maxLines = 3,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Footer action buttons
                if (parsed.action == "error") {
                    OutlinedButton(
                        onClick = { rejectSheet() },
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("sign_error_close_button"),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Close", color = textMain, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    val primaryLabel = when {
                        busy -> busyLabel
                        parsed.action == "pair" || parsed.action == "pk_pair" -> "Pair"
                        parsed.isShareAction -> "Share"
                        else -> "Confirm"
                    }
                    val canConfirm = armed && !busy && (
                        (parsed.action != "pair" && parsed.action != "pk_pair") ||
                            (pairLoaded && pairSeeds.isNotEmpty())
                        )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { rejectSheet() },
                            enabled = !busy,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("sign_cancel_button"),
                        ) {
                            Text("Cancel", color = textMain, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = {
                                if (!canConfirm) return@Button
                                val needsAuth = parsed.action == "pk_pair" || store.isLocked() || store.isRequirePinToSign()
                                fun runWork() {
                                    busy = true
                                    busyLabel = if (parsed.action == "pair" || parsed.action == "pk_pair") "Pairing\u2026" else "Signing\u2026"
                                    runtimeErr = null
                                    onState("signing", busyLabel)
                                    scope.launch {
                                        try {
                                            val resultJson = withContext(Dispatchers.Default) {
                                                when (parsed.action) {
                                                    "pair" -> SignRequestEngine.executeHwalletPair(
                                                        ctx.applicationContext, store, pairSeeds[selectedSeedIdx], accountNumber,
                                                    ).toString()
                                                    "pk_pair" -> SignRequestEngine.executeTextAuthPair(
                                                        ctx.applicationContext, store, pairSeeds[selectedSeedIdx], accountNumber, onEngineKeep,
                                                    ).toString()
                                                    else -> SignRequestEngine.executeSignOrDapp(
                                                        ctx.applicationContext, store, parsed, feeLevel,
                                                    ).toString()
                                                }
                                            }
                                            onFinish(resultJson)
                                        } catch (e: Throwable) {
                                            busy = false
                                            runtimeErr = (e.message ?: "Signing failed").take(220)
                                            onState("waiting", "")
                                        }
                                    }
                                }
                                if (needsAuth) {
                                    onRequestAuth("Confirm to sign") { ok -> if (ok) runWork() }
                                } else {
                                    runWork()
                                }
                            },
                            enabled = canConfirm,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = limeBg,
                                contentColor = limeInk,
                                disabledContainerColor = limeBg.copy(alpha = 0.35f),
                                disabledContentColor = limeInk.copy(alpha = 0.6f),
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).height(48.dp).testTag("sign_confirm_button"),
                        ) {
                            if (busy) {
                                CircularProgressIndicator(color = limeInk, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(primaryLabel, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairBodyContent(
    isPkPair: Boolean,
    loaded: Boolean,
    waitingUnlock: Boolean,
    seeds: List<SignRequestEngine.SeedCandidate>,
    selectedIdx: Int,
    accountNumber: Int,
    cardBg: Color,
    borderCol: Color,
    limeBg: Color,
    textMain: Color,
    textMuted: Color,
    onSelectSeed: (Int) -> Unit,
    onChangeAccount: (Int) -> Unit,
) {
    Text(
        if (isPkPair) "TextAuth gets public IDs only. Kwallet keeps its vault, ICP and Nostr keys and does its encryption and signing."
        else "Shares addresses only. Keys never leave Kwallet.",
        color = textMuted,
        fontSize = 12.5.sp,
    )

    if (!loaded || waitingUnlock) {
        Text("Reading your seeds\u2026", color = textMuted, fontSize = 13.5.sp)
        return
    }
    if (seeds.isEmpty()) {
        Surface(
            color = cardBg,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().border(1.dp, borderCol, RoundedCornerShape(14.dp)),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Kwallet has no seed yet. Create or import one, then pair again.", color = textMain, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Text("1. Open Kwallet from your home screen.", color = textMuted, fontSize = 12.5.sp)
                Text("2. Generate or import the seed that holds your funds.", color = textMuted, fontSize = 12.5.sp)
                Text("3. Return and tap Pair again.", color = textMuted, fontSize = 12.5.sp)
            }
        }
        return
    }

    // Seed selector list
    Surface(
        color = cardBg,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, borderCol, RoundedCornerShape(14.dp)),
    ) {
        Column {
            seeds.forEachIndexed { idx, s ->
                val selected = idx == selectedIdx
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (selected) limeBg.copy(alpha = 0.12f) else Color.Transparent)
                        .clickable { onSelectSeed(idx) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(s.label, color = textMain, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            "${s.seedType.uppercase()} \u00b7 ${s.wordCount} words \u00b7 ${s.sid}",
                            color = textMuted,
                            fontSize = 11.5.sp,
                        )
                    }
                    Text(
                        if (s.recs.isNotEmpty()) s.recs.joinToString(", ") { "#${it.optInt("index", 0)}" } else "New",
                        color = if (selected) limeBg else textMuted,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (idx < seeds.lastIndex) HorizontalDivider(color = borderCol)
            }
        }
    }

    // Account number stepper
    Surface(
        color = cardBg,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, borderCol, RoundedCornerShape(14.dp)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Address number", color = textMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { onChangeAccount(accountNumber - 1) },
                    enabled = accountNumber > 0,
                    modifier = Modifier.testTag("pair_index_minus"),
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Previous", tint = textMain)
                }
                Text("#$accountNumber", color = textMain, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, fontSize = 15.sp)
                IconButton(
                    onClick = { onChangeAccount(accountNumber + 1) },
                    modifier = Modifier.testTag("pair_index_plus"),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Next", tint = textMain)
                }
            }
        }
    }
}

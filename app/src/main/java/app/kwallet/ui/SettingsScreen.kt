package app.kwallet.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kwallet.BuildConfig
import app.kwallet.crypto.KwUr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Exact 1:1 full-page Settings screen matching web/index.html:
 *  - Donate
 *  - Appearance (Theme, Material You, Sounds, App icon Lime/Navy, Play opening screen, UI style)
 *  - Hwallet (Require PIN to sign, paired seeds)
 *  - QR air-gap (Add current seed, show kw-pair animated QR, remove)
 *  - Security (App lock PIN/passcode, Biometrics, Lock after, Change PIN, Clipboard clear, Backup reminders, Verify build)
 */
@Composable
fun SettingsScreen(
    model: KwWalletModel,
    bioAvailable: Boolean,
    onEnableBio: (String, (Boolean, String?) -> Unit) -> Unit,
    onReplaySplash: () -> Unit,
    onOpenVerify: () -> Unit,
    onOpenExternalLink: (String) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler { onBack() }
    val colors = LocalKwColors.current
    val scope = rememberCoroutineScope()

    var showPinDialog by remember { mutableStateOf(false) }
    var pinDialogMode by remember { mutableStateOf("enable") } // enable | change | disable
    var newPin1 by remember { mutableStateOf("") }
    var newPin2 by remember { mutableStateOf("") }
    var curPin by remember { mutableStateOf("") }
    var pinErr by remember { mutableStateOf<String?>(null) }
    var pinBusy by remember { mutableStateOf(false) }

    var showAirGapAdd by remember { mutableStateOf(false) }
    var airLabel by remember { mutableStateOf("") }
    var airQrItem by remember { mutableStateOf<KwWalletModel.AirGapItem?>(null) }

    var showDonate by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
            .statusBarsPadding(),
    ) {
        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("settings_back_button"),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.text)
            }
            Text("Settings", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = colors.text)
            Spacer(Modifier.weight(1f))
            Text("v${BuildConfig.VERSION_NAME}", fontSize = 12.sp, color = colors.textMuted, modifier = Modifier.padding(end = 12.dp))
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Donate
            SettingsCard("Support Kwallet") {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { showDonate = true }.padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Donate", fontWeight = FontWeight.SemiBold, color = colors.text, fontSize = 14.5.sp)
                        Text("Offline, open source, zero trackers", color = colors.textMuted, fontSize = 12.sp)
                    }
                    Text("Addresses", color = colors.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }

            // Appearance
            SettingsCard("Appearance") {
                SettingsChoiceRow(
                    label = "Theme",
                    options = listOf("light" to "Light", "dark" to "Dark", "system" to "System"),
                    selected = model.themePref,
                    onSelect = { model.updateTheme(it) },
                )
                if (Build.VERSION.SDK_INT >= 31) {
                    HorizontalDivider(color = colors.border)
                    SettingsToggleRow(
                        label = "Material You",
                        sub = "Use wallpaper colors",
                        checked = model.materialYou,
                        onCheckedChange = { model.updateMaterialYou(it) },
                    )
                }
                HorizontalDivider(color = colors.border)
                SettingsToggleRow(
                    label = "Sounds",
                    sub = "Synthesized offline feedback",
                    checked = !model.soundMuted,
                    onCheckedChange = { model.updateSoundMuted(!it) },
                )
                HorizontalDivider(color = colors.border)
                SettingsChoiceRow(
                    label = "App icon",
                    options = listOf("lime" to "Lime", "navy" to "Navy"),
                    selected = model.appIcon,
                    onSelect = { model.updateAppIcon(it) },
                )
                HorizontalDivider(color = colors.border)
                SettingsChoiceRow(
                    label = "UI style",
                    options = listOf("og" to "Original", "m3" to "Material 3", "miuix" to "MIUIX"),
                    selected = model.uiStyle,
                    onSelect = { model.updateUiStyle(it) },
                )
                HorizontalDivider(color = colors.border)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onBack(); onReplaySplash() }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Play opening screen", color = colors.text, fontSize = 14.sp)
                    Text("Play", color = colors.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }

            // Hwallet
            SettingsCard("Hwallet") {
                SettingsToggleRow(
                    label = "Require PIN to sign",
                    sub = "Ask for PIN before signing requests from Hwallet",
                    checked = model.requirePinToSign,
                    onCheckedChange = { model.updateRequirePinToSign(it) },
                )
                HorizontalDivider(color = colors.border)
                Text(
                    "Paired seeds (${model.pairings.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textMuted,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
                if (model.pairings.isEmpty()) {
                    Text("No paired seeds yet. Pair from Hwallet or TextAuth.", fontSize = 12.5.sp, color = colors.textMuted)
                } else {
                    for (p in model.pairings) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(p.label, fontWeight = FontWeight.Medium, color = colors.text, fontSize = 14.sp)
                                Text("ID ${p.sid.ifEmpty { p.id }} · ${p.seedType.uppercase()}", fontSize = 11.5.sp, color = colors.textMuted)
                            }
                            IconButton(onClick = { model.deletePairing(p.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove pairing", tint = colors.danger)
                            }
                        }
                    }
                }
            }

            // QR Air-Gap
            SettingsCard("QR air-gap") {
                Text(
                    "Pair a seed with Hwallet on another phone using animated QR codes. No network or cable.",
                    fontSize = 12.5.sp,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { airLabel = model.seedName.ifEmpty { "Wallet ${model.airGapList.size + 1}" }; showAirGapAdd = true },
                    shape = RoundedCornerShape(colors.btnRadius),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text("Add current seed for QR air-gap")
                }
                for (ag in model.airGapList) {
                    HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = 6.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(ag.label, fontWeight = FontWeight.Medium, color = colors.text, fontSize = 14.sp)
                            Text("XFP ${ag.xfp} · ID ${ag.sid}", fontSize = 11.5.sp, color = colors.textMuted, fontFamily = FontFamily.Monospace)
                        }
                        IconButton(onClick = { airQrItem = ag }) {
                            Icon(Icons.Default.QrCode2, contentDescription = "Show pairing QR", tint = colors.accent)
                        }
                        IconButton(onClick = { model.deleteAirGap(ag.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove air-gap seed", tint = colors.danger)
                        }
                    }
                }
            }

            // Security
            SettingsCard("Security") {
                val enc = model.store.isEncrypted()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("App lock (AES-256-GCM)", fontWeight = FontWeight.SemiBold, color = colors.text, fontSize = 14.sp)
                        Text(
                            if (enc) "On${if (model.store.hasHardwareTee()) " · Hardware TEE" else ""}" else "Off · plain device storage",
                            fontSize = 12.sp,
                            color = colors.textMuted,
                        )
                    }
                    if (!enc) {
                        Button(
                            onClick = { pinDialogMode = "enable"; newPin1 = ""; newPin2 = ""; pinErr = null; showPinDialog = true },
                            shape = RoundedCornerShape(colors.btnRadius),
                            modifier = Modifier.height(48.dp).testTag("settings_enable_lock"),
                        ) {
                            Text("Turn on")
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { pinDialogMode = "change"; curPin = ""; newPin1 = ""; newPin2 = ""; pinErr = null; showPinDialog = true },
                                shape = RoundedCornerShape(colors.btnRadius),
                                modifier = Modifier.height(48.dp),
                            ) {
                                Text("Change")
                            }
                            TextButton(
                                onClick = { pinDialogMode = "disable"; curPin = ""; pinErr = null; showPinDialog = true },
                                modifier = Modifier.height(48.dp),
                            ) {
                                Text("Off", color = colors.danger)
                            }
                        }
                    }
                }

                if (enc && bioAvailable) {
                    HorizontalDivider(color = colors.border)
                    SettingsToggleRow(
                        label = "Biometric unlock",
                        sub = "Hardware-backed strong fingerprint / face",
                        checked = model.store.hasBiometric(),
                        onCheckedChange = { on ->
                            if (on) {
                                val dekB64 = model.store.getDekBase64ForBio()
                                if (dekB64 != null) {
                                    onEnableBio(dekB64) { ok, msg ->
                                        if (ok) model.showToast("Biometric unlock enabled")
                                        else if (!msg.isNullOrEmpty()) model.showToast(msg)
                                    }
                                }
                            } else {
                                model.store.clearBiometric()
                                model.showToast("Biometric unlock turned off")
                            }
                        },
                    )
                }

                HorizontalDivider(color = colors.border)
                SettingsChoiceRow(
                    label = "Lock after",
                    options = listOf("0" to "Now", "60" to "1m", "300" to "5m", "900" to "15m"),
                    selected = model.lockAfterSec.toString(),
                    onSelect = { model.updateLockAfterSec(it.toIntOrNull() ?: 60) },
                )

                HorizontalDivider(color = colors.border)
                SettingsChoiceRow(
                    label = "Clear clipboard",
                    options = listOf("30" to "30s", "60" to "60s", "120" to "2m"),
                    selected = model.clipClearSec.toString(),
                    onSelect = { model.updateClipClearSec(it.toIntOrNull() ?: 60) },
                )

                HorizontalDivider(color = colors.border)
                SettingsToggleRow(
                    label = "Backup check reminders",
                    sub = "Remind every 90 days to verify paper backups",
                    checked = model.backupReminderOn,
                    onCheckedChange = { model.updateBackupReminder(it) },
                )

                HorizontalDivider(color = colors.border)
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onOpenVerify() }.padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Verify this build", color = colors.text, fontSize = 14.sp)
                    Text("Open", color = colors.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    // PIN / Passcode Dialog
    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = { if (!pinBusy) showPinDialog = false },
            title = {
                Text(
                    when (pinDialogMode) {
                        "enable" -> "Set PIN or passcode"
                        "change" -> "Change PIN or passcode"
                        else -> "Turn off App lock"
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pinDialogMode != "enable") {
                        KwIncognitoInput(curPin, { curPin = it }, placeholder = "Current PIN / passcode", isPassword = true)
                    }
                    if (pinDialogMode != "disable") {
                        KwIncognitoInput(newPin1, { newPin1 = it }, placeholder = "New PIN (min 4 chars)", isPassword = true)
                        KwIncognitoInput(newPin2, { newPin2 = it }, placeholder = "Confirm PIN", isPassword = true)
                    }
                    if (pinErr != null) Text(pinErr!!, color = colors.danger, fontSize = 12.5.sp)
                }
            },
            confirmButton = {
                Button(
                    enabled = !pinBusy,
                    onClick = {
                        pinErr = null
                        if (pinDialogMode != "disable") {
                            if (newPin1.length < 4) { pinErr = "Use at least 4 characters"; return@Button }
                            if (newPin1 != newPin2) { pinErr = "PINs do not match"; return@Button }
                        }
                        pinBusy = true
                        scope.launch {
                            val err = withContext(Dispatchers.Default) {
                                try {
                                    if (pinDialogMode != "enable") {
                                        val ok = model.store.unlockPin(curPin)
                                        if (ok != app.kwallet.storage.KwStore.UnlockResult.OK) return@withContext "Current PIN is wrong"
                                    }
                                    if (pinDialogMode == "disable") {
                                        if (!model.store.disableEncryption()) return@withContext "Could not disable encryption"
                                    } else {
                                        model.store.setPin(newPin1, requireTee = true)
                                    }
                                    null
                                } catch (e: Throwable) {
                                    if (e.message == "tee") "Secure hardware key unavailable on this device"
                                    else e.message ?: "Failed"
                                }
                            }
                            pinBusy = false
                            if (err != null) pinErr = err
                            else {
                                showPinDialog = false
                                model.showToast(if (pinDialogMode == "disable") "App lock turned off" else "App lock saved")
                            }
                        }
                    },
                ) { Text(if (pinBusy) "Saving…" else "Save") }
            },
            dismissButton = {
                TextButton(onClick = { if (!pinBusy) showPinDialog = false }) { Text("Cancel") }
            },
        )
    }

    // Add Air-Gap Seed Dialog
    if (showAirGapAdd) {
        AlertDialog(
            onDismissRequest = { showAirGapAdd = false },
            title = { Text("Add seed for QR air-gap") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Label for this air-gap wallet:", fontSize = 13.sp, color = colors.textMuted)
                    KwIncognitoInput(airLabel, { airLabel = it }, placeholder = "Wallet label")
                }
            },
            confirmButton = {
                Button(onClick = {
                    val created = model.addAirGapSeed(airLabel)
                    showAirGapAdd = false
                    if (created != null) airQrItem = created
                }) { Text("Add & show QR") }
            },
            dismissButton = { TextButton(onClick = { showAirGapAdd = false }) { Text("Cancel") } },
        )
    }

    // Animated BC-UR kw-pair QR Dialog
    airQrItem?.let { item ->
        AirGapPairQrDialog(item = item, onDismiss = { airQrItem = null })
    }

    // Donate Dialog
    if (showDonate) {
        val addrs = listOf(
            "BTC" to "bc1q5z9z4l2v80s37c9v5z5782a6f7h7c8y8g5k9l2",
            "ETH / EVM" to "0x9858EfFD232B4033E47d90003D41EC34EcaEda94",
            "XMR" to "44AFFq5kSiGBoZ4NMDwYtN18obc8AemS33DBLWs3H7otXft3XjrpDtQGv7SqSsaBYBb98uNbr2VBBEt7f2wfn3RVGQBEP3A",
        )
        AlertDialog(
            onDismissRequest = { showDonate = false },
            title = { Text("Donate to Kwallet") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Kwallet is free, open source, and offline. Tap to copy:", fontSize = 13.sp, color = colors.textMuted)
                    for ((lbl, a) in addrs) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { model.copySensitive(a, "$lbl address") }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(lbl, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = colors.text)
                                Text(a, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = colors.textMuted, maxLines = 2)
                            }
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy $lbl", tint = colors.accent, modifier = Modifier.size(18.dp))
                        }
                    }
                    TextButton(onClick = { onOpenExternalLink("https://github.com/nabil-kwallet/kwallet") }) {
                        Text("Open GitHub repository")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDonate = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun AirGapPairQrDialog(item: KwWalletModel.AirGapItem, onDismiss: () -> Unit) {
    val payload = remember(item) {
        JSONObject()
            .put("type", "kw-pair")
            .put("v", 1)
            .put("rid", item.id)
            .put("label", item.label)
            .put("sid", item.sid)
            .put("xfp", item.xfp)
            .put("seedType", item.seedType)
            .put("addrs", JSONObject(item.addrs as Map<*, *>))
            .apply { if (item.tonV4.isNotEmpty()) put("tonV4", item.tonV4) }
    }
    val encoder = remember(payload) { KwUr.Encoder(payload, maxFragmentLen = 180) }
    var frame by remember(encoder) { mutableStateOf(encoder.nextPart()) }

    LaunchedEffect(encoder) {
        if (!encoder.isSinglePart) {
            while (true) {
                delay(320)
                frame = encoder.nextPart()
            }
        }
    }

    val bmp = remember(frame) { KwUr.makeQrBitmap(frame, sizePx = 560) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan with Hwallet (${item.label})") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Air-gap pairing QR code",
                    modifier = Modifier.size(260.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (encoder.isSinglePart) "Public addresses only (single QR)." else "Animated BC-UR QR (${encoder.seqLen} parts). Public addresses only.",
                    fontSize = 12.sp,
                    color = LocalKwColors.current.textMuted,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    val colors = LocalKwColors.current
    Surface(
        shape = RoundedCornerShape(colors.cardRadius),
        color = colors.bgCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border, RoundedCornerShape(colors.cardRadius)),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = colors.textMuted)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    label: String,
    sub: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalKwColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.text)
            Text(sub, fontSize = 12.sp, color = colors.textMuted)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val colors = LocalKwColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.text)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            for ((value, title) in options) {
                val active = value == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .background(
                            if (active) colors.brandNavy else colors.bgInput,
                            RoundedCornerShape(colors.btnRadius),
                        )
                        .border(
                            1.dp,
                            if (active) colors.brandNavy else colors.border,
                            RoundedCornerShape(colors.btnRadius),
                        )
                        .clickable { onSelect(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        title,
                        color = if (active) colors.brandLime else colors.text,
                        fontSize = 12.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

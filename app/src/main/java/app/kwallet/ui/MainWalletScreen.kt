package app.kwallet.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kwallet.BuildConfig
import app.kwallet.KwCrash
import app.kwallet.crypto.KwSeeds
import app.kwallet.crypto.KwUr
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exact 1:1 native Jetpack Compose conversion of Kwallet's main screen (web/index.html):
 *  - Top bar: Brand (K badge + wallet), 11-chain selector, word count dropdown, Hide, Theme, Settings, QR Scan
 *  - Seed panel: Gen, Undo, Redo, Copy, Import, Clear; seed grid/chips with Hide=Lock, Seed Name/ID/Passphrase/QR chips
 *  - Import box with live BIP39/XMR autocomplete suggestions & last-word calculator
 *  - List toolbar: Prev / range / Next, Find/Path toggle, Saved Keys (KwVault), Activity Log, Backup/Export
 *  - 6-per-page address list with click-order badges, Addr copy (green), PK reveal/copy (red)
 */
@Composable
fun MainWalletScreen(
    model: KwWalletModel,
    onOpenSettings: () -> Unit,
    onStartQrScan: () -> Unit,
    onPickRestoreFile: () -> Unit,
    pendingRestoreJson: String?,
    onClearPendingRestore: () -> Unit,
    airGapResponseJson: String?,
    onClearAirGapResponse: () -> Unit,
) {
    val colors = LocalKwColors.current
    val ctx = androidx.compose.ui.platform.LocalContext.current

    var showWordMenu by remember { mutableStateOf(false) }
    var showPassphraseDialog by remember { mutableStateOf(false) }
    var showSeedNameDialog by remember { mutableStateOf(false) }
    var showSeedQrDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showSavedKeysDialog by remember { mutableStateOf(false) }
    var showActivityDialog by remember { mutableStateOf(false) }
    var showVerifyDialog by remember { mutableStateOf(false) }

    // Toast auto-dismiss
    LaunchedEffect(model.toastMsg) {
        if (model.toastMsg != null) {
            delay(2600)
            model.toastMsg = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Top App Bar
            TopHeaderBar(
                model = model,
                showWordMenu = showWordMenu,
                onToggleWordMenu = { showWordMenu = it },
                onOpenSettings = onOpenSettings,
                onStartQrScan = onStartQrScan,
            )

            // 2. Chain Selector Strip (all 11 chains)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (c in KwWalletModel.CHAINS) {
                    val active = model.currentNetwork == c.id
                    Box(
                        modifier = Modifier
                            .height(48.dp)
                            .clip(RoundedCornerShape(colors.btnRadius))
                            .background(if (active) colors.brandNavy else colors.bgCard)
                            .border(1.dp, if (active) colors.brandNavy else colors.border, RoundedCornerShape(colors.btnRadius))
                            .clickable { model.selectChain(c.id) }
                            .padding(horizontal = 14.dp)
                            .testTag("chain_${c.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = c.badge,
                            color = if (active) colors.brandLime else colors.text,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    }
                }
            }

            // 3. Main scrollable content: Seed card + Toolbar + 6 addresses
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Seed Panel
                item(key = "seed_panel") {
                    SeedPanelCard(
                        model = model,
                        onOpenPassphrase = { showPassphraseDialog = true },
                        onOpenSeedName = { showSeedNameDialog = true },
                        onOpenSeedQr = { showSeedQrDialog = true },
                        onOpenClear = { showClearDialog = true },
                    )
                }

                // Toolbar: Prev / Range / Next + Path/Find + Saved Keys + Activity + Backup
                item(key = "list_bar") {
                    ListToolbarCard(
                        model = model,
                        onOpenSavedKeys = { showSavedKeysDialog = true },
                        onOpenActivity = { showActivityDialog = true },
                        onOpenBackup = { showExportDialog = true },
                    )
                }

                // Optional Find / Path Strip
                if (model.showPathFind) {
                    item(key = "path_find") {
                        PathFindPanel(model = model)
                    }
                }

                // 6 Derived Addresses
                items(model.rows, key = { "${model.currentNetwork}_${it.index}_${it.address}" }) { row ->
                    AddressRowCard(
                        row = row,
                        hideMode = model.hideMode,
                        revealed = model.revealedIndex == row.index,
                        onCopyAddress = {
                            model.markClicked(row)
                            model.copySensitive(row.address, "address #${row.index}")
                        },
                        onToggleReveal = {
                            if (model.hideMode) {
                                model.showToast("Unlock Hide mode to view private keys")
                            } else {
                                model.revealedIndex = if (model.revealedIndex == row.index) null else row.index
                            }
                        },
                        onCopyPk = {
                            if (model.hideMode) {
                                model.showToast("Unlock Hide mode to copy private keys")
                            } else {
                                model.markClicked(row)
                                model.copySensitive(row.privateKey, "private key #${row.index}")
                            }
                        },
                        onSavePk = {
                            if (!model.hideMode) {
                                model.addSavedKey("${model.currentNetwork.uppercase()} #${row.index}", model.currentNetwork, row.address, row.privateKey)
                            }
                        },
                    )
                }

                item(key = "footer_pad") { Spacer(Modifier.height(24.dp)) }
            }
        }

        // Floating Toast
        model.toastMsg?.let { msg ->
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.brandNavy,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp, start = 20.dp, end = 20.dp),
            ) {
                Text(
                    text = msg,
                    color = colors.brandLime,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }

    // ---- Modals ----

    if (showPassphraseDialog) {
        var pp by remember { mutableStateOf(model.currentPassphrase) }
        AlertDialog(
            onDismissRequest = { showPassphraseDialog = false },
            title = { Text("BIP39 Passphrase (optional)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Any passphrase creates a completely different set of wallets. Leave blank for standard derivation.",
                        fontSize = 12.5.sp,
                        color = colors.textMuted,
                    )
                    KwIncognitoInput(pp, { pp = it }, placeholder = "Passphrase", isPassword = false)
                }
            },
            confirmButton = {
                Button(onClick = { model.updatePassphrase(pp); showPassphraseDialog = false }) { Text("Apply") }
            },
            dismissButton = {
                TextButton(onClick = { model.updatePassphrase(""); showPassphraseDialog = false }) { Text("Clear") }
            },
        )
    }

    if (showSeedNameDialog) {
        var nm by remember { mutableStateOf(model.seedName) }
        AlertDialog(
            onDismissRequest = { showSeedNameDialog = false },
            title = { Text("Name this seed (${model.seedId})") },
            text = {
                KwIncognitoInput(nm, { nm = it }, placeholder = "e.g. Savings, Cold Vault")
            },
            confirmButton = {
                Button(onClick = { model.setSeedNameForCurrent(nm); showSeedNameDialog = false }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSeedNameDialog = false }) { Text("Cancel") } },
        )
    }

    if (showSeedQrDialog && !model.hideMode && model.currentMnemonic.isNotEmpty()) {
        val bmp = remember(model.currentMnemonic) { KwUr.makeQrBitmap(model.currentMnemonic, 540) }
        AlertDialog(
            onDismissRequest = { showSeedQrDialog = false },
            title = { Text("Seed QR (${model.seedId})") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(bitmap = bmp.asImageBitmap(), contentDescription = "Seed QR code", modifier = Modifier.size(250.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("Keep private. Anyone scanning this controls your funds.", fontSize = 12.sp, color = colors.danger)
                }
            },
            confirmButton = { TextButton(onClick = { showSeedQrDialog = false }) { Text("Close") } },
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear all data") },
            text = {
                HoldAndYesResetCard(
                    title = "Erase every seed, key, and pairing",
                    body = "Make sure you have written down your seed phrases before erasing.",
                    onConfirmed = { model.clearEverything(); showClearDialog = false },
                )
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("Cancel") } },
        )
    }

    if (showExportDialog) {
        ExportBackupDialog(
            model = model,
            onPickRestore = { showExportDialog = false; onPickRestoreFile() },
            onDismiss = { showExportDialog = false },
        )
    }

    if (showSavedKeysDialog) {
        SavedKeysDialog(model = model, onDismiss = { showSavedKeysDialog = false })
    }

    if (showActivityDialog) {
        ActivityLogDialog(model = model, onDismiss = { showActivityDialog = false })
    }

    if (showVerifyDialog) {
        VerifyBuildDialog(onDismiss = { showVerifyDialog = false })
    }

    // Restore backup file password prompt
    if (pendingRestoreJson != null) {
        var pwd by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        val needsPwd = pendingRestoreJson.contains("AES-256-GCM")
        AlertDialog(
            onDismissRequest = onClearPendingRestore,
            title = { Text("Restore backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (needsPwd) "Enter the password used to encrypt this backup:" else "Ready to restore plain backup.")
                    if (needsPwd) KwIncognitoInput(pwd, { pwd = it }, placeholder = "Backup password", isPassword = true)
                    if (err != null) Text(err!!, color = colors.danger, fontSize = 12.5.sp)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val e = model.restoreBackupJson(pendingRestoreJson, pwd.ifEmpty { null })
                    if (e != null) err = e else onClearPendingRestore()
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = onClearPendingRestore) { Text("Cancel") } },
        )
    }

    // Air-gap signed response QR modal (kw-res)
    if (airGapResponseJson != null) {
        AirGapResponseQrDialog(json = airGapResponseJson, onDismiss = onClearAirGapResponse)
    }

    // Local crash report offered once after an unexpected crash
    model.crashReport?.let { report ->
        AlertDialog(
            onDismissRequest = { model.crashReport = null; KwCrash.clear(ctx.applicationContext) },
            title = { Text("Previous crash report") },
            text = {
                Text(report.take(900), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = colors.textMuted)
            },
            confirmButton = {
                Button(onClick = {
                    model.copySensitive(report, "crash report")
                    model.crashReport = null
                    KwCrash.clear(ctx.applicationContext)
                }) { Text("Copy") }
            },
            dismissButton = {
                TextButton(onClick = { model.crashReport = null; KwCrash.clear(ctx.applicationContext) }) { Text("Dismiss") }
            },
        )
    }
}

@Composable
private fun TopHeaderBar(
    model: KwWalletModel,
    showWordMenu: Boolean,
    onToggleWordMenu: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onStartQrScan: () -> Unit,
) {
    val colors = LocalKwColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Brand Badge: Lime K + "wallet"
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.brandLime),
                contentAlignment = Alignment.Center,
            ) {
                Text("K", color = colors.brandNavy, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            }
            Spacer(Modifier.width(5.dp))
            Text("wallet", color = colors.text, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }

        Spacer(Modifier.width(8.dp))

        // Word-count selector dropdown
        Box {
            Surface(
                shape = RoundedCornerShape(colors.btnRadius),
                color = colors.bgCard,
                modifier = Modifier
                    .height(48.dp)
                    .border(1.dp, colors.border, RoundedCornerShape(colors.btnRadius))
                    .clickable { onToggleWordMenu(true) }
                    .testTag("word_count_picker"),
            ) {
                Box(Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    val lbl = when (model.seedType) {
                        "poly" -> "16·POLY"
                        "xmr" -> "25·XMR"
                        else -> "${model.wordCount}w"
                    }
                    Text(lbl, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = colors.text)
                }
            }
            DropdownMenu(expanded = showWordMenu, onDismissRequest = { onToggleWordMenu(false) }) {
                for (opt in KwWalletModel.WORD_COUNTS) {
                    DropdownMenuItem(
                        text = { Text(opt.label) },
                        onClick = {
                            onToggleWordMenu(false)
                            model.generateSeed(opt.count, opt.kind)
                        },
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))

        // Hide / Show toggle (Hide = locked mode)
        IconButton(
            onClick = { model.hideMode = !model.hideMode; if (model.hideMode) model.revealedIndex = null },
            modifier = Modifier.testTag("toggle_hide_button"),
        ) {
            Icon(
                if (model.hideMode) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                contentDescription = if (model.hideMode) "Show seed" else "Hide seed",
                tint = if (model.hideMode) colors.danger else colors.text,
            )
        }

        // Theme toggle (Light <-> Dark)
        IconButton(
            onClick = { model.updateTheme(if (colors.isDark) "light" else "dark") },
            modifier = Modifier.testTag("toggle_theme_button"),
        ) {
            Icon(
                if (colors.isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
                contentDescription = "Toggle theme",
                tint = colors.text,
            )
        }

        // QR Air-Gap Scan
        IconButton(
            onClick = onStartQrScan,
            modifier = Modifier.testTag("scan_qr_button"),
        ) {
            Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan air-gap QR", tint = colors.text)
        }

        // Settings
        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier.testTag("open_settings_button"),
        ) {
            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = colors.text)
        }
    }
}

@Composable
private fun SeedPanelCard(
    model: KwWalletModel,
    onOpenPassphrase: () -> Unit,
    onOpenSeedName: () -> Unit,
    onOpenSeedQr: () -> Unit,
    onOpenClear: () -> Unit,
) {
    val colors = LocalKwColors.current
    var importErr by remember { mutableStateOf<String?>(null) }

    Surface(
        shape = RoundedCornerShape(colors.cardRadius),
        color = colors.bgCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border, RoundedCornerShape(colors.cardRadius)),
    ) {
        Column(Modifier.padding(12.dp)) {
            // Action buttons row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { model.generateSeed(model.wordCount, model.seedType) },
                    shape = RoundedCornerShape(colors.btnRadius),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.brandNavy, contentColor = colors.brandLime),
                    modifier = Modifier.height(48.dp).testTag("gen_seed_button"),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Generate", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Gen", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }

                IconButton(onClick = { model.undo() }, enabled = model.canUndo) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo", tint = if (model.canUndo) colors.text else colors.greyed)
                }
                IconButton(onClick = { model.redo() }, enabled = model.canRedo) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo", tint = if (model.canRedo) colors.text else colors.greyed)
                }

                Spacer(Modifier.weight(1f))

                OutlinedButton(
                    onClick = {
                        model.importMode = !model.importMode
                        importErr = null
                    },
                    shape = RoundedCornerShape(colors.btnRadius),
                    modifier = Modifier.height(48.dp).testTag("import_toggle_button"),
                ) {
                    Text(if (model.importMode) "Close" else "Import", fontSize = 12.5.sp)
                }

                IconButton(
                    onClick = {
                        if (model.hideMode) model.showToast("Unlock Hide mode to copy seed")
                        else if (model.currentMnemonic.isNotEmpty()) model.copySensitive(model.currentMnemonic, "seed phrase")
                    },
                    modifier = Modifier.testTag("copy_seed_button"),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy seed", tint = if (model.hideMode) colors.greyed else colors.text)
                }
            }

            Spacer(Modifier.height(10.dp))

            // Import Box OR Seed Display
            if (model.importMode) {
                KwIncognitoInput(
                    value = model.importInput,
                    onValueChange = { model.importInput = it; importErr = null },
                    placeholder = "Enter 12/15/18/21/24 BIP39, 16 Polyseed, or 25 XMR words…",
                    singleLine = false,
                    minLines = 3,
                    monospace = true,
                    modifier = Modifier.testTag("import_seed_input"),
                )
                // Live BIP39/XMR autocomplete suggestions
                val lastToken = model.importInput.split(Regex("\\s+")).lastOrNull()?.lowercase().orEmpty()
                val suggestions = remember(lastToken) {
                    if (lastToken.length >= 2) {
                        KwSeeds.bip39Wordlist.filter { it.startsWith(lastToken) }.take(6)
                    } else emptyList()
                }
                if (suggestions.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (w in suggestions) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = colors.bgInput,
                                modifier = Modifier
                                    .height(48.dp)
                                    .clickable {
                                        val parts = model.importInput.trimEnd().split(Regex("\\s+")).toMutableList()
                                        if (parts.isNotEmpty()) parts[parts.lastIndex] = w else parts.add(w)
                                        model.importInput = parts.joinToString(" ") + " "
                                    },
                            ) {
                                Box(Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                                    Text(w, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = colors.text)
                                }
                            }
                        }
                    }
                }
                if (importErr != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(importErr!!, color = colors.danger, fontSize = 12.sp)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val err = model.importSeed(model.importInput)
                            if (err != null) importErr = err
                        },
                        shape = RoundedCornerShape(colors.btnRadius),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("import_apply_button"),
                    ) {
                        Text("Load seed")
                    }
                    OutlinedButton(
                        onClick = { model.importInput = ""; importErr = null },
                        shape = RoundedCornerShape(colors.btnRadius),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text("Clear")
                    }
                }
            } else {
                // Seed Phrase Box
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(colors.btnRadius))
                        .background(colors.bgInput)
                        .border(1.dp, colors.border, RoundedCornerShape(colors.btnRadius))
                        .padding(12.dp)
                        .testTag("seed_display_box"),
                ) {
                    if (model.hideMode) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Lock, contentDescription = "Hidden", tint = colors.textMuted, modifier = Modifier.size(18.dp))
                            Text(
                                "Seed hidden (locked mode). Tap eye icon to reveal.",
                                color = colors.textMuted,
                                fontSize = 13.sp,
                            )
                        }
                    } else {
                        Text(
                            text = model.currentMnemonic.ifEmpty { "Tap Gen or Import to load a seed." },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            color = colors.text,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Metadata chips row: Seed ID, Name, Passphrase, Seed QR, Clear
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (model.seedId.isNotEmpty()) {
                    MetaChip(
                        text = if (model.seedName.isNotEmpty()) "${model.seedName} · ${model.seedId}" else "ID ${model.seedId}",
                        onClick = onOpenSeedName,
                    )
                }
                if (model.seedType == "bip39") {
                    MetaChip(
                        text = if (model.currentPassphrase.isNotEmpty()) "Passphrase: ON" else "Passphrase",
                        highlighted = model.currentPassphrase.isNotEmpty(),
                        onClick = onOpenPassphrase,
                    )
                }
                MetaChip(
                    text = "QR",
                    onClick = {
                        if (model.hideMode) model.showToast("Unlock Hide mode to view Seed QR")
                        else onOpenSeedQr()
                    },
                )
                MetaChip(
                    text = "Erase",
                    danger = true,
                    onClick = onOpenClear,
                )
            }
        }
    }
}

@Composable
private fun MetaChip(
    text: String,
    highlighted: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalKwColors.current
    val fg = when {
        danger -> colors.danger
        highlighted -> colors.accent
        else -> colors.textMuted
    }
    Box(
        modifier = Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.bgInput)
            .border(1.dp, if (highlighted) colors.accent else colors.border, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ListToolbarCard(
    model: KwWalletModel,
    onOpenSavedKeys: () -> Unit,
    onOpenActivity: () -> Unit,
    onOpenBackup: () -> Unit,
) {
    val colors = LocalKwColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedButton(
            onClick = { model.prevPage() },
            enabled = model.startIndex >= KwWalletModel.PAGE_SIZE,
            shape = RoundedCornerShape(colors.btnRadius),
            modifier = Modifier.height(48.dp).testTag("prev_page_button"),
        ) {
            Text("Prev", fontSize = 12.5.sp)
        }
        Text(
            "${model.startIndex}–${model.startIndex + KwWalletModel.PAGE_SIZE - 1}",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textMuted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        OutlinedButton(
            onClick = { model.nextPage() },
            shape = RoundedCornerShape(colors.btnRadius),
            modifier = Modifier.height(48.dp).testTag("next_page_button"),
        ) {
            Text("Next", fontSize = 12.5.sp)
        }

        Spacer(Modifier.weight(1f))

        IconButton(onClick = { model.showPathFind = !model.showPathFind }, modifier = Modifier.testTag("toggle_find_button")) {
            Icon(Icons.Default.Search, contentDescription = "Find / Path", tint = if (model.showPathFind) colors.accent else colors.text)
        }
        IconButton(onClick = onOpenSavedKeys, modifier = Modifier.testTag("saved_keys_button")) {
            Icon(Icons.Default.Key, contentDescription = "Saved keys", tint = colors.text)
        }
        IconButton(onClick = onOpenActivity, modifier = Modifier.testTag("activity_log_button")) {
            Icon(Icons.Default.History, contentDescription = "Activity log", tint = colors.text)
        }
        IconButton(onClick = onOpenBackup, modifier = Modifier.testTag("backup_export_button")) {
            Icon(Icons.Default.Download, contentDescription = "Export and Backup", tint = colors.text)
        }
    }
}

@Composable
private fun PathFindPanel(model: KwWalletModel) {
    val colors = LocalKwColors.current
    var pathEdit by remember(model.pathTemplate) { mutableStateOf(model.pathTemplate) }

    Surface(
        shape = RoundedCornerShape(colors.cardRadius),
        color = colors.bgCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border, RoundedCornerShape(colors.cardRadius)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KwIncognitoInput(
                    value = pathEdit,
                    onValueChange = { pathEdit = it },
                    placeholder = "Derivation path",
                    monospace = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { model.updatePathTemplate(pathEdit) },
                    shape = RoundedCornerShape(colors.btnRadius),
                    modifier = Modifier.height(48.dp),
                ) { Text("Set") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KwIncognitoInput(
                    value = model.findQuery,
                    onValueChange = { model.findQuery = it },
                    placeholder = "Find address substring…",
                    monospace = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { model.runFindAddress(model.findQuery) },
                    enabled = !model.findBusy,
                    shape = RoundedCornerShape(colors.btnRadius),
                    modifier = Modifier.height(48.dp),
                ) { Text("Find") }
            }
            for (hit in model.findHits) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { model.copySensitive(hit.address, "found address") }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("#${hit.index} · ${hit.path}", fontSize = 11.5.sp, color = colors.accent, fontWeight = FontWeight.SemiBold)
                        Text(hit.address, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddressRowCard(
    row: KwWalletModel.AddressRow,
    hideMode: Boolean,
    revealed: Boolean,
    onCopyAddress: () -> Unit,
    onToggleReveal: () -> Unit,
    onCopyPk: () -> Unit,
    onSavePk: () -> Unit,
) {
    val colors = LocalKwColors.current
    Surface(
        shape = RoundedCornerShape(colors.cardRadius),
        color = colors.bgCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border, RoundedCornerShape(colors.cardRadius)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("#${row.index}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = colors.text)
                Spacer(Modifier.width(8.dp))
                Text(row.path, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = colors.textMuted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.clickOrder != null) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(colors.brandLime),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("${row.clickOrder}", color = colors.brandNavy, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Address line + green Addr button
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = row.address,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onCopyAddress,
                    shape = RoundedCornerShape(colors.btnRadius),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.btnAddrBg, contentColor = Color.White),
                    modifier = Modifier.height(48.dp).testTag("copy_addr_${row.index}"),
                ) {
                    Text("Addr", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }

            // Private key line + red PK button
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = when {
                        hideMode -> "•••••••••••••••••••• (locked)"
                        revealed -> row.privateKey
                        else -> "Tap to reveal private key"
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = if (revealed && !hideMode) colors.danger else colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onToggleReveal() }
                        .padding(vertical = 8.dp),
                )
                Button(
                    onClick = onCopyPk,
                    enabled = !hideMode,
                    shape = RoundedCornerShape(colors.btnRadius),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.btnPkBg, contentColor = Color.White),
                    modifier = Modifier.height(48.dp).testTag("copy_pk_${row.index}"),
                ) {
                    Text("PK", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                }
            }
            if (revealed && !hideMode) {
                TextButton(onClick = onSavePk, modifier = Modifier.align(Alignment.End)) {
                    Text("Save to Saved Keys", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ExportBackupDialog(
    model: KwWalletModel,
    onPickRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalKwColors.current
    var pwd by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export & Backup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Encrypt backup with an optional password (AES-256-GCM + PBKDF2-SHA256):", fontSize = 12.5.sp, color = colors.textMuted)
                KwIncognitoInput(pwd, { pwd = it }, placeholder = "Password (optional)", isPassword = true)
                Button(
                    onClick = {
                        val folder = model.saveBackupFile(pwd.ifEmpty { null })
                        model.showToast(if (folder.isNotEmpty()) "Saved to $folder" else "Could not save file")
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(if (pwd.isNotEmpty()) "Save encrypted backup (.json)" else "Save backup (.json)")
                }
                OutlinedButton(
                    onClick = {
                        model.copySensitive(model.buildExportCsv(), "CSV addresses")
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Copy visible rows as CSV") }
                OutlinedButton(
                    onClick = onPickRestore,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Restore from backup file") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SavedKeysDialog(model: KwWalletModel, onDismiss: () -> Unit) {
    val colors = LocalKwColors.current
    var label by remember { mutableStateOf("") }
    var pk by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Saved keys (${model.savedKeys.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KwIncognitoInput(label, { label = it }, placeholder = "Label")
                KwIncognitoInput(pk, { pk = it }, placeholder = "Private key", monospace = true)
                Button(
                    onClick = {
                        if (pk.isNotBlank()) {
                            model.addSavedKey(label, model.currentNetwork, "", pk)
                            label = ""; pk = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Save key") }
                HorizontalDivider(color = colors.border)
                for (sk in model.savedKeys.take(8)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { model.copySensitive(sk.privateKey, sk.label) }) {
                            Text("${sk.label} (${sk.chain.uppercase()})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = colors.text)
                            Text(sk.address.ifEmpty { "Tap to copy key" }, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { model.deleteSavedKey(sk.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete key", tint = colors.danger)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ActivityLogDialog(model: KwWalletModel, onDismiss: () -> Unit) {
    val colors = LocalKwColors.current
    val arr = remember { model.store.loadActivityLog() }
    val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Activity (${arr.length()})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (arr.length() == 0) {
                    Text("No activity yet.", color = colors.textMuted, fontSize = 13.sp)
                } else {
                    for (i in 0 until minOf(arr.length(), 15)) {
                        val o = arr.optJSONObject(i) ?: continue
                        val ts = fmt.format(Date(o.optLong("t", 0L)))
                        Text("$ts · ${o.optString("a")} ${o.optString("d")}", fontSize = 12.sp, color = colors.text)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            TextButton(onClick = { model.store.clearActivityLog(); onDismiss() }) { Text("Clear", color = colors.danger) }
        },
    )
}

@Composable
private fun VerifyBuildDialog(onDismiss: () -> Unit) {
    val colors = LocalKwColors.current
    val ctx = LocalContext.current
    val certSha = remember(ctx) {
        try {
            val sig: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pi = ctx.packageManager.getPackageInfo(
                    ctx.packageName,
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
                )
                pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val pi = ctx.packageManager.getPackageInfo(
                    ctx.packageName,
                    android.content.pm.PackageManager.GET_SIGNATURES,
                )
                @Suppress("DEPRECATION")
                pi.signatures?.firstOrNull()?.toByteArray()
            }
            if (sig != null) app.kwallet.crypto.KwBytes.hex(app.kwallet.crypto.KwBytes.sha256(sig)).uppercase().chunked(2).joinToString(":")
            else "unavailable"
        } catch (_: Throwable) {
            "unavailable"
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Verify this build") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Kwallet v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})", fontWeight = FontWeight.Bold, color = colors.text)
                Text("Package: ${BuildConfig.APPLICATION_ID}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = colors.textMuted)
                Text("Network permission: NONE (removed in manifest)", fontSize = 12.5.sp, color = colors.btnAddrBg, fontWeight = FontWeight.SemiBold)
                Text("APK signing cert (SHA-256):", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.text)
                Text(certSha, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = colors.textMuted)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun AirGapResponseQrDialog(json: String, onDismiss: () -> Unit) {
    val obj = remember(json) { org.json.JSONObject(json) }
    val encoder = remember(obj) { KwUr.Encoder(obj, maxFragmentLen = 180) }
    var frame by remember(encoder) { mutableStateOf(encoder.nextPart()) }
    LaunchedEffect(encoder) {
        if (!encoder.isSinglePart) {
            while (true) {
                delay(320)
                frame = encoder.nextPart()
            }
        }
    }
    val bmp = remember(frame) { KwUr.makeQrBitmap(frame, 560) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan signed answer with Hwallet") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(bitmap = bmp.asImageBitmap(), contentDescription = "Signed response QR", modifier = Modifier.size(260.dp))
                Spacer(Modifier.height(8.dp))
                Text(
                    if (encoder.isSinglePart) "Signed payload (single QR)." else "Animated BC-UR QR (${encoder.seqLen} parts).",
                    fontSize = 12.sp,
                    color = LocalKwColors.current.textMuted,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

package app.kwallet.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kwallet.KwPinTries
import app.kwallet.KwTaLinkService
import app.kwallet.storage.KwStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Exact 1:1 opening launch screen: lime background (#DDF869), navy K coin spin, "Kwallet" wordmark.
 */
@Composable
fun KwSplashOverlay(
    onFinished: () -> Unit,
) {
    val colors = LocalKwColors.current
    val spin = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        spin.animateTo(360f, tween(durationMillis = 620, easing = FastOutSlowInEasing))
        delay(180)
        fade.animateTo(0f, tween(durationMillis = 220))
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(fade.value)
            .background(colors.brandLime)
            .clickable { onFinished() },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .graphicsLayer { rotationY = spin.value }
                    .clip(CircleShape)
                    .background(colors.brandNavy),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "K",
                    color = colors.brandLime,
                    fontSize = 46.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Kwallet",
                color = colors.brandNavy,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Offline Hardware Signer",
                color = colors.brandNavy.copy(alpha = 0.72f),
                fontSize = 13.sp,
            )
        }
    }
}

/**
 * Exact 1:1 App Lock screen (PIN / Passcode + Biometrics + KwPinTries backoff + Forgot PIN reset).
 */
@Composable
fun KwLockScreen(
    store: KwStore,
    bioAvailable: Boolean,
    onRequestBioUnlock: ((Boolean, String?) -> Unit) -> Unit,
    onUnlocked: () -> Unit,
    onWipeAll: () -> Unit,
) {
    val ctx = LocalContext.current
    val colors = LocalKwColors.current
    val scope = rememberCoroutineScope()

    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var waitMs by remember { mutableLongStateOf(0L) }
    var showForgot by remember { mutableStateOf(false) }

    fun refreshGate() {
        val g = JSONObject(KwPinTries.gateJson(ctx.applicationContext))
        waitMs = g.optLong("wait", 0L)
    }

    LaunchedEffect(Unit) {
        refreshGate()
        if (store.hasBiometric() && bioAvailable) {
            onRequestBioUnlock { ok, msg ->
                if (ok) {
                    KwPinTries.reset(ctx.applicationContext)
                    KwTaLinkService.emit("unlock")
                    onUnlocked()
                } else if (!msg.isNullOrEmpty() && msg != "pin" && msg != "cancel") {
                    err = msg
                }
            }
        }
    }

    LaunchedEffect(waitMs) {
        if (waitMs > 0) {
            delay(500)
            refreshGate()
        }
    }

    fun tryUnlock() {
        if (busy || pin.isEmpty()) return
        if (!KwPinTries.begin(ctx.applicationContext)) {
            refreshGate()
            err = "Too many tries. Wait before trying again."
            return
        }
        busy = true
        err = null
        val attempt = pin
        scope.launch {
            val res = withContext(Dispatchers.Default) { store.unlockPin(attempt) }
            busy = false
            when (res) {
                KwStore.UnlockResult.OK -> {
                    pin = ""
                    KwPinTries.reset(ctx.applicationContext)
                    KwTaLinkService.emit("unlock")
                    onUnlocked()
                }
                KwStore.UnlockResult.WRONG_PIN -> {
                    pin = ""
                    refreshGate()
                    err = if (waitMs > 0) "Wrong PIN. Wait ${(waitMs / 1000L) + 1}s." else "Wrong PIN or passcode"
                }
                KwStore.UnlockResult.TEE_ERROR -> {
                    err = "Secure hardware key unavailable on this device"
                }
                KwStore.UnlockResult.DATA_CORRUPT -> {
                    err = "Saved data could not be read. Restore a Backup"
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
            .statusBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 380.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.brandLime),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "Locked",
                    tint = colors.brandNavy,
                    modifier = Modifier.size(30.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text("Kwallet is locked", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = colors.text)
            Spacer(Modifier.height(6.dp))
            Text(
                "Enter your PIN or passcode to decrypt your seeds.",
                fontSize = 13.5.sp,
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))

            KwIncognitoInput(
                value = pin,
                onValueChange = { pin = it; err = null },
                placeholder = "PIN or passcode",
                isPassword = true,
                singleLine = true,
                onDone = { tryUnlock() },
                modifier = Modifier.testTag("lock_pin_input"),
            )

            if (busy) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (err != null) {
                Spacer(Modifier.height(10.dp))
                Text(err!!, color = colors.danger, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
            if (waitMs > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Locked out for ${(waitMs / 1000L) + 1}s",
                    color = colors.danger,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { tryUnlock() },
                enabled = !busy && waitMs <= 0 && pin.isNotEmpty(),
                shape = RoundedCornerShape(colors.btnRadius),
                colors = ButtonDefaults.buttonColors(containerColor = colors.brandNavy, contentColor = colors.brandLime),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("lock_unlock_button"),
            ) {
                Text("Unlock", fontWeight = FontWeight.Bold)
            }

            if (store.hasBiometric() && bioAvailable) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        onRequestBioUnlock { ok, msg ->
                            if (ok) {
                                KwPinTries.reset(ctx.applicationContext)
                                KwTaLinkService.emit("unlock")
                                onUnlocked()
                            } else if (!msg.isNullOrEmpty() && msg != "pin" && msg != "cancel") {
                                err = msg
                            }
                        }
                    },
                    shape = RoundedCornerShape(colors.btnRadius),
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("lock_bio_button"),
                ) {
                    Icon(Icons.Default.Fingerprint, contentDescription = "Unlock with biometrics", modifier = Modifier.size(20.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Use biometrics")
                }
            }

            Spacer(Modifier.height(18.dp))
            TextButton(onClick = { showForgot = !showForgot }) {
                Text("Forgot PIN?", color = colors.textMuted, fontSize = 13.sp)
            }

            if (showForgot) {
                Spacer(Modifier.height(8.dp))
                HoldAndYesResetCard(
                    title = "Erase Kwallet to reset PIN",
                    body = "Kwallet cannot recover a forgotten PIN. Erasing removes all stored seeds and pairings from this device.",
                    onConfirmed = onWipeAll,
                )
            }
        }
    }
}

/**
 * Exact 1:1 two-step destructive confirmation matching window.makeHoldConfirm (hold 2s, then type "yes").
 */
@Composable
fun HoldAndYesResetCard(
    title: String,
    body: String,
    onConfirmed: () -> Unit,
) {
    val colors = LocalKwColors.current
    var heldDone by remember { mutableStateOf(false) }
    var holding by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var yesText by remember { mutableStateOf("") }

    LaunchedEffect(holding) {
        if (holding && !heldDone) {
            val start = System.currentTimeMillis()
            while (holding && !heldDone) {
                val p = ((System.currentTimeMillis() - start) / 2000f).coerceIn(0f, 1f)
                progress = p
                if (p >= 1f) {
                    heldDone = true
                    holding = false
                    break
                }
                delay(30)
            }
        } else if (!heldDone) {
            progress = 0f
        }
    }

    Surface(
        shape = RoundedCornerShape(colors.cardRadius),
        color = colors.bgCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.danger.copy(alpha = 0.5f), RoundedCornerShape(colors.cardRadius)),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = colors.danger, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text(body, color = colors.textMuted, fontSize = 12.5.sp)
            Spacer(Modifier.height(12.dp))
            if (!heldDone) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(colors.btnRadius))
                        .background(colors.danger.copy(alpha = 0.14f))
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    holding = true
                                    tryAwaitRelease()
                                    holding = false
                                }
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.danger.copy(alpha = 0.25f * progress))
                    )
                    Text(
                        if (holding) "Keep holding (${((1f - progress) * 2f).toInt() + 1}s)…" else "Hold for 2 seconds",
                        color = colors.danger,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                    )
                }
            } else {
                Text("Type \"yes\" to erase:", color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                KwIncognitoInput(
                    value = yesText,
                    onValueChange = { yesText = it },
                    placeholder = "yes",
                    singleLine = true,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onConfirmed,
                    enabled = yesText.trim().equals("yes", ignoreCase = true),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = Color.White),
                    shape = RoundedCornerShape(colors.btnRadius),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text("Erase everything", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

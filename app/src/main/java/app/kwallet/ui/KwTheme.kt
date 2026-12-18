package app.kwallet.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Exact 1:1 color tokens from web/index.html (Light default, Dark, Material You, Sign Sheet hwpop-css).
 */
@Immutable
data class KwColors(
    val isDark: Boolean,
    val bg: Color,
    val bgCard: Color,
    val bgInput: Color,
    val border: Color,
    val text: Color,
    val textMuted: Color,
    val accent: Color,
    val danger: Color,
    val greyed: Color,
    val btnAddrBg: Color,
    val btnPkBg: Color,
    val brandLime: Color = Color(0xFFDDF869),
    val brandNavy: Color = Color(0xFF223348),
    val sheetBg: Color,
    val sheetCard: Color,
    val sheetAcc: Color,
    val sheetUp: Color,
    val sheetDn: Color,
    val cardRadius: Dp = 12.dp,
    val btnRadius: Dp = 10.dp,
)

val KwLightColors = KwColors(
    isDark = false,
    bg = Color(0xFFF8F9FA),
    bgCard = Color(0xFFFFFFFF),
    bgInput = Color(0xFFF1F3F4),
    border = Color(0xFFDADCE0),
    text = Color(0xFF202124),
    textMuted = Color(0xFF5F6368),
    accent = Color(0xFF1A73E8),
    danger = Color(0xFFD93025),
    greyed = Color(0xFF80868B),
    btnAddrBg = Color(0xFF188038),
    btnPkBg = Color(0xFFD93025),
    sheetBg = Color(0xFFF8F9FA),
    sheetCard = Color(0xFFFFFFFF),
    sheetAcc = Color(0xFF223348),
    sheetUp = Color(0xFF188038),
    sheetDn = Color(0xFFD93025),
)

val KwDarkColors = KwColors(
    isDark = true,
    bg = Color(0xFF0E1117),
    bgCard = Color(0xFF151B25),
    bgInput = Color(0xFF1D2532),
    border = Color(0xFF2A3446),
    text = Color(0xFFD9E2EF),
    textMuted = Color(0xFF8494AB),
    accent = Color(0xFFDDF869),
    danger = Color(0xFFF2665E),
    greyed = Color(0xFF5F6C85),
    btnAddrBg = Color(0xFF1A7A42),
    btnPkBg = Color(0xFFCF3F36),
    sheetBg = Color(0xFF0E1117),
    sheetCard = Color(0xFF151B25),
    sheetAcc = Color(0xFF5B8DEF),
    sheetUp = Color(0xFF34C77B),
    sheetDn = Color(0xFFF2665E),
)

val LocalKwColors = staticCompositionLocalOf { KwLightColors }

@Composable
fun KwTheme(
    themePref: String = "light", // "light" (default) | "dark" | "system"
    materialYou: Boolean = false,
    uiStyle: String = "og", // "og" | "m3" | "miuix"
    content: @Composable () -> Unit,
) {
    val dark = when (themePref) {
        "dark" -> true
        "system" -> isSystemInDarkTheme()
        else -> false
    }
    val ctx = LocalContext.current
    val base = if (dark) KwDarkColors else KwLightColors
    val cardR = when (uiStyle) {
        "m3" -> 16.dp
        "miuix" -> 18.dp
        else -> 12.dp
    }
    val btnR = when (uiStyle) {
        "m3" -> 20.dp
        "miuix" -> 14.dp
        else -> 10.dp
    }

    val m3Scheme = if (materialYou && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else if (dark) {
        darkColorScheme(
            primary = base.accent,
            onPrimary = base.brandNavy,
            background = base.bg,
            surface = base.bgCard,
            surfaceVariant = base.bgInput,
            onBackground = base.text,
            onSurface = base.text,
            onSurfaceVariant = base.textMuted,
            outline = base.border,
            error = base.danger,
        )
    } else {
        lightColorScheme(
            primary = base.accent,
            onPrimary = Color.White,
            background = base.bg,
            surface = base.bgCard,
            surfaceVariant = base.bgInput,
            onBackground = base.text,
            onSurface = base.text,
            onSurfaceVariant = base.textMuted,
            outline = base.border,
            error = base.danger,
        )
    }

    val kwColors = if (materialYou && Build.VERSION.SDK_INT >= 31) {
        base.copy(
            bg = m3Scheme.background,
            bgCard = m3Scheme.surface,
            bgInput = m3Scheme.surfaceVariant,
            border = m3Scheme.outlineVariant,
            text = m3Scheme.onBackground,
            textMuted = m3Scheme.onSurfaceVariant,
            accent = m3Scheme.primary,
            cardRadius = cardR,
            btnRadius = btnR,
        )
    } else {
        base.copy(cardRadius = cardR, btnRadius = btnR)
    }

    val shapes = Shapes(
        small = RoundedCornerShape(btnR),
        medium = RoundedCornerShape(cardR),
        large = RoundedCornerShape(cardR + 4.dp),
    )

    CompositionLocalProvider(LocalKwColors provides kwColors) {
        MaterialTheme(colorScheme = m3Scheme, shapes = shapes, content = content)
    }
}

/**
 * Offline synthesized sound effects matching WebAudio FX in web/index.html.
 * Plays only when the phone's ringer mode is NORMAL and sounds are not muted.
 */
object KwSound {
    fun play(ctx: Context, kind: String, muted: Boolean) {
        if (muted) return
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
            val (freq, durMs) = when (kind) {
                "gen" -> 660.0 to 55
                "copy" -> 880.0 to 40
                "ok" -> 784.0 to 80
                "err" -> 220.0 to 120
                else -> 520.0 to 28
            }
            Thread {
                try {
                    val sr = 22050
                    val n = (sr * durMs) / 1000
                    val pcm = ShortArray(n) { i ->
                        val t = i.toDouble() / sr
                        val env = exp(-t * 28.0)
                        (sin(2.0 * PI * freq * t) * env * 9000.0).toInt().toShort()
                    }
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(pcm.size * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build()
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    Thread.sleep(durMs.toLong() + 30L)
                    track.release()
                } catch (_: Throwable) {}
            }.start()
        } catch (_: Throwable) {}
    }
}

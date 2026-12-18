package app.kwallet.ui

import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.kwallet.KwSecure

/**
 * Incognito native text input for Kwallet (replaces KwWebView.kt's IME_FLAG_NO_PERSONALIZED_LEARNING).
 *
 * Sets EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, disables autocorrect/suggestions, marks the
 * view accessibility-sensitive via KwSecure.view(), and leaves paste completely untouched.
 */
@Composable
fun KwIncognitoInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    isPassword: Boolean = false,
    isNumeric: Boolean = false,
    monospace: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    onDone: (() -> Unit)? = null,
) {
    val colors = LocalKwColors.current
    val textArgb = colors.text.toArgb()
    val hintArgb = colors.textMuted.toArgb()
    val holder = remember { arrayOfNulls<String>(1) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .background(colors.bgInput, RoundedCornerShape(colors.btnRadius))
            .border(1.dp, colors.border, RoundedCornerShape(colors.btnRadius))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                EditText(ctx).apply {
                    KwSecure.view(this)
                    background = null
                    setPadding(0, 4, 0, 4)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (monospace) 13.5f else 14.5f)
                    if (monospace) typeface = Typeface.MONOSPACE
                    setTextColor(textArgb)
                    setHintTextColor(hintArgb)
                    hint = placeholder
                    this.isSingleLine = singleLine
                    if (!singleLine) {
                        this.minLines = minLines
                        this.maxLines = maxLines
                        gravity = Gravity.TOP or Gravity.START
                    }
                    inputType = when {
                        isNumeric && isPassword -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                        isNumeric -> InputType.TYPE_CLASS_NUMBER
                        isPassword -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        singleLine -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    }
                    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                        (if (singleLine) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_FLAG_NO_EXTRACT_UI)
                    if (onDone != null) {
                        setOnEditorActionListener { _, actionId, _ ->
                            if (actionId == EditorInfo.IME_ACTION_DONE) {
                                onDone()
                                true
                            } else false
                        }
                    }
                    holder[0] = value
                    setText(value)
                    setSelection(value.length)
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            val cur = s?.toString() ?: ""
                            if (cur != holder[0]) {
                                holder[0] = cur
                                onValueChange(cur)
                            }
                        }
                    })
                }
            },
            update = { et ->
                et.setTextColor(textArgb)
                et.setHintTextColor(hintArgb)
                et.hint = placeholder
                et.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                    (if (singleLine) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_FLAG_NO_EXTRACT_UI)
                if (et.text?.toString() != value) {
                    holder[0] = value
                    et.setText(value)
                    et.setSelection(value.length.coerceAtMost(et.text?.length ?: 0))
                }
            },
        )
    }
}

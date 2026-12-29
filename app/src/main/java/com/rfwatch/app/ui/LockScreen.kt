package com.rfwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.MathContext

/**
 * Lock screen that is a working calculator. Typing the PIN digits and pressing "=" unlocks
 * ([checkPin], run off the main thread); any other input simply calculates, so someone else opening "Calculator" sees an
 * ordinary calculator. It can't say that too many wrong PINs make it wait; the Discreet mode page does. [onBiometric] (if non-null) offers fingerprint / device-credential unlock.
 */
@Composable
fun CalculatorLockScreen(checkPin: (String) -> Boolean, onUnlocked: () -> Unit, onBiometric: (() -> Unit)?) {
    var calc by remember { mutableStateOf(CalcState()) }

    val scope = rememberCoroutineScope()

    fun press(k: String) {
        val typed = calc.raw
        calc = calc.press(k) // at once: a calculator that pauses or skips keys after "=" would look odd
        if (k == "=" && typed.isNotEmpty() && typed.all { it.isDigit() }) scope.launch {
            if (withContext(Dispatchers.Default) { checkPin(typed) }) { calc = CalcState(); onUnlocked() }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF1C1C1E))) {
        val compact = needsCompactKeys(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            Text(
                calc.display, color = Color.White, fontSize = if (compact) 32.sp else 56.sp, textAlign = TextAlign.End, maxLines = if (compact) 1 else 2,
                modifier = Modifier.fillMaxWidth().padding(bottom = if (compact) 4.dp else 16.dp),
            )
            val rows = listOf(
                listOf("C", "⌫", "%", "÷"), listOf("7", "8", "9", "×"), listOf("4", "5", "6", "−"),
                listOf("1", "2", "3", "+"), listOf("0", ".", "=", ""),
            )
            rows.forEach { row ->
                Row(if (compact) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { k ->
                        Box(if (compact) Modifier.weight(1f).fillMaxHeight().padding(vertical = 2.dp) else Modifier.weight(1f).aspectRatio(1.15f).padding(vertical = 5.dp)) {
                            if (k.isNotEmpty()) {
                                val op = k in setOf("÷", "×", "−", "+", "=")
                                Button(
                                    onClick = { press(k) },
                                    modifier = Modifier.fillMaxSize(),
                                    shape = RoundedCornerShape(50),
                                    contentPadding = if (compact) PaddingValues(0.dp) else ButtonDefaults.ContentPadding,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (op) Color(0xFFFF9F0A) else if (k in setOf("C", "⌫", "%")) Color(0xFFA5A5A5) else Color(0xFF333333),
                                        contentColor = if (k in setOf("C", "⌫", "%")) Color.Black else Color.White,
                                    ),
                                ) { Text(k, fontSize = if (compact) 20.sp else 26.sp) }
                            }
                        }
                    }
                }
            }
            if (onBiometric != null) {
                TextButton(onClick = onBiometric, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("•", color = Color(0xFF555555), fontSize = 20.sp) // deliberately inconspicuous
                }
            }
        }
    }
}

/**
 * Sized by width, the five key rows can be taller than the window (landscape, split screen) and "=" ends
 * up off it: no way to unlock. Allows for a two-line display and the biometric button; sizes in dp.
 */
internal fun needsCompactKeys(width: Float, height: Float, fontScale: Float): Boolean {
    val keyRows = (width - 32 - 30) / 4 / 1.15f * 5
    val display = 56 * 1.3f * 2 * fontScale + 16
    return keyRows + display + 48 + 32 > height
}

/** [raw] is exactly what was typed since the last clear / result; a digit right after "=" starts a new number. */
internal data class CalcState(val display: String = "0", val raw: String = "", val justEvaluated: Boolean = false) {
    fun press(k: String): CalcState = when (k) {
        "C" -> CalcState()
        // Editing the result makes it the current entry, so the next digit must not wipe it.
        "⌫" -> raw.dropLast(1).let { CalcState(it.ifEmpty { "0" }, it) }
        "=" -> (evaluate(raw) ?: "Error").let { CalcState(it, if (it == "Error") "" else it, justEvaluated = true) }
        else -> ((if (justEvaluated && k.first().isDigit()) "" else raw) + k).let { CalcState(it, it) }
    }
}

/** Left-to-right evaluation with × ÷ before + − ; returns a trimmed decimal string or null. */
internal fun evaluate(expr: String): String? = runCatching {
    if (expr.isBlank()) return "0"
    val tokens = Regex("(\\d+\\.?\\d*|\\.\\d+|[+−×÷%])").findAll(expr).map { it.value }.toMutableList()
    if (tokens.isEmpty()) return null
    // A leading minus belongs to the first number (e.g. carrying on from a negative result).
    if (tokens.size > 1 && tokens[0] == "−") { tokens[1] = "-" + tokens[1]; tokens.removeAt(0) }
    val mc = MathContext.DECIMAL64
    // Unary % : turn "n %" into n/100.
    var i = 0
    while (i < tokens.size) {
        if (tokens[i] == "%" && i > 0) { tokens[i - 1] = BigDecimal(tokens[i - 1]).divide(BigDecimal(100), mc).toPlainString(); tokens.removeAt(i) } else i++
    }
    fun pass(ops: Set<String>) {
        var j = 1
        while (j < tokens.size - 1) {
            val op = tokens[j]
            if (op in ops) {
                val a = BigDecimal(tokens[j - 1]); val b = BigDecimal(tokens[j + 1])
                val r = when (op) { "×" -> a.multiply(b, mc); "÷" -> a.divide(b, mc); "+" -> a.add(b, mc); else -> a.subtract(b, mc) }
                tokens[j - 1] = r.toPlainString(); tokens.removeAt(j); tokens.removeAt(j)
            } else j += 2
        }
    }
    pass(setOf("×", "÷")); pass(setOf("+", "−"))
    BigDecimal(tokens.first()).stripTrailingZeros().toPlainString().replace('-', '−')
}.getOrNull()

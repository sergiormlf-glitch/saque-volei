package app.saque.volei

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/* Cores do Saque (as mesmas do app web) */
object Cor {
    val NOITE = 0xFF0B1D33.toInt()
    val QUADRA = 0xFF12304F.toInt()
    val LINHA = 0xFF24527C.toInt()
    val REDE = 0xFFEEF3F7.toInt()
    val MUDO = 0xFF9FB3C8.toInt()
    val LARANJA = 0xFFF27F1B.toInt()
    val BOLA = 0xFFFFD23F.toInt()
    val PERIGO = 0xFFE5484D.toInt()
    val OK = 0xFF3DD68C.toInt()
    val VEU = 0xB30B1D33.toInt()
}

val CORES_TIMES = listOf(
    "Azul" to 0xFF1E6FD9.toInt(),
    "Vermelho" to 0xFFD7263D.toInt(),
    "Verde" to 0xFF1F9D55.toInt(),
    "Amarelo" to 0xFFE8B10E.toInt(),
    "Laranja" to 0xFFF27F1B.toInt(),
    "Roxo" to 0xFF7B3FC4.toInt(),
    "Branco" to 0xFFE9EEF2.toInt(),
    "Preto" to 0xFF2A2F36.toInt()
)

fun corDoTexto(fundo: Int): Int {
    val r = (fundo shr 16) and 0xFF
    val g = (fundo shr 8) and 0xFF
    val b = fundo and 0xFF
    return if (r * 0.299 + g * 0.587 + b * 0.114 > 170) Cor.NOITE else Cor.REDE
}

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

fun fundo(cor: Int, raio: Float, borda: Int = 0, corBorda: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(cor)
        cornerRadius = raio
        if (borda > 0) setStroke(borda, corBorda)
    }

fun Context.texto(
    t: String,
    tam: Float = 16f,
    cor: Int = Cor.REDE,
    negrito: Boolean = false,
    cond: Boolean = false
): TextView = TextView(this).apply {
    text = t
    textSize = tam
    setTextColor(cor)
    typeface = Typeface.create(if (cond) "sans-serif-condensed" else "sans-serif", if (negrito) Typeface.BOLD else Typeface.NORMAL)
}

fun Context.botao(
    t: String,
    cor: Int = Cor.QUADRA,
    corTexto: Int = Cor.REDE,
    tam: Float = 17f,
    acao: () -> Unit
): TextView = TextView(this).apply {
    text = t
    textSize = tam
    setTextColor(corTexto)
    gravity = Gravity.CENTER
    typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    background = fundo(cor, dp(12).toFloat())
    setPadding(dp(16), dp(10), dp(16), dp(10))
    minHeight = dp(48)
    isClickable = true
    isFocusable = true
    setOnClickListener { acao() }
}

fun Context.vertical(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.horizontal(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

fun lp(w: Int = MATCH, h: Int = WRAP, peso: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, peso)

fun LinearLayout.LayoutParams.margem(c: Context, todas: Int = 0, cima: Int = todas, baixo: Int = todas, esq: Int = todas, dir: Int = todas): LinearLayout.LayoutParams {
    setMargins(c.dp(esq), c.dp(cima), c.dp(dir), c.dp(baixo))
    return this
}

fun Context.aviso(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun View.some(v: Boolean) { visibility = if (v) View.GONE else View.VISIBLE }

fun tempo(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val ss = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%02d:%02d".format(m, ss)
}

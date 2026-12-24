package app.saque.volei

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.widget.ImageView
import androidx.core.content.res.ResourcesCompat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/* Cores do Saque: azul e amarelo de bola de vôlei */
object Cor {
    val NOITE = 0xFF05153A.toInt()      // fundo
    val QUADRA = 0xFF0D2A66.toInt()     // cartões
    val LINHA = 0xFF2B55A8.toInt()      // bordas
    val AZUL = 0xFF1254C8.toInt()       // azul vivo
    val REDE = 0xFFF4F7FF.toInt()       // texto
    val MUDO = 0xFFA9BCE4.toInt()       // texto de apoio
    val DESTAQUE = 0xFFFFD400.toInt()   // amarelo: ação principal e lances
    val ALERTA = 0xFFFFB02E.toInt()
    val PERIGO = 0xFFE5383B.toInt()
    val OK = 0xFF3DD68C.toInt()
    val VEU = 0xB305153A.toInt()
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

fun Context.letra(id: Int): Typeface = ResourcesCompat.getFont(this, id) ?: Typeface.DEFAULT

/* brilho ao tocar */
fun View.toque(raio: Int) {
    foreground = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, fundo(-1, context.dp(raio).toFloat()))
}

fun degrade(de: Int, ate: Int, raio: Float): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(de, ate)).apply { cornerRadius = raio }

/* a bola do Saque saindo pelo canto do cartão */
fun Context.bola(): ImageView = ImageView(this).apply {
    setImageResource(R.drawable.bola)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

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
    typeface = letra(if (cond) R.font.barlow_cond_extra else if (negrito) R.font.barlow_forte else R.font.barlow_media)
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
    typeface = letra(R.font.barlow_cond)
    background = fundo(cor, dp(14).toFloat())
    toque(14)
    setPadding(dp(16), dp(10), dp(16), dp(10))
    minHeight = dp(48)
    isClickable = true
    isFocusable = true
    setOnClickListener { acao() }
}

fun Context.vertical(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.horizontal(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }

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

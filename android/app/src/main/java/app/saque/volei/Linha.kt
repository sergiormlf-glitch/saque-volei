package app.saque.volei

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/* Faixa do tempo do jogo com as marcas: lances (laranja), pontos, fim de set e palma */
class Linha(c: Context) : View(c) {
    var jogo: Jogo? = null
    private val tinta = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(cv: Canvas) {
        super.onDraw(cv)
        val j = jogo ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        tinta.color = Cor.VEU
        cv.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, tinta)
        val inicio = j.partes.firstOrNull()?.inicio?.takeIf { it > 0 } ?: j.criado
        val agora = System.currentTimeMillis()
        val total = (agora - inicio).coerceAtLeast(60_000L).toFloat()
        val margem = h / 2
        fun x(hora: Long) = margem + (w - 2 * margem) * ((hora - inicio).coerceAtLeast(0) / total).coerceAtMost(1f)
        for (e in j.eventos) {
            val px = x(e.hora)
            when (e.tipo) {
                "ponto" -> { tinta.color = Cor.MUDO; cv.drawRect(px - 1.5f, h * 0.35f, px + 1.5f, h * 0.65f, tinta) }
                "fim_set" -> { tinta.color = Cor.REDE; cv.drawRect(px - 2f, h * 0.1f, px + 2f, h * 0.9f, tinta) }
                "palma" -> { tinta.color = Cor.OK; cv.drawCircle(px, h / 2, h * 0.22f, tinta) }
            }
        }
        tinta.color = Cor.DESTAQUE
        for (e in j.eventos) if (e.tipo == "lance") cv.drawCircle(x(e.hora), h / 2, h * 0.3f, tinta)
        tinta.color = Cor.PERIGO
        val pa = x(agora)
        cv.drawRect(pa - 2f, 0f, pa + 2f, h, tinta)
    }
}

/* linhas de terços e o centro, para enquadrar a quadra (não sai no vídeo) */
class Grade(c: Context) : View(c) {
    private val tinta = Paint().apply { color = 0x66FFFFFF; strokeWidth = c.dp(1).toFloat() }

    override fun onDraw(cv: Canvas) {
        super.onDraw(cv)
        // a imagem da câmera é 16:9, centralizada na tela
        val w = minOf(width.toFloat(), height * 16f / 9f)
        val h = w * 9f / 16f
        val x0 = (width - w) / 2
        val y0 = (height - h) / 2
        for (i in 1..2) {
            cv.drawLine(x0 + w * i / 3, y0, x0 + w * i / 3, y0 + h, tinta)
            cv.drawLine(x0, y0 + h * i / 3, x0 + w, y0 + h * i / 3, tinta)
        }
        val m = context.dp(10).toFloat()
        cv.drawLine(width / 2f - m, height / 2f, width / 2f + m, height / 2f, tinta)
        cv.drawLine(width / 2f, height / 2f - m, width / 2f, height / 2f + m, tinta)
    }
}

package app.saque.volei

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/* celular, outra câmera, lado a lado, no canto: a mesma cor no botão e na linha do tempo */
private val CORES_MODO = intArrayOf(Cor.AZUL, Cor.DESTAQUE, Cor.OK, Cor.MUDO)

/*
 * As duas imagens do mesmo momento, juntas, e a edição que vale para as duas:
 * escolher qual aparece em cada parte, câmera lenta, começo e fim.
 */
@OptIn(UnstableApi::class)
class DuploActivity : AppCompatActivity() {
    private lateinit var j: Jogo
    private var parte = 1
    private var ini = 0L        // trecho mostrado, no tempo da parte
    private var fim = 0L
    private lateinit var a: ExoPlayer
    private lateinit var b: ExoPlayer
    private lateinit var vistaA: FrameLayout
    private lateinit var vistaB: FrameLayout
    private lateinit var palco: FrameLayout
    private lateinit var barra: SeekBar
    private lateinit var tvTempo: TextView
    private lateinit var tvEstado: TextView
    private lateinit var btTocar: TextView
    private var anguloAtual = ""
    private var diferenca = 0L   // outro = tempo da parte + diferenca
    private lateinit var ed: Edicao
    private lateinit var faixa: Faixa
    private val botoesModo = ArrayList<TextView>()
    private lateinit var btLento: TextView
    private val passado = ArrayList<String>()   // para o Desfazer
    private var naTela = -1                      // imagem que está sendo mostrada agora
    private var ultimoAcerto = 0L
    private var saida: Montagem? = null
    private val relogio = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jogo = Repo.carregar(this, intent.getStringExtra("id") ?: "")
        parte = intent.getIntExtra("parte", 1)
        val p = jogo?.partes?.getOrNull(parte - 1)
        if (jogo == null || p == null || p.uri.isEmpty() || jogo.angulos.isEmpty()) { aviso("Vídeo não encontrado"); finish(); return }
        j = jogo
        ini = intent.getLongExtra("ini", 0L).coerceAtLeast(0)
        fim = intent.getLongExtra("fim", p.dur).coerceAtMost(p.dur.coerceAtLeast(1000))
        ed = j.edicao(parte, ini, fim) ?: Edicao(parte, ini, fim)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        a = ExoPlayer.Builder(this).build().apply { setSeekParameters(SeekParameters.EXACT) }
        b = ExoPlayer.Builder(this).build().apply { setSeekParameters(SeekParameters.EXACT); volume = 0f }
        montarTela()
        a.setMediaItem(MediaItem.fromUri(p.uri))
        a.prepare()
        a.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(tocando: Boolean) { btTocar.text = if (tocando) "❚❚" else "▶" }
            override fun onPlayerError(e: PlaybackException) = falhou("o vídeo do jogo")
        })
        b.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) = falhou("o vídeo da outra câmera")
        })
        irPara(ed.de)
        a.play()
    }

    private fun falhou(qual: String) {
        tvEstado.text = "Não consegui tocar $qual. Alguns celulares não tocam dois vídeos em 4K juntos; o vídeo continua salvo."
        tvEstado.visibility = View.VISIBLE
    }

    private fun montarTela() {
        val raiz = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        val col = vertical()
        palco = FrameLayout(this)
        vistaA = quadro(a)
        vistaB = quadro(b)
        palco.addView(vistaA)
        palco.addView(vistaB)
        palco.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or, ob -> if (r - l != or - ol || bt - t != ob - ot) palco.post { arrumar() } }
        col.addView(palco, lp(MATCH, 0, 1f))

        tvEstado = texto("", 13f, Cor.ALERTA, negrito = true).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(2), dp(8), dp(2)) }
        col.addView(tvEstado)
        val l1 = horizontal().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
        btTocar = botao("▶", Cor.DESTAQUE, Cor.NOITE, 18f) {
            if (a.isPlaying) a.pause() else { if (a.currentPosition >= ed.ate - 100 || a.currentPosition < ed.de) irPara(ed.de); a.play() }
        }
        l1.addView(btTocar, lp(dp(64), dp(44)))
        barra = SeekBar(this).apply {
            max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) { if (u) irPara(ini + (fim - ini) * p / 1000) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        l1.addView(barra, lp(0, WRAP, 1f))
        tvTempo = texto("", 14f, Cor.REDE, negrito = true)
        l1.addView(tvTempo)
        col.addView(l1)
        faixa = Faixa()
        col.addView(faixa, lp(MATCH, dp(12)).margem(this, esq = 92, dir = 92, cima = 2))
        fun fila(baixo: Int) = horizontal().apply { setPadding(dp(12), dp(6), dp(12), dp(baixo)); col.addView(this) }
        fun mais(l: LinearLayout, t: String, cor: Int = Cor.QUADRA, ct: Int = Cor.REDE, acao: () -> Unit) =
            botao(t, cor, ct, 14f, acao).also { it.setPadding(dp(2), dp(6), dp(2), dp(6)); it.maxLines = 1; l.addView(it, lp(0, dp(42), 1f).margem(this, esq = 3, dir = 3)) }
        // cada toque vale daqui para a frente, com o vídeo tocando ou parado
        val l2 = fila(0)
        for ((m, t) in listOf(VER_CELULAR to "Celular", VER_OUTRO to nomeOutro(), VER_LADO to "Lado a lado", VER_CANTO to "No canto"))
            botoesModo += mais(l2, t) { mudar { ed.marcar(a.currentPosition, modo = m) } }
        btLento = mais(l2, "Lento") { mudar { ed.marcar(a.currentPosition, lento = !ed.em(a.currentPosition).lento) } }
        val l3 = fila(8)
        mais(l3, "Começa aqui") { mudar { if (!ed.comecar(a.currentPosition)) aviso("O começo precisa ficar antes do fim") } }
        mais(l3, "Termina aqui") { mudar { if (!ed.terminar(a.currentPosition)) aviso("O fim precisa ficar depois do começo") } }
        mais(l3, "Trocar") { mudar { ed.trocado = !ed.trocado } }
        mais(l3, "Desfazer") { desfazer() }
        mais(l3, "Ajustar") { ajustar() }
        mais(l3, "Salvar", Cor.DESTAQUE, Cor.NOITE) { salvar() }
        raiz.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(raiz)
    }

    private fun nomeOutro() = if (j.angulos.any { it.lance != 0L || it.dur > 0 }) "Insta360" else "Outra câmera"

    /* toda edição passa por aqui: guarda no jogo e lembra como estava antes */
    private fun mudar(f: () -> Unit) {
        val antes = ed.json().toString()
        f()
        if (ed.json().toString() == antes) return
        passado += antes
        guardar()
    }

    private fun desfazer() {
        val x = passado.removeLastOrNull() ?: run { aviso("Nada para desfazer"); return }
        ed = Edicao.de(JSONObject(x))
        guardar()
    }

    private fun guardar() {
        val nova = Edicao.de(ed.json())
        Repo.mudar(this, j.id) { n ->
            n.edicoes.removeAll { it.parte == nova.parte && it.ini == nova.ini && it.fim == nova.fim }
            n.edicoes += nova
        }
        naTela = -1
        mostrar(a.currentPosition)
        faixa.invalidate()
    }

    /* põe na tela a imagem que a edição pede neste instante */
    private fun mostrar(t: Long) {
        val m = ed.em(t)
        val chave = m.modo * 4 + (if (m.lento) 2 else 0) + (if (ed.trocado) 1 else 0)
        if (chave == naTela) return
        naTela = chave
        arrumar()
        botoesModo.forEachIndexed { i, b -> pintar(b, i == m.modo, CORES_MODO[i]) }
        pintar(btLento, m.lento, Cor.REDE)
        val v = if (m.lento) 0.5f else 1f
        a.setPlaybackSpeed(v)
        b.setPlaybackSpeed(v)
    }

    private fun pintar(b: TextView, aceso: Boolean, cor: Int) {
        b.background = fundo(if (aceso) cor else Cor.QUADRA, dp(14).toFloat())
        b.setTextColor(if (aceso && cor != Cor.AZUL) Cor.NOITE else Cor.REDE)
    }

    /* a linha do tempo da edição: uma cor para cada imagem, risco branco na câmera lenta, escuro no que foi cortado */
    private inner class Faixa : View(this) {
        private val p = Paint()
        override fun onDraw(c: Canvas) {
            if (fim <= ini) return
            fun x(t: Long) = (t - ini).toFloat() / (fim - ini) * width
            p.color = Cor.LINHA
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            for (k in ed.pedacos()) {
                p.color = CORES_MODO[k.modo]
                c.drawRect(x(k.de), 0f, x(k.ate) - dp(1), height.toFloat(), p)
                if (k.lento) { p.color = Cor.REDE; c.drawRect(x(k.de), height * 0.35f, x(k.ate) - dp(1), height * 0.65f, p) }
            }
        }
    }

    /* um vídeo dentro de uma moldura 16:9, sem esticar a imagem */
    private fun quadro(p: ExoPlayer): FrameLayout {
        val tv = TextureView(this)
        val f = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()); addView(tv, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER)) }
        p.setVideoTextureView(tv)
        var prop = 16f / 9f
        fun medir() {
            if (f.width == 0) return
            val w = minOf(f.width.toFloat(), f.height * prop).toInt()
            tv.layoutParams = FrameLayout.LayoutParams(w, (w / prop).toInt(), Gravity.CENTER)
        }
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(s: androidx.media3.common.VideoSize) {
                if (s.width > 0 && s.height > 0) { prop = s.width * s.pixelWidthHeightRatio / s.height; f.post { medir() } }
            }
        })
        f.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or, ob -> if (r - l != or - ol || bt - t != ob - ot) f.post { medir() } }
        return f
    }

    private fun arrumar() {
        val w = palco.width
        val h = palco.height
        if (w == 0) return
        val um = if (ed.trocado) vistaB else vistaA
        val dois = if (ed.trocado) vistaA else vistaB
        when (ed.em(a.currentPosition).modo) {
            VER_LADO -> {
                um.layoutParams = FrameLayout.LayoutParams(w / 2 - dp(2), h, Gravity.START)
                dois.layoutParams = FrameLayout.LayoutParams(w / 2 - dp(2), h, Gravity.END)
                dois.bringToFront()
            }
            VER_CANTO -> {
                um.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
                dois.layoutParams = FrameLayout.LayoutParams(w * 3 / 10, w * 3 / 10 * 9 / 16, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(12), dp(12), 0) }
                dois.bringToFront()
            }
            else -> {
                // as duas continuam tocando: a que não aparece fica atrás
                vistaA.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
                vistaB.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
                (if (ed.em(a.currentPosition).modo == VER_OUTRO) vistaB else vistaA).bringToFront()
            }
        }
        palco.requestLayout()
    }

    /* escolhe o arquivo do outro ângulo que mostra este momento */
    private fun escolher(t: Long) {
        val an = j.ancora(parte, t, intent.getLongExtra("lance", 0L))
        val ang = j.angulos.find { it.uri == an?.angulo }
            ?: j.angulos.find { x -> x.ajuste != 0L && j.ancoras.none { it.angulo == x.uri } }
            ?: j.angulos.first()
        diferenca = (if (an != null) an.outroMs - an.tMs else 0L) + ang.ajuste
        tvEstado.text = if (an != null || ang.ajuste != 0L) "" else "Não consegui acertar este momento pelo som. Toque em Ajustar para acertar à mão."
        tvEstado.some(tvEstado.text.isEmpty())
        if (ang.uri != anguloAtual) {
            anguloAtual = ang.uri
            b.setMediaItem(MediaItem.fromUri(ang.uri))
            b.prepare()
        }
    }

    private fun irPara(t: Long) {
        a.seekTo(t)
        escolher(t)
        b.seekTo((t + diferenca).coerceAtLeast(0))
        ultimoAcerto = android.os.SystemClock.elapsedRealtime()
    }

    /* mantém os dois vídeos juntos: diferença pequena corrige na velocidade, grande corrige pulando */
    private var tocava = false
    private val tique = object : Runnable {
        override fun run() {
            val t = a.currentPosition
            if (a.isPlaying && t >= ed.ate) a.pause()
            mostrar(t)
            // ao pausar, põe os dois exatamente no mesmo instante: é quando se compara o lance quadro a quadro
            if (tocava && !a.playWhenReady) irPara(t)
            tocava = a.playWhenReady
            if (fim > ini) barra.progress = ((t - ini) * 1000 / (fim - ini)).toInt().coerceIn(0, 1000)
            tvTempo.text = "${tempo(t - ini)} / ${tempo(fim - ini)}"
            val agora = android.os.SystemClock.elapsedRealtime()
            if (a.isPlaying) escolher(t)
            val alvo = t + diferenca
            // antes do começo ou depois do fim do outro vídeo não há o que mostrar
            val dentro = alvo >= 0 && (b.duration <= 0 || alvo < b.duration)
            vistaB.alpha = if (dentro) 1f else 0.25f
            val tocar = a.isPlaying && dentro
            if (b.playWhenReady != tocar) b.playWhenReady = tocar
            if (dentro && b.playbackState == Player.STATE_READY) {
                val erro = b.currentPosition - alvo
                if (abs(erro) > 400 && agora - ultimoAcerto > 1500) { b.seekTo(alvo); ultimoAcerto = agora }
                else if (tocar) {
                    val v = (if (ed.em(t).lento) 0.5f else 1f) * (if (abs(erro) < 20) 1f else if (erro > 0) 0.94f else 1.06f)
                    if (abs(b.playbackParameters.speed - v) > 0.001f) b.setPlaybackSpeed(v)
                }
            }
            relogio.postDelayed(this, 100)
        }
    }

    override fun onStart() { super.onStart(); if (::tvTempo.isInitialized) relogio.post(tique) }

    override fun onStop() {
        relogio.removeCallbacks(tique)
        if (::a.isInitialized) { a.pause(); b.pause() }
        super.onStop()
    }

    override fun onDestroy() {
        saida?.cancelar()
        if (::a.isInitialized) { a.release(); b.release() }
        super.onDestroy()
    }

    /* acerto à mão, para quando o som não basta ou para tirar um restinho de diferença */
    private fun ajustar() {
        val passos = longArrayOf(-10_000, -1_000, -100, -30, 30, 100, 1_000, 10_000)
        val linhas = vertical().apply { setPadding(dp(16), dp(8), dp(16), 0) }
        linhas.addView(texto("O outro vídeo está atrasado? Toque em +. Adiantado? Toque em −.", 14f, Cor.MUDO))
        val l = horizontal()
        for (ms in passos) l.addView(botao((if (ms > 0) "+" else "−") + (if (abs(ms) >= 1000) "${abs(ms) / 1000}s" else "0,${if (abs(ms) == 100L) "1" else "03"}"), Cor.QUADRA, tam = 14f) {
            val ang = j.angulos.find { it.uri == anguloAtual } ?: return@botao
            ang.ajuste += ms
            Repo.mudar(this, j.id) { n -> 
                n.angulos.find { it.uri == ang.uri }?.ajuste = ang.ajuste
                // os vídeos montados com o acerto antigo precisam ser montados de novo
                n.eventos.forEach { e -> if (e.juntos.isNotEmpty() && n.ancora(e.parte, e.tVideo)?.angulo == ang.uri) e.juntos = "" }
            }
            irPara(a.currentPosition)
        }.also { it.setPadding(0, dp(8), 0, dp(8)) }, lp(0, dp(48), 1f).margem(this, todas = 2))
        linhas.addView(l)
        AlertDialog.Builder(this).setTitle("Ajustar o outro ângulo").setView(linhas).setPositiveButton("Pronto", null).show().window?.apply {
            setDimAmount(0f); setGravity(Gravity.BOTTOM)
        }
    }

    /* ---------- salvar um vídeo só, com os dois ângulos ---------- */

    private fun salvar() {
        if (saida != null) { aviso("Já estou salvando um vídeo"); return }
        a.pause()
        val centro = a.currentPosition
        // parte inteira sem edição: salva 30 s em volta de onde parou
        val x = if (ed.ate - ed.de > 90_000 && !ed.mexida) Edicao(parte, ini, fim).apply {
            marcar(ini, modo = ed.em(centro).modo)
            de = (centro - 15_000).coerceAtLeast(ini)
            ate = (de + 30_000).coerceAtMost(fim)
            trocado = ed.trocado
        } else ed
        escolher((x.de + x.ate) / 2)
        val dura = Montagem.duracao(this, anguloAtual)
        val ps = x.pedacos(-diferenca, if (dura > 0) dura - diferenca else Long.MAX_VALUE)
        if (ps.sumOf { it.dura } < 1_000) { aviso("As duas câmeras não filmaram este trecho juntas"); return }
        if (ps.first().de > x.de + 500 || ps.last().ate < x.ate - 500) aviso("Salvando só a parte que as duas câmeras filmaram")
        val plano = Plano(j.partes[parte - 1].uri, anguloAtual, diferenca, ps, x.trocado)
        val lance = intent.getLongExtra("lance", 0L)
        val tmp = File(cacheDir, "duplo.mp4")
        val d = AlertDialog.Builder(this).setTitle("Montando o vídeo").setMessage("0%").setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> saida?.cancelar(); saida = null }.show()
        saida = Montagem(this, plano, tmp, { d.setMessage("$it%") }) { erro ->
            saida = null
            if (erro != null) { d.dismiss(); tmp.delete(); mostrarErro(erro); return@Montagem }
            Thread {
                val u = runCatching { Montagem.paraGaleria(this, tmp, j.nomeArquivo(parte) + "_2angulos_" + System.currentTimeMillis() % 1_000_000) }.getOrNull()
                if (u != null && lance != 0L) Repo.mudar(applicationContext, j.id) { n -> n.eventos.find { it.id == lance }?.juntos = u.toString() }
                tmp.delete()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    d.dismiss()
                    if (u == null) mostrarErro("não consegui gravar na galeria") else oferecer(u)
                }
            }.start()
        }.also { it.comecar() }
    }

    private fun mostrarErro(e: String) {
        AlertDialog.Builder(this).setTitle("Não consegui salvar").setMessage("Os vídeos originais continuam iguais.\n\nMotivo: $e").setPositiveButton("Entendi", null).show()
    }

    private fun oferecer(u: Uri) {
        AlertDialog.Builder(this).setTitle("Vídeo salvo").setMessage("Está na galeria, em Movies/Saque/Dois angulos.")
            .setPositiveButton("Enviar") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, u)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Enviar vídeo"))
            }.setNegativeButton("Fechar", null).show()
    }
}

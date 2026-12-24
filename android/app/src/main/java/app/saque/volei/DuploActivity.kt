package app.saque.volei

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import java.io.File
import kotlin.math.abs

/* Os dois ângulos do mesmo momento, juntos na tela: lado a lado ou um pequeno no canto */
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
    private lateinit var btAcerto: TextView
    private var anguloAtual = ""
    private var diferenca = 0L   // outro = tempo da parte + diferenca
    private var ladoALado = true
    private var trocado = false
    private var velocidade = 1f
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
        })
        irPara(ini)
        a.play()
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
        btTocar = botao("▶", Cor.DESTAQUE, Cor.NOITE, 18f) { if (a.isPlaying) a.pause() else { if (a.currentPosition >= fim - 100) irPara(ini); a.play() } }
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
        val l2 = horizontal().apply { setPadding(dp(12), dp(6), dp(12), dp(10)) }
        fun mais(t: String, cor: Int = Cor.QUADRA, ct: Int = Cor.REDE, acao: () -> Unit) =
            botao(t, cor, ct, 15f, acao).also { it.setPadding(dp(4), dp(8), dp(4), dp(8)); l2.addView(it, lp(0, dp(44), 1f).margem(this, esq = 3, dir = 3)) }
        mais("Trocar") { trocado = !trocado; arrumar() }
        var btModo: TextView? = null
        btModo = mais("No canto") { ladoALado = !ladoALado; btModo?.text = if (ladoALado) "No canto" else "Lado a lado"; arrumar() }
        var btVel: TextView? = null
        btVel = mais("Lento ½") {
            velocidade = if (velocidade == 1f) 0.5f else 1f
            btVel?.text = if (velocidade == 1f) "Lento ½" else "Normal"
            a.setPlaybackSpeed(velocidade); b.setPlaybackSpeed(velocidade)
        }
        btAcerto = mais("Ajustar") { ajustar() }
        mais("Salvar", Cor.DESTAQUE, Cor.NOITE) { salvar() }
        col.addView(l2)
        raiz.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(raiz)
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
        val um = if (trocado) vistaB else vistaA
        val dois = if (trocado) vistaA else vistaB
        if (ladoALado) {
            um.layoutParams = FrameLayout.LayoutParams(w / 2 - dp(2), h, Gravity.START)
            dois.layoutParams = FrameLayout.LayoutParams(w / 2 - dp(2), h, Gravity.END)
        } else {
            um.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            dois.layoutParams = FrameLayout.LayoutParams(w * 3 / 10, w * 3 / 10 * 9 / 16, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(12), dp(12), 0) }
        }
        dois.bringToFront()
        palco.requestLayout()
    }

    /* escolhe o arquivo do outro ângulo que mostra este momento */
    private fun escolher(t: Long) {
        val an = j.ancora(parte, t)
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
            if (a.isPlaying && t >= fim) a.pause()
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
                    val v = velocidade * (if (abs(erro) < 20) 1f else if (erro > 0) 0.94f else 1.06f)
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
            Repo.mudar(this, j.id) { n -> n.angulos.find { it.uri == ang.uri }?.ajuste = ang.ajuste }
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
        // trecho longo (a parte inteira): salva 30 s em volta de onde parou
        val de = if (fim - ini > 90_000) (centro - 15_000).coerceAtLeast(ini) else ini
        val ate = if (fim - ini > 90_000) (de + 30_000).coerceAtMost(fim) else fim
        escolher((de + ate) / 2)
        if (de + diferenca < 0) { aviso("O outro ângulo ainda não tinha começado neste trecho"); return }
        if (b.duration > 0 && ate + diferenca > b.duration) { aviso("O outro ângulo termina antes deste trecho"); return }
        val primeiro = Uri.parse(j.partes[parte - 1].uri) to de
        val segundo = Uri.parse(anguloAtual) to de + diferenca
        val tmp = File(cacheDir, "duplo.mp4")
        val d = AlertDialog.Builder(this).setTitle("Salvando os dois ângulos").setMessage("0%").setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> saida?.cancelar(); saida = null }.show()
        saida = Montagem(this, primeiro, segundo, ate - de, ladoALado, trocado, tmp, { d.setMessage("$it%") }) { erro ->
            saida = null
            if (erro != null) { d.dismiss(); tmp.delete(); mostrarErro(erro); return@Montagem }
            Thread {
                val u = runCatching { paraGaleria(tmp) }.getOrNull()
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

    private fun paraGaleria(f: File): Uri? {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, j.nomeArquivo(parte) + "_2angulos_" + System.currentTimeMillis() % 1_000_000 + ".mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Saque/Dois angulos")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val u = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        try {
            contentResolver.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        } catch (e: Exception) {
            contentResolver.delete(u, null, null)
            throw e
        }
        contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return u
    }

    private fun oferecer(u: Uri) {
        AlertDialog.Builder(this).setTitle("Vídeo salvo").setMessage("Está na galeria, em Movies/Saque/Dois angulos.")
            .setPositiveButton("Enviar") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, u)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Enviar vídeo"))
            }.setNegativeButton("Fechar", null).show()
    }
}

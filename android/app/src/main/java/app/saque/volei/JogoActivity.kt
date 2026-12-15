package app.saque.volei

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/* Revisão do jogo: vídeos, lances e a planilha para a edição */
class JogoActivity : AppCompatActivity() {
    private lateinit var j: Jogo
    private var csvUri: Uri? = null
    private var cortando = false
    private var tvCortes: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jogo = Repo.carregar(this, intent.getStringExtra("id") ?: "")
        if (jogo == null) { aviso("Jogo não encontrado"); finish(); return }
        j = jogo
        montar()
        gerarCortes()
    }

    /* cria os vídeos curtos dos lances (30 s antes + 3 s depois), um por um, em segundo plano */
    private fun gerarCortes() {
        val faltam = Cortes.faltando(j)
        if (faltam == 0 || cortando) return
        cortando = true
        val id = j.id
        Thread {
            val novo = Cortes.gerar(applicationContext, id) { f, t ->
                runOnUiThread { tvCortes?.text = "Preparando os vídeos dos lances: ${f} de ${t}…" }
            }
            runOnUiThread {
                cortando = false
                if (!isFinishing && !isDestroyed) {
                    if (novo != null) j = novo
                    montar()
                    val sobra = Cortes.faltando(j)
                    aviso(if (sobra == 0) "Vídeos dos lances prontos em Movies/Saque/Lances" else "Fiz ${faltam - sobra} de $faltam vídeos de lances")
                }
            }
        }.start()
    }

    private fun montar() {
        val col = vertical().apply { setPadding(dp(18), dp(18), dp(18), dp(32)) }
        val topo = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        topo.addView(botao("←", Cor.NOITE, tam = 24f) { finish() })
        topo.addView(texto(j.nome, 24f, Cor.REDE, negrito = true, cond = true), lp(0, WRAP, 1f).margem(this, esq = 8))
        col.addView(topo)
        col.addView(texto("${j.nomeEsporte} · ${j.modo} · código #${j.codigo}", 14f, Cor.MUDO))

        if (!j.extra) {
            val pl = vertical().apply {
                background = fundo(Cor.QUADRA, dp(14).toFloat())
                setPadding(dp(16), dp(12), dp(16), dp(12))
                gravity = Gravity.CENTER
            }
            pl.addView(texto("${j.times[0]}  ${j.sets[0]} x ${j.sets[1]}  ${j.times[1]}", 22f, Cor.REDE, negrito = true, cond = true).apply { gravity = Gravity.CENTER })
            val parciais = (j.parciais + if (j.pts[0] + j.pts[1] > 0) listOf("${j.pts[0]}x${j.pts[1]}") else emptyList()).joinToString("  ·  ")
            if (parciais.isNotEmpty()) pl.addView(texto(parciais, 15f, Cor.MUDO).apply { gravity = Gravity.CENTER })
            col.addView(pl, lp().margem(this, cima = 14))
        }

        val acoes = horizontal()
        acoes.addView(botao("Salvar planilha", Cor.LARANJA, Cor.NOITE, 16f) { salvarCsv(false) }, lp(0, dp(52), 1f).margem(this, dir = 6))
        acoes.addView(botao("Enviar planilha", Cor.QUADRA, tam = 16f) { salvarCsv(true) }, lp(0, dp(52), 1f).margem(this, esq = 6))
        col.addView(acoes, lp().margem(this, cima = 14))
        col.addView(texto("A planilha tem a hora de cada lance em cada vídeo, com 30 segundos antes e 3 depois.", 13f, Cor.MUDO).apply { setPadding(0, dp(6), 0, 0) })

        col.addView(texto("Vídeos (${j.partes.size})", 16f, Cor.MUDO, negrito = true).apply { setPadding(0, dp(20), 0, dp(6)) })
        if (j.partes.isEmpty()) col.addView(texto("Nenhum vídeo gravado neste jogo.", 15f, Cor.MUDO))
        j.partes.forEachIndexed { i, p ->
            val c = cartao()
            c.addView(texto("Parte ${i + 1} · ${tempo(p.dur)}", 17f, Cor.REDE, negrito = true))
            c.addView(texto(p.nome, 12f, Cor.MUDO))
            if (p.erro.isNotEmpty()) c.addView(texto(if (p.uri.isEmpty()) "Não foi salva: ${p.erro}" else "Salva, com aviso: ${p.erro}", 12f, Cor.BOLA))
            if (p.uri.isNotEmpty()) c.setOnClickListener { abrirVideo(p, null) }
            col.addView(c, lp().margem(this, baixo = 8))
        }

        val lances = j.eventos.filter { it.tipo == "lance" }.sortedBy { it.hora }
        col.addView(texto("Lances (${lances.size})", 16f, Cor.MUDO, negrito = true).apply { setPadding(0, dp(20), 0, dp(6)) })
        if (lances.isEmpty()) col.addView(texto("Nenhum lance marcado.", 15f, Cor.MUDO))
        else {
            val tv = texto(if (cortando) "Preparando os vídeos dos lances…" else "Cada lance vira um vídeo curto com os 30 segundos antes do toque, na pasta Movies/Saque/Lances.", 13f, if (cortando) Cor.BOLA else Cor.MUDO)
            tvCortes = tv
            col.addView(tv, lp().margem(this, baixo = 8))
        }
        lances.forEachIndexed { i, e ->
            val c = cartao()
            val onde = if (e.parte > 0) "Parte ${e.parte} · ${tempo(e.tVideo)}" else "fora da gravação"
            c.addView(texto("${i + 1}. $onde", 17f, Cor.REDE, negrito = true))
            if (!j.extra) c.addView(texto("${e.set}º set · placar ${e.placar}", 13f, Cor.MUDO))
            val p = j.partes.getOrNull(e.parte - 1)
            if (e.corte.isNotEmpty()) {
                c.addView(texto("▶ Ver o vídeo do lance", 14f, Cor.LARANJA, negrito = true))
                c.setOnClickListener { abrirUri(Uri.parse(e.corte)) }
            } else if (p != null && p.uri.isNotEmpty()) c.setOnClickListener { abrirVideo(p, e) }
            col.addView(c, lp().margem(this, baixo = 8))
        }

        col.addView(botao("Apagar este jogo da lista", Cor.NOITE, Cor.PERIGO, 15f) { apagar() }, lp().margem(this, cima = 24))
        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun cartao(): LinearLayout = vertical().apply {
        background = fundo(Cor.QUADRA, dp(12).toFloat())
        setPadding(dp(14), dp(10), dp(14), dp(10))
        isClickable = true
    }

    private fun abrirVideo(p: Parte, e: Evento?) {
        if (e != null) aviso("O lance está em ${tempo((e.tVideo - PRE).coerceAtLeast(0))} a ${tempo(e.tVideo + POS)}")
        abrirUri(Uri.parse(p.uri))
    }

    private fun abrirUri(u: Uri) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(u, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(i) }.onFailure { aviso("Não achei um app para abrir o vídeo. Ele está na galeria, em Movies/Saque.") }
    }

    private fun salvarCsv(enviar: Boolean) {
        val uri = csvUri ?: run {
            val nome = j.nomeArquivo(0).replace("_parte0", "") + "_lances.csv"
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, nome)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Saque")
            }
            val u = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            if (u == null) { aviso("Não consegui salvar a planilha"); return }
            csvUri = u
            u
        }
        val ok = runCatching {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(("﻿" + csv(j)).toByteArray(Charsets.UTF_8)) } != null
        }.getOrDefault(false)
        if (!ok) { aviso("Não consegui salvar a planilha"); return }
        if (enviar) {
            val s = Intent(Intent.ACTION_SEND)
                .setType("text/csv")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Lances: ${j.nome}")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(s, "Enviar planilha de lances"))
        } else {
            aviso("Planilha salva em Download/Saque")
        }
    }

    private fun apagar() {
        AlertDialog.Builder(this)
            .setTitle("Apagar da lista?")
            .setMessage("Some só o placar e os lances deste jogo. Os vídeos continuam na galeria.")
            .setPositiveButton("Apagar") { _, _ -> Repo.apagar(this, j.id); finish() }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}

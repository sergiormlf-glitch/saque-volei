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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/* Revisão do jogo: vídeos, lances e a planilha para a edição */
class JogoActivity : AppCompatActivity() {
    private lateinit var j: Jogo
    private var csvUri: Uri? = null
    private var cortando = false
    private var tvCortes: TextView? = null
    private var rolagem: ScrollView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jogo = Repo.carregar(this, intent.getStringExtra("id") ?: "")
        if (jogo == null) { aviso("Jogo não encontrado"); finish(); return }
        j = jogo
        montar()
        gerarCortes()
        acertarAngulos()
        if (savedInstanceState == null && intent.getBooleanExtra("trazer", false) && j.externas.any { !it.completa }) perguntarTrazer()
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
        topo.addView(botao("←", Cor.NOITE, tam = 24f) { finish() }.apply { contentDescription = "Voltar" })
        topo.addView(texto(j.nome, 24f, Cor.REDE, negrito = true, cond = true), lp(0, WRAP, 1f).margem(this, esq = 8))
        col.addView(topo)
        col.addView(texto("${j.nomeEsporte} · ${j.modo} · código #${j.codigo}", 14f, Cor.MUDO))

        if (!j.extra) {
            val pl = vertical().apply {
                background = degrade(Cor.AZUL, Cor.QUADRA, dp(20).toFloat())
                setPadding(dp(16), dp(12), dp(16), dp(12))
                gravity = Gravity.CENTER
            }
            pl.addView(texto("${j.times[0]}  ${j.sets[0]} x ${j.sets[1]}  ${j.times[1]}", 28f, Cor.REDE, cond = true).apply { gravity = Gravity.CENTER })
            val parciais = (j.parciais + if (j.pts[0] + j.pts[1] > 0) listOf("${j.pts[0]}x${j.pts[1]}") else emptyList()).joinToString("  ·  ")
            if (parciais.isNotEmpty()) pl.addView(texto(parciais, 15f, Cor.MUDO).apply { gravity = Gravity.CENTER })
            col.addView(pl, lp().margem(this, cima = 14))
        }

        if (j.extra) {
            col.addView(botao("Enviar os vídeos para o celular principal", Cor.DESTAQUE, Cor.NOITE, 18f) { enviarVideos() }, lp(MATCH, dp(56)).margem(this, cima = 14))
            col.addView(texto("Escolha Quick Share: funciona sem internet, com os celulares perto um do outro. No principal, abra o jogo e toque em Juntar outro ângulo.", 14f, Cor.MUDO).apply { setPadding(0, dp(6), 0, 0) })
        } else montarAngulos(col)

        val acoes = horizontal()
        acoes.addView(botao("Salvar planilha", Cor.QUADRA, tam = 16f) { salvarCsv(false) }, lp(0, dp(52), 1f).margem(this, dir = 6))
        acoes.addView(botao("Enviar planilha", Cor.QUADRA, tam = 16f) { salvarCsv(true) }, lp(0, dp(52), 1f).margem(this, esq = 6))
        col.addView(acoes, lp().margem(this, cima = 14))
        col.addView(texto("A planilha tem a hora de cada lance em cada vídeo, com 30 segundos antes e 3 depois.", 13f, Cor.MUDO).apply { setPadding(0, dp(6), 0, 0) })

        col.addView(texto("Vídeos (${j.partes.size})", 16f, Cor.MUDO, negrito = true).apply { setPadding(0, dp(20), 0, dp(6)) })
        if (j.partes.isEmpty()) col.addView(texto("Nenhum vídeo gravado neste jogo.", 15f, Cor.MUDO))
        j.partes.forEachIndexed { i, p ->
            val c = cartao()
            c.addView(texto("Parte ${i + 1} · ${tempo(p.dur)}", 17f, Cor.REDE, negrito = true))
            c.addView(texto(p.nome, 12f, Cor.MUDO))
            if (p.erro.isNotEmpty()) c.addView(texto(if (p.uri.isEmpty()) "Não foi salva: ${p.erro}" else "Salva, com aviso: ${p.erro}", 12f, Cor.ALERTA))
            if (p.uri.isNotEmpty()) {
                c.setOnClickListener { abrirVideo(p, null) }
                if (j.angulos.isNotEmpty()) c.addView(botao("Editar as 2 imagens", Cor.AZUL, tam = 15f) { abrirDuplo(i + 1, 0, p.dur) }, lp(WRAP, WRAP).margem(this, cima = 8))
            }
            col.addView(c, lp().margem(this, baixo = 8))
        }

        val lances = j.eventos.filter { it.tipo == "lance" }.sortedBy { it.hora }
        col.addView(texto("Lances (${lances.size})", 16f, Cor.MUDO, negrito = true).apply { setPadding(0, dp(20), 0, dp(6)) })
        if (lances.isEmpty()) col.addView(texto("Nenhum lance marcado.", 15f, Cor.MUDO))
        else {
            val tv = texto(if (cortando) "Preparando os vídeos dos lances…" else "Cada lance vira um vídeo curto com os 30 segundos antes do toque, na pasta Movies/Saque/Lances. A câmera lenta mostra os 10 segundos finais.", 13f, if (cortando) Cor.ALERTA else Cor.MUDO)
            tvCortes = tv
            col.addView(tv, lp().margem(this, baixo = 8))
        }
        if (!j.extra && !cortando && lances.any { it.corte.isNotEmpty() })
            col.addView(botao("Melhores momentos, com placar", Cor.DESTAQUE, Cor.NOITE, 17f) { fazerMelhores() }, lp(MATCH, dp(50)).margem(this, baixo = 10))
        lances.forEachIndexed { i, e ->
            val c = cartao()
            val onde = if (e.parte > 0) "Parte ${e.parte} · ${tempo(e.tVideo)}" else "fora da gravação"
            c.addView(texto("${i + 1}. $onde", 17f, Cor.REDE, negrito = true))
            if (!j.extra) c.addView(texto("${e.set}º set · placar ${e.placar}", 13f, Cor.MUDO))
            val p = j.partes.getOrNull(e.parte - 1)
            if (p != null && p.uri.isNotEmpty()) {
                val bs = horizontal()
                fun bt(t: String, cor: Int, ct: Int, acao: () -> Unit) = bs.addView(
                    botao(t, cor, ct, 15f, acao).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) }, lp(0, dp(48), 1f).margem(this, esq = 3, dir = 3))
                if (e.corte.isNotEmpty()) bt("▶ Normal", Cor.DESTAQUE, Cor.NOITE) { abrirUri(Uri.parse(e.corte)) }
                else c.setOnClickListener { abrirVideo(p, e) }
                when {
                    e.corteLento == SEM_LENTA -> c.addView(texto("Sem câmera lenta: este vídeo não foi gravado a 60 quadros.", 13f, Cor.ALERTA))
                    e.corteLento.isNotEmpty() -> bt("▶ Câmera lenta", Cor.REDE, Cor.QUADRA) { abrirUri(Uri.parse(e.corteLento)) }
                    !e.lenta -> bt("Criar lenta", Cor.LINHA, Cor.REDE) { criarLenta(e) }
                }
                c.addView(bs, lp().margem(this, cima = 8))
                if (j.angulos.isNotEmpty()) {
                    val bd = horizontal()
                    fun bt3(t: String, cor: Int, ct: Int, acao: () -> Unit) = bd.addView(botao(t, cor, ct, 15f, acao).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) }, lp(0, dp(48), 1f).margem(this, esq = 3, dir = 3))
                    bt3("Editar as 2 imagens", Cor.AZUL, Cor.REDE) { j.trechoDo(e).let { (x, y) -> abrirDuplo(e.parte, x, y, e.id) } }
                    if (e.juntos.isNotEmpty()) bt3("▶ As 2 juntas", Cor.OK, Cor.NOITE) { abrirUri(Uri.parse(e.juntos)) }
                    c.addView(bd, lp().margem(this, cima = 6))
                }
                j.angulos.find { it.lance == e.id }?.let { a ->
                    val bi = horizontal()
                    fun bt2(t: String, u: String) = bi.addView(botao(t, Cor.LINHA, Cor.REDE, 15f) { abrirUri(Uri.parse(u)) }.apply { setPadding(dp(4), dp(8), dp(4), dp(8)) }, lp(0, dp(48), 1f).margem(this, esq = 3, dir = 3))
                    bt2("▶ Insta360", a.uri)
                    if (a.lenta.isNotEmpty()) bt2("▶ Insta360 lenta", a.lenta)
                    c.addView(bi, lp().margem(this, cima = 6))
                }
            }
            col.addView(c, lp().margem(this, baixo = 8))
        }

        col.addView(botao("Apagar este jogo da lista", Cor.NOITE, Cor.PERIGO, 15f) { apagar() }, lp().margem(this, cima = 24))
        // volta para o mesmo lugar da lista depois de ver um vídeo
        val y = rolagem?.scrollY ?: 0
        val s = ScrollView(this).apply { addView(col) }
        rolagem = s
        setContentView(s)
        s.post { s.scrollTo(0, y) }
    }

    /* ---------- outro ângulo ---------- */

    private var estadoAngulo: TextView? = null
    private var acertando = false

    private val escolherVideos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        val novos = uris.map { u ->
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Angulo(u.toString(), Som.nomeDe(this, u))
        }
        Repo.mudar(this, j.id) { n -> novos.forEach { a -> if (n.angulos.none { it.uri == a.uri }) n.angulos.add(a) } }?.let { j = it }
        montar()
        acertarAngulos()
    }

    private fun montarAngulos(col: LinearLayout) {
        if (j.partes.none { it.uri.isNotEmpty() }) return
        val c = vertical().apply {
            background = fundo(Cor.QUADRA, dp(18).toFloat(), dp(1), Cor.LINHA)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        c.addView(texto("As duas imagens", 22f, Cor.REDE, cond = true))
        if (j.angulos.isEmpty()) c.addView(texto("Junte a este jogo os vídeos do outro celular ou câmera. O app acerta os dois pelo som.", 14f, Cor.MUDO))
        for (a in j.angulos) {
            val l = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
            val achou = j.ancoras.any { it.angulo == a.uri }
            val pelaHora = j.ancoras.any { it.angulo == a.uri && it.pelaHora }
            val estado = if (pelaHora) "Acertado pela hora: confira em Editar as 2 imagens" else if (achou) "✓ Acertado pelo som" else if (a.ajuste != 0L) "✓ Acertado à mão" else if (a.buscado) "Não reconheci o som: acerte à mão em Editar as 2 imagens" else "Esperando para acertar"
            val t = vertical()
            t.addView(texto(a.nome, 14f, Cor.REDE, negrito = true))
            t.addView(texto(estado, 13f, if ((achou && !pelaHora) || a.ajuste != 0L) Cor.OK else Cor.ALERTA))
            l.addView(t, lp(0, WRAP, 1f))
            l.addView(botao("✕", Cor.QUADRA, Cor.MUDO, 16f) { tirarAngulo(a) }.apply { contentDescription = "Tirar este ângulo" })
            c.addView(l, lp().margem(this, cima = 8))
        }
        val tv = texto("", 14f, Cor.DESTAQUE, negrito = true)
        estadoAngulo = tv
        tv.some(!acertando && !trazendo)
        c.addView(tv, lp().margem(this, cima = 8))
        val daCamera = Insta.faltando(j).size
        if (trazendo) c.addView(botao("Parar de trazer", Cor.LINHA, Cor.REDE, 16f) { Insta.cancelar = true; aviso("Parando…") }, lp(MATCH, dp(48)).margem(this, cima = 10))
        else if (daCamera > 0 || j.externas.any { !it.completa }) c.addView(botao("Trazer da Insta360", Cor.DESTAQUE, Cor.NOITE, 17f) { perguntarTrazer() }, lp(MATCH, dp(50)).margem(this, cima = 10))
        val montar = j.paraMontar().size
        if (montar > 0 && !trazendo && !acertando) c.addView(botao(if (montar == 1) "Montar 1 lance com as 2 imagens" else "Montar $montar lances com as 2 imagens", Cor.OK, Cor.NOITE, 17f) { perguntarMontar() },
            lp(MATCH, dp(50)).margem(this, cima = 10))
        c.addView(botao(if (j.angulos.isEmpty()) "Juntar outro ângulo" else "Juntar mais vídeos", if (j.angulos.isEmpty()) Cor.DESTAQUE else Cor.LINHA, if (j.angulos.isEmpty()) Cor.NOITE else Cor.REDE, 17f) {
            escolherVideos.launch(arrayOf("video/*"))
        }, lp(MATCH, dp(50)).margem(this, cima = 10))
        col.addView(c, lp().margem(this, cima = 14))
    }

    private var trazendo = false

    /* depois de Finalizar, ou pelo botão: o que trazer da câmera */
    private fun perguntarTrazer() {
        if (trazendo) return
        val n = Insta.faltando(j).size
        val op = ArrayList<Pair<String, () -> Unit>>()
        if (n > 0) op += (if (n == 1) "Só o lance (mais rápido)" else "Só os $n lances (mais rápido)") to { trazerDaInsta(false) }
        if (j.externas.any { !it.completa }) op += "O jogo inteiro (demora e ocupa espaço)" to { trazerDaInsta(true) }
        op += "Agora não" to {}
        AlertDialog.Builder(this).setTitle("Trazer o vídeo da Insta360?").setItems(op.map { it.first }.toTypedArray()) { _, i -> op[i].second() }.show()
    }

    /* copia da câmera, pelo Wi-Fi dela, os trechos dos lances ou o jogo inteiro */
    private fun trazerDaInsta(tudo: Boolean) {
        if (trazendo) return
        conectarInsta { ok ->
            if (!ok || trazendo) return@conectarInsta
            trazendo = true
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            montar()
            val id = j.id
            Insta.pedir({
                val diz = { t: String -> runOnUiThread { estadoAngulo?.apply { text = t; some(false) } } }
                if (tudo) Insta.trazerTudo(applicationContext, id, diz) else Insta.trazer(applicationContext, id, diz)
            }) { r ->
                trazendo = false
                if (isFinishing || isDestroyed) return@pedir
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                Repo.carregar(this, id)?.let { j = it }
                montar()
                r.onSuccess { oferecerMontar = true; aviso(if (tudo) "Trouxe o jogo inteiro da câmera" else if (it == 1) "Trouxe 1 lance da câmera" else "Trouxe $it lances da câmera") }
                    .onFailure { e ->
                        if (e.message == Insta.CANCELADO) { aviso(Insta.CANCELADO); return@onFailure }
                        AlertDialog.Builder(this).setTitle("Não trouxe tudo da câmera").setMessage(if (e is Insta.Falha) e.message else "A conexão com a câmera falhou. Chegue perto dela e tente de novo.")
                            .setPositiveButton("Entendi", null).show()
                    }
                acertarAngulos()
                if (!acertando) terminouAcerto()
            }
        }
    }

    /* ---------- montar os vídeos com as duas imagens ---------- */

    private var oferecerMontar = false
    private var montagem: Montagem? = null
    private var pararMontagem = false

    private fun terminouAcerto() {
        if (!oferecerMontar) return
        oferecerMontar = false
        if (j.paraMontar().isNotEmpty()) perguntarMontar()
    }

    private fun perguntarMontar() {
        val n = j.paraMontar().size
        if (n == 0 || montagem != null) return
        val nomes = arrayOf("Lado a lado", "Celular grande, Insta360 no canto", "Só a Insta360, com o som do celular", "Agora não")
        val modos = intArrayOf(VER_LADO, VER_CANTO, VER_OUTRO)
        AlertDialog.Builder(this).setTitle(if (n == 1) "Montar o lance com as 2 imagens?" else "Montar os $n lances com as 2 imagens?")
            .setItems(nomes) { _, i -> if (i < modos.size) montarLances(modos[i]) }.show()
    }

    /* um por um; o lance que já foi editado sai do jeito que foi editado */
    private fun montarLances(modo: Int) {
        val lista = j.paraMontar()
        pararMontagem = false
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val d = AlertDialog.Builder(this).setTitle("Montando os vídeos").setMessage("Começando…").setCancelable(false)
            .setNegativeButton("Parar") { _, _ -> pararMontagem = true; montagem?.cancelar(); montagem = null; fimMontagem(null, 0, 0) }.show()
        val todos = j.eventos.filter { it.tipo == "lance" }.sortedBy { it.hora }
        val app = applicationContext
        val tmp = java.io.File(cacheDir, "juntos.mp4")
        var feitos = 0
        fun proximo(k: Int) {
            if (pararMontagem || isDestroyed) return
            val e = lista.getOrNull(k) ?: return fimMontagem(d, feitos, lista.size)
            val pl = j.planejar(e, modo) { Montagem.duracao(app, it) } ?: return proximo(k + 1)
            d.setMessage("Lance ${k + 1} de ${lista.size}: 0%")
            montagem = Montagem(app, pl, tmp, { d.setMessage("Lance ${k + 1} de ${lista.size}: $it%") }) { erro ->
                montagem = null
                if (erro != null) { tmp.delete(); proximo(k + 1); return@Montagem }
                Thread {
                    val u = runCatching { Montagem.paraGaleria(app, tmp, j.nomeArquivo(0).substringBefore("_parte0") + "_juntos_lance%02d".format(todos.indexOfFirst { it.id == e.id } + 1)) }.getOrNull()
                    tmp.delete()
                    if (u != null) { feitos++; Repo.mudar(app, j.id) { n -> n.eventos.find { it.id == e.id }?.juntos = u.toString() } }
                    runOnUiThread { proximo(k + 1) }
                }.start()
            }.also { it.comecar() }
        }
        proximo(0)
    }

    private fun fimMontagem(d: AlertDialog?, feitos: Int, total: Int) {
        d?.dismiss()
        if (isFinishing || isDestroyed) return
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Repo.carregar(this, j.id)?.let { j = it }
        montar()
        if (d != null) aviso(if (feitos == total) "Vídeos prontos em Movies/Saque/Dois angulos" else "Montei $feitos de $total. Abra Editar as 2 imagens para ver os que faltam")
    }

    private var melhores: Melhores? = null

    /* todos os lances em um vídeo só, com o placar, e já oferece para enviar */
    private fun fazerMelhores() {
        if (melhores != null || montagem != null) return
        val app = applicationContext
        val lista = j.momentos { Montagem.duracao(app, it) }
        if (lista.isEmpty()) { aviso("Os vídeos dos lances não estão mais no celular"); return }
        val tmp = java.io.File(cacheDir, "melhores.mp4")
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fun fechar(d: AlertDialog) {
            melhores = null
            d.dismiss()
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val d = AlertDialog.Builder(this).setTitle("Juntando ${lista.size} ${if (lista.size == 1) "lance" else "lances"}")
            .setMessage("Começando…").setCancelable(false)
            .setNegativeButton("Parar") { _, _ -> melhores?.cancelar(); melhores = null; window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }.show()
        melhores = Melhores(app, j, lista, tmp, { d.setMessage("$it%") }) { erro ->
            if (erro != null) { tmp.delete(); fechar(d); aviso("Não consegui juntar os lances (confira o espaço livre)"); return@Melhores }
            val nome = j.nomeArquivo(0).substringBefore("_parte0") + "_melhores_" + System.currentTimeMillis() / 1000
            Thread {
                val u = runCatching { Melhores.paraGaleria(app, tmp, nome) }.getOrNull()
                tmp.delete()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    fechar(d)
                    if (u == null) { aviso("Não consegui salvar o vídeo (confira o espaço livre)"); return@runOnUiThread }
                    aviso("Salvo em Movies/Saque/Melhores")
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4")
                        .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Enviar os melhores momentos"))
                }
            }.start()
        }.also { it.comecar() }
    }

    override fun onDestroy() {
        melhores?.cancelar()
        montagem?.cancelar()
        super.onDestroy()
    }

    private fun acertarAngulos() {
        if (acertando || j.angulos.none { !it.buscado }) return
        acertando = true
        val id = j.id
        Thread {
            val r = runCatching {
                Som.acertar(applicationContext, id) { t -> runOnUiThread { estadoAngulo?.apply { text = t; some(false) } } }
            }.getOrNull()
            runOnUiThread {
                acertando = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (r != null) j = r
                montar()
                if (r == null) aviso("Não consegui acertar os vídeos agora")
                else { acertarAngulos(); if (!acertando) terminouAcerto() }   // chegou mais algum enquanto isso?
            }
        }.start()
    }

    private fun tirarAngulo(a: Angulo) {
        AlertDialog.Builder(this).setTitle("Tirar este ângulo do jogo?").setMessage("O vídeo continua no celular.")
            .setPositiveButton("Tirar") { _, _ ->
                Repo.mudar(this, j.id) { n -> n.angulos.removeAll { it.uri == a.uri }; n.ancoras.removeAll { it.angulo == a.uri } }?.let { j = it }
                montar()
            }.setNegativeButton("Voltar", null).show()
    }

    private fun abrirDuplo(parte: Int, ini: Long, fim: Long, lance: Long = 0L) {
        startActivity(Intent(this, DuploActivity::class.java).putExtra("id", j.id).putExtra("parte", parte).putExtra("ini", ini).putExtra("fim", fim).putExtra("lance", lance))
    }

    private fun enviarVideos() {
        val us = ArrayList(j.partes.filter { it.uri.isNotEmpty() }.map { Uri.parse(it.uri) })
        if (us.isEmpty()) { aviso("Nenhum vídeo gravado"); return }
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType("video/mp4").putParcelableArrayListExtra(Intent.EXTRA_STREAM, us)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Enviar os vídeos"))
    }

    private fun criarLenta(e: Evento) {
        if (cortando) { aviso("Espere terminar os vídeos que estão sendo preparados"); return }
        Repo.mudar(this, j.id) { n -> n.eventos.find { it.id == e.id }?.lenta = true }?.let { j = it }
        montar()
        gerarCortes()
    }

    override fun onResume() {
        super.onResume()
        // o ajuste feito à mão na tela dos dois ângulos aparece aqui
        if (::j.isInitialized) Repo.carregar(this, j.id)?.let { j = it; montar() }
    }

    private fun cartao(): LinearLayout = vertical().apply {
        background = fundo(Cor.QUADRA, dp(18).toFloat())
        setPadding(dp(16), dp(14), dp(16), dp(14))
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

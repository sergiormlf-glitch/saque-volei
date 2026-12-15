package app.saque.volei

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import kotlin.math.min

/* Tela de gravação deitada: placar, LANCE, linha do tempo e a câmera do celular */
class GravarActivity : AppCompatActivity() {
    private lateinit var j: Jogo
    private lateinit var cam: CameraCelular
    private val prefs by lazy { getSharedPreferences("saque", MODE_PRIVATE) }
    private val relogio = Handler(Looper.getMainLooper())

    private var gravacao: Recording? = null
    private var pausado = false
    private var durNs = 0L
    private var statusEm = 0L
    private var retomar = false
    private var depoisDeFechar: (() -> Unit)? = null
    private var cameraPronta = false
    private var avisoEspaco = false

    private class Acao(val estado: JSONObject, val ids: MutableList<Long> = mutableListOf())
    private val pilha = ArrayDeque<Acao>()

    private lateinit var tvTempo: TextView
    private lateinit var tvRec: TextView
    private lateinit var tvEtiqueta: TextView
    private lateinit var tvPlacar: TextView
    private lateinit var tvSets: TextView
    private lateinit var tvAviso: TextView
    private lateinit var painelEsq: LinearLayout
    private lateinit var painelDir: LinearLayout
    private lateinit var nomeEsq: TextView
    private lateinit var nomeDir: TextView
    private lateinit var maisEsq: TextView
    private lateinit var maisDir: TextView
    private lateinit var menosEsq: TextView
    private lateinit var menosDir: TextView
    private lateinit var btGravar: TextView
    private lateinit var linha: Linha
    /* quadro pequeno reservado para uma segunda câmera ao vivo (próxima versão) */
    private lateinit var quadroExtra: FrameLayout

    private val pedirPermissao = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == true) ligarCamera()
        else {
            AlertDialog.Builder(this)
                .setTitle("Sem acesso à câmera")
                .setMessage("Para gravar, o Saque precisa da câmera. Toque em Abrir ajustes, depois em Permissões, e libere Câmera e Microfone.")
                .setPositiveButton("Abrir ajustes") { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    finish()
                }
                .setNegativeButton("Voltar") { _, _ -> finish() }
                .setCancelable(false)
                .show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jogo = Repo.carregar(this, intent.getStringExtra("id") ?: "")
        if (jogo == null) { aviso("Jogo não encontrado"); finish(); return }
        j = jogo
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        cam = CameraCelular(this)
        montarTela()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = perguntarSaida()
        })
        if ((getSystemService(POWER_SERVICE) as PowerManager).isPowerSaveMode)
            mostrarAviso("A economia de energia está ligada e pode parar a gravação")
        val faltam = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (faltam.isEmpty()) ligarCamera() else pedirPermissao.launch(faltam.toTypedArray())
        atualizar()
    }

    private fun temMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun ligarCamera() {
        cam.qualidade = prefs.getString("qualidade", "1080p30") ?: "1080p30"
        cam.ligar(prefs.getString("lente", null), { etiqueta ->
            tvEtiqueta.text = etiqueta
            conferirQualidade(etiqueta)
            cameraPronta = true
            if (retomar) { retomar = false; iniciarParte() }
        }, { erro -> mostrarAviso(erro) })
    }

    /* avisa quando o celular não aceitou a qualidade escolhida */
    private fun conferirQualidade(etiqueta: String) {
        when {
            cam.qualidade == "4k30" && !cam.em4k ->
                mostrarAviso("Esta lente não grava em 4K pelo app. Está em ${etiqueta.substringBefore(" ·")}.")
            cam.qualidade == "1080p60" && !etiqueta.contains("60 FPS") ->
                mostrarAviso("O celular não liberou 60 quadros para o app. Está gravando a 30.")
        }
    }

    private fun nomeQualidade(q: String) = when (q) {
        "1080p60" -> "1080p a 60 quadros"
        "4k30" -> "4K a 30 quadros"
        else -> "1080p a 30 quadros"
    }

    private fun trocarQualidade() {
        if (gravacao != null) { aviso("Finalize a parte antes de trocar a qualidade"); return }
        val ops = arrayOf("1080p30", "1080p60", "4k30")
        val textos = arrayOf(
            "1080p a 30 quadros · cerca de 5,5 GB por hora",
            "1080p a 60 quadros · cerca de 9 GB por hora · câmera lenta melhor",
            "4K a 30 quadros · cerca de 18 GB por hora · esquenta mais"
        )
        AlertDialog.Builder(this)
            .setTitle("Qualidade do vídeo")
            .setSingleChoiceItems(textos, ops.indexOf(cam.qualidade).coerceAtLeast(0)) { d, i ->
                d.dismiss()
                cam.qualidade = ops[i]
                prefs.edit().putString("qualidade", ops[i]).apply()
                tvAviso.visibility = View.GONE
                val et = runCatching { cam.montar() }.getOrElse { "erro ao trocar" }
                tvEtiqueta.text = et
                conferirQualidade(et)
                aviso("Qualidade: ${nomeQualidade(ops[i])}")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /* celular quente: avisa antes que o Android pare a câmera */
    private val calor = PowerManager.OnThermalStatusChangedListener { st ->
        if (st >= PowerManager.THERMAL_STATUS_SEVERE) {
            mostrarAviso("O celular está muito quente. Tire da capa e do sol" + if (cam.qualidade != "1080p30") "; se puder, troque para 1080p 30." else ".")
        } else if (st == PowerManager.THERMAL_STATUS_MODERATE && cam.qualidade == "4k30") {
            mostrarAviso("O celular está esquentando com o 4K. Deixe na sombra e sem capa.")
        }
    }

    /* ---------- tela ---------- */

    private fun montarTela() {
        val raiz = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        raiz.addView(cam.vista, FrameLayout.LayoutParams(MATCH, MATCH))

        val camadas = horizontal()
        painelEsq = painel(0)
        painelDir = painel(1)
        nomeEsq = painelEsq.getChildAt(0) as TextView
        maisEsq = painelEsq.getChildAt(1) as TextView
        menosEsq = painelEsq.getChildAt(2) as TextView
        nomeDir = painelDir.getChildAt(0) as TextView
        maisDir = painelDir.getChildAt(1) as TextView
        menosDir = painelDir.getChildAt(2) as TextView
        camadas.addView(painelEsq, lp(dp(92), MATCH))

        val centro = vertical().apply { setPadding(dp(8), dp(6), dp(8), dp(8)) }
        val topo = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        topo.addView(botao("Finalizar", Cor.PERIGO, tam = 14f) { perguntarFim() }, lp(WRAP, dp(44)))
        val rec = vertical().apply { setPadding(dp(10), 0, dp(6), 0) }
        val linhaRec = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        tvRec = texto("● REC", 14f, Cor.PERIGO, negrito = true)
        tvTempo = texto("00:00", 17f, Cor.REDE, negrito = true, cond = true).apply { setPadding(dp(6), 0, 0, 0) }
        linhaRec.addView(tvRec)
        linhaRec.addView(tvTempo)
        rec.addView(linhaRec)
        tvEtiqueta = texto("abrindo câmera…", 11f, Cor.BOLA, negrito = true)
        rec.addView(tvEtiqueta)
        topo.addView(rec, lp(WRAP, WRAP))

        val placar = vertical().apply {
            gravity = Gravity.CENTER
            background = fundo(Cor.VEU, dp(12).toFloat())
            setPadding(dp(12), dp(2), dp(12), dp(4))
        }
        tvPlacar = texto("0 x 0", 30f, Cor.REDE, negrito = true, cond = true).apply { gravity = Gravity.CENTER }
        tvSets = texto("", 12f, Cor.MUDO).apply { gravity = Gravity.CENTER }
        placar.addView(tvPlacar)
        placar.addView(tvSets)
        val meio = FrameLayout(this)
        meio.addView(placar, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        topo.addView(meio, lp(0, WRAP, 1f))
        if (j.extra) placar.visibility = View.INVISIBLE

        topo.addView(texto("#${j.codigo}", 15f, Cor.BOLA, negrito = true).apply { setPadding(dp(6), 0, dp(6), 0) })
        if (!j.extra) topo.addView(botao("↶", Cor.VEU, tam = 22f) { desfazer() }, lp(dp(52), dp(44)).margem(this, dir = 6))
        topo.addView(botao("⚙", Cor.VEU, tam = 20f) { configuracoes() }, lp(dp(52), dp(44)))
        centro.addView(topo)

        tvAviso = texto("", 13f, Cor.NOITE, negrito = true).apply {
            background = fundo(Cor.BOLA, dp(8).toFloat())
            setPadding(dp(10), dp(4), dp(10), dp(4))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setOnClickListener { visibility = View.GONE }
        }
        centro.addView(tvAviso, lp(MATCH, WRAP).margem(this, cima = 6))

        val area = FrameLayout(this)
        quadroExtra = FrameLayout(this).apply {
            background = fundo(Cor.NOITE, dp(10).toFloat(), dp(2), Cor.LINHA)
            visibility = View.GONE
        }
        area.addView(quadroExtra, FrameLayout.LayoutParams(dp(208), dp(117), Gravity.TOP or Gravity.END).apply { topMargin = dp(8) })
        centro.addView(area, lp(MATCH, 0, 1f))

        linha = Linha(this).apply { jogo = j }
        centro.addView(linha, lp(MATCH, dp(18)).margem(this, baixo = 8))

        val baixo = horizontal()
        btGravar = botao("● Gravar", Cor.PERIGO, tam = 18f) { gravarOuPausar() }
        baixo.addView(btGravar, lp(0, dp(60), 1f).margem(this, dir = 6))
        baixo.addView(botao("LANCE", Cor.LARANJA, Cor.NOITE, 26f) { lance() }, lp(0, dp(60), 1.5f))
        if (j.doisCelulares) baixo.addView(botao("👏 Palma", Cor.VEU, tam = 15f) { palma() }, lp(0, dp(60), 0.8f).margem(this, esq = 6))
        centro.addView(baixo)
        camadas.addView(centro, lp(0, MATCH, 1f))
        camadas.addView(painelDir, lp(dp(92), MATCH))
        if (j.extra) { painelEsq.visibility = View.GONE; painelDir.visibility = View.GONE }
        raiz.addView(camadas, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(raiz)
    }

    private fun painel(lado: Int): LinearLayout {
        val p = vertical().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(12), dp(4), dp(10))
            isClickable = true
            setOnClickListener { ponto(timeDoLado(lado)) }
        }
        p.addView(texto("", 15f, Cor.REDE, negrito = true, cond = true).apply { gravity = Gravity.CENTER }, lp(MATCH, 0, 1f))
        p.addView(texto("+", 54f, Cor.REDE, negrito = true).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP))
        p.addView(texto("−1", 16f, Cor.REDE, negrito = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            isClickable = true
            setOnClickListener { corrige(timeDoLado(lado)) }
        }, lp(MATCH, WRAP))
        return p
    }

    private fun timeDoLado(lado: Int) = if (j.lados) 1 - lado else lado

    private fun letras(nome: String) = nome.uppercase().take(14).toCharArray().joinToString("\n")

    private fun mostrarAviso(t: String) {
        tvAviso.text = t
        tvAviso.visibility = View.VISIBLE
    }

    private fun totalGravado(): Long {
        val fechadas = j.partes.sumOf { it.dur }
        return if (gravacao != null) fechadas - (j.partes.lastOrNull()?.dur ?: 0) + tParte() else fechadas
    }

    private fun atualizar() {
        val e = timeDoLado(0)
        val d = timeDoLado(1)
        for ((painel, t, nome, mais, menos) in listOf(
            Quinteto(painelEsq, e, nomeEsq, maisEsq, menosEsq),
            Quinteto(painelDir, d, nomeDir, maisDir, menosDir)
        )) {
            painel.background = fundo(j.cores[t], 0f)
            val ct = corDoTexto(j.cores[t])
            nome.text = letras(j.times[t])
            nome.setTextColor(ct)
            mais.setTextColor(ct)
            menos.setTextColor(ct)
        }
        tvPlacar.text = "${j.pts[e]}  x  ${j.pts[d]}"
        tvSets.text = "Sets ${j.sets[e]} x ${j.sets[d]} · ${j.setAtual}º set" + if (j.modo == "Treino") " · treino" else ""
        btGravar.text = when {
            gravacao == null -> "● Gravar"
            pausado -> "● Continuar"
            else -> "❚❚ Pausar"
        }
        btGravar.background = fundo(if (gravacao != null && !pausado) Cor.QUADRA else Cor.PERIGO, dp(12).toFloat())
        tvTempo.text = tempo(totalGravado())
        tvRec.text = if (gravacao == null) "○ parado" else if (pausado) "❚❚ pausa" else "● REC"
        tvRec.setTextColor(if (gravacao != null && !pausado) Cor.PERIGO else Cor.MUDO)
        linha.invalidate()
    }

    private data class Quinteto(val a: LinearLayout, val b: Int, val c: TextView, val d: TextView, val e: TextView)

    private val tique = object : Runnable {
        override fun run() {
            if (gravacao != null) {
                tvTempo.text = tempo(totalGravado())
                if (!pausado) tvRec.alpha = if ((SystemClock.elapsedRealtime() / 600) % 2 == 0L) 1f else 0.35f
                if (!pausado && tParte() > 30 * 60_000L && depoisDeFechar == null) dividir()
            }
            linha.invalidate()
            if (!avisoEspaco && livre() < 1_000_000_000L) {
                avisoEspaco = true
                mostrarAviso("Pouco espaço no celular: menos de 1 GB livre")
            }
            relogio.postDelayed(this, 500)
        }
    }

    private fun livre(): Long = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    override fun onStart() {
        super.onStart()
        relogio.post(tique)
        runCatching { (getSystemService(POWER_SERVICE) as PowerManager).addThermalStatusListener(ContextCompat.getMainExecutor(this), calor) }
        if (retomar && cameraPronta && gravacao == null) {
            retomar = false
            relogio.postDelayed({ if (gravacao == null) iniciarParte() }, 700)
        }
    }

    override fun onStop() {
        relogio.removeCallbacks(tique)
        runCatching { (getSystemService(POWER_SERVICE) as PowerManager).removeThermalStatusListener(calor) }
        if (gravacao != null) {
            retomar = true
            gravacao?.stop()
        }
        Repo.salvar(this, j)
        super.onStop()
    }

    /* ---------- gravação ---------- */

    private fun tParte(): Long {
        if (gravacao == null) return 0L
        val extra = if (pausado) 0L else min(SystemClock.elapsedRealtime() - statusEm, 1500L)
        return durNs / 1_000_000L + extra
    }

    private fun gravarOuPausar() {
        val g = gravacao
        when {
            g == null -> iniciarParte()
            pausado -> { g.resume(); pausado = false; statusEm = SystemClock.elapsedRealtime(); evento("retoma", "Volta a gravar") }
            else -> { g.pause(); pausado = true; evento("pausa", "Pausa") }
        }
        salvar()
        atualizar()
    }

    @SuppressLint("MissingPermission")
    private fun iniciarParte() {
        val vc = cam.captura
        if (vc == null) { aviso("A câmera ainda está abrindo"); return }
        if (gravacao != null) return
        val n = j.partes.size + 1
        val nome = j.nomeArquivo(n)
        val parte = Parte("$nome.mp4", inicio = System.currentTimeMillis())
        j.partes.add(parte)
        var prep = vc.output.prepareRecording(this, cam.opcoesArquivo(nome))
        if (j.som && temMic()) prep = prep.withAudioEnabled()
        durNs = 0L
        pausado = false
        statusEm = SystemClock.elapsedRealtime()
        gravacao = prep.start(ContextCompat.getMainExecutor(this)) { ev -> aoEvento(ev, parte) }
        salvar()
        atualizar()
    }

    private fun aoEvento(ev: VideoRecordEvent, parte: Parte) {
        when (ev) {
            is VideoRecordEvent.Start -> {
                parte.inicio = System.currentTimeMillis()
                durNs = 0L
                statusEm = SystemClock.elapsedRealtime()
            }
            is VideoRecordEvent.Status -> {
                durNs = ev.recordingStats.recordedDurationNanos
                statusEm = SystemClock.elapsedRealtime()
            }
            is VideoRecordEvent.Finalize -> {
                parte.dur = ev.recordingStats.recordedDurationNanos / 1_000_000L
                val uri = ev.outputResults.outputUri
                if (uri != Uri.EMPTY) parte.uri = uri.toString()
                if (ev.hasError()) parte.erro = "erro ${ev.error}" + (ev.cause?.message?.let { ": $it" } ?: "")
                if (parte.uri.isEmpty()) mostrarAviso("A parte ${j.partes.indexOf(parte) + 1} não foi salva (${parte.erro})")
                gravacao = null
                pausado = false
                salvar()
                val seguir = depoisDeFechar
                depoisDeFechar = null
                seguir?.invoke()
                if (!isFinishing) atualizar()
            }
            else -> {}
        }
    }

    /* fecha o arquivo atual e começa outro (fim de set e a cada 30 minutos) */
    private fun dividir() {
        val g = gravacao ?: return
        depoisDeFechar = { relogio.postDelayed({ if (!isFinishing && gravacao == null && !retomar) iniciarParte() }, 300) }
        g.stop()
    }

    /* ---------- placar e lances ---------- */

    private fun parteAtual() = if (gravacao != null) j.partes.size else 0

    private fun evento(tipo: String, desc: String): Evento {
        val e = Evento(System.nanoTime(), tipo, parteAtual(), tParte(), System.currentTimeMillis(), j.placar(), j.setAtual, desc)
        j.eventos.add(e)
        return e
    }

    private fun empilhar(): Acao {
        val a = Acao(j.estadoPlacar())
        pilha.addLast(a)
        if (pilha.size > 200) pilha.removeFirst()
        return a
    }

    private fun salvar() = Repo.salvar(this, j)

    private fun tocar() = window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

    private fun ponto(t: Int) {
        if (j.extra) return
        tocar()
        val a = empilhar()
        j.pts[t]++
        a.ids += evento("ponto", "Ponto ${j.times[t]}").id
        salvar()
        atualizar()
        checarSet(t)
    }

    private fun corrige(t: Int) {
        if (j.pts[t] <= 0) return
        tocar()
        val a = empilhar()
        j.pts[t]--
        a.ids += evento("corrige", "Correção: −1 ${j.times[t]}").id
        salvar()
        atualizar()
    }

    private fun lance() {
        tocar()
        val a = empilhar()
        a.ids += evento("lance", "Lance").id
        salvar()
        atualizar()
        aviso(if (gravacao == null) "Lance marcado, mas a câmera não está gravando" else "Lance marcado: o vídeo vai pegar os 30 segundos antes")
    }

    private fun palma() {
        tocar()
        val a = empilhar()
        a.ids += evento("palma", "Palma").id
        salvar()
        atualizar()
        aviso(if (gravacao == null) "Comece a gravar antes da palma" else "Palma marcada")
    }

    private fun desfazer() {
        val a = pilha.removeLastOrNull()
        if (a == null) { aviso("Nada para desfazer"); return }
        j.voltarPlacar(a.estado)
        j.eventos.removeAll { it.id in a.ids }
        salvar()
        atualizar()
        aviso("Desfeito")
    }

    private fun checarSet(t: Int) {
        if (j.modo == "Treino") return
        val a = j.pts[t]
        val b = j.pts[1 - t]
        if (a >= j.alvo() && a - b >= 2) {
            AlertDialog.Builder(this)
                .setTitle("Fim do ${j.setAtual}º set?")
                .setMessage("${j.times[t]} fez ${a} x ${b}.")
                .setPositiveButton("Fechar set") { _, _ -> fecharSet(t) }
                .setNegativeButton("Ainda não", null)
                .show()
        }
    }

    private fun fecharSet(v: Int) {
        val a = empilhar()
        val set = j.setAtual
        val parcial = "${j.pts[0]}x${j.pts[1]}"
        a.ids += evento("fim_set", "Fim do ${set}º set: ${j.times[0]} ${j.pts[0]} x ${j.pts[1]} ${j.times[1]}").id
        j.parciais.add(parcial)
        j.sets[v]++
        j.pts = IntArray(2)
        j.setAtual++
        j.lados = !j.lados
        salvar()
        atualizar()
        if (j.modo != "Treino" && j.sets[v] >= j.setsParaVencer()) {
            AlertDialog.Builder(this)
                .setTitle("Fim de jogo?")
                .setMessage("${j.times[v]} venceu ${j.sets[v]} x ${j.sets[1 - v]} em sets.")
                .setPositiveButton("Finalizar jogo") { _, _ -> finalizar() }
                .setNegativeButton("Continuar", null)
                .show()
        } else {
            aviso("Lados trocados. Começa o ${j.setAtual}º set")
            dividir()
        }
    }

    /* ---------- menus ---------- */

    private fun configuracoes() {
        val itens = mutableListOf<Pair<String, () -> Unit>>()
        if (!j.extra) {
            itens += "Trocar os lados dos times" to { j.lados = !j.lados; salvar(); atualizar() }
            itens += "Fechar o set agora" to { escolherVencedor() }
        }
        itens += "Qualidade do vídeo (agora: ${nomeQualidade(cam.qualidade)})" to { trocarQualidade() }
        itens += "Trocar a câmera (lente)" to { trocarLente() }
        if (j.doisCelulares) itens += "Como acertar os dois celulares" to { explicarPalma() }
        itens += "Liberar espaço (abrir armazenamento)" to {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }
        }
        AlertDialog.Builder(this)
            .setTitle("Configurações")
            .setItems(itens.map { it.first }.toTypedArray()) { _, i -> itens[i].second() }
            .show()
    }

    private fun escolherVencedor() {
        AlertDialog.Builder(this)
            .setTitle("Quem ganhou o ${j.setAtual}º set?")
            .setItems(j.times) { _, i -> fecharSet(i) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun trocarLente() {
        if (gravacao != null) { aviso("Pause e finalize a parte antes de trocar a câmera"); return }
        if (cam.lentes.size < 2) { aviso("Este celular mostra só uma câmera traseira para apps"); return }
        cam.idx = (cam.idx + 1) % cam.lentes.size
        val et = runCatching { cam.montar() }.getOrElse { "erro ao trocar" }
        tvEtiqueta.text = et
        tvAviso.visibility = View.GONE
        conferirQualidade(et)
        prefs.edit().putString("lente", cam.idAtual()).apply()
        aviso("Câmera traseira ${cam.idx + 1} de ${cam.lentes.size}" + if (cam.idx == 0) " (principal)" else "")
    }

    private fun explicarPalma() {
        AlertDialog.Builder(this)
            .setTitle("Acertar os dois celulares")
            .setMessage("1. Comece a gravar nos dois celulares.\n2. Fique na frente das duas câmeras e bata uma palma forte.\n3. Na mesma hora, toque em Palma neste celular.\n\nNa edição, o som da palma junta os dois vídeos no ponto certo. O outro celular usa o código #${j.codigo}.")
            .setPositiveButton("Entendi", null)
            .show()
    }

    private fun perguntarFim() {
        AlertDialog.Builder(this)
            .setTitle("Finalizar o jogo?")
            .setMessage("A gravação para e o vídeo fica na galeria, na pasta Movies/Saque.")
            .setPositiveButton("Finalizar") { _, _ -> finalizar() }
            .setNegativeButton("Voltar", null)
            .show()
    }

    private fun perguntarSaida() {
        AlertDialog.Builder(this)
            .setTitle("Sair da gravação?")
            .setItems(arrayOf("Finalizar o jogo", "Sair e continuar depois", "Voltar para a gravação")) { _, i ->
                when (i) {
                    0 -> finalizar()
                    1 -> sair { finish() }
                }
            }
            .show()
    }

    private fun sair(depois: () -> Unit) {
        val g = gravacao
        if (g == null) { salvar(); depois(); return }
        var feito = false
        val uma = { if (!feito) { feito = true; salvar(); depois() } }
        depoisDeFechar = uma
        g.stop()
        relogio.postDelayed({ uma() }, 4000)
    }

    private fun finalizar() {
        j.encerrado = true
        salvar()
        sair {
            startActivity(Intent(this, JogoActivity::class.java).putExtra("id", j.id))
            finish()
        }
    }

    override fun onDestroy() {
        relogio.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

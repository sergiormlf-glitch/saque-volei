package app.saque.volei

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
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
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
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
import androidx.lifecycle.Lifecycle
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
    private var avisoEspaco = 0          // 0 = nada; 1 = avisou ~20 min; 2 = avisou ~5 min
    private var avisoBateria = false
    private var proximaEmenda = false     // a próxima parte continua a anterior sem pausa
    private var paradaSegura = false      // o app parou de propósito (bateria/espaço): não volta sozinho
    private var trocouPorCalor = false
    private var fpsConferido = false
    private val reinicios = ArrayDeque<Long>()
    private var ultimaChecagem = 0L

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
    private lateinit var btZoom: TextView
    private lateinit var grade: Grade
    /* quadro pequeno da Insta360: estado agora; a imagem ao vivo entra aqui com o pacote oficial dela */
    private lateinit var quadroExtra: FrameLayout
    private lateinit var tvInsta: TextView
    private var instaUso = false                 // conectada para este jogo
    private var instaGravando: Externa? = null
    private var instaParada = false             // parada à mão: não volta sozinha na próxima parte
    private var instaChecagem = 0L
    private var instaTexto = ""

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
        // ao continuar um jogo que já usava a câmera, conecta de novo
        if (savedInstanceState == null && (intent.getBooleanExtra("insta", false) || j.externas.isNotEmpty())) ligarInsta()
        atualizar()
    }

    private fun temMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun ligarCamera() {
        cam.qualidade = prefs.getString("qualidade", "1080p60") ?: "1080p60"
        cam.zoom(1f)
        cam.ligar(prefs.getString("lente", null), { etiqueta ->
            tvEtiqueta.text = etiqueta
            conferirQualidade(etiqueta)
            cameraPronta = true
            cam.zoom(prefs.getFloat("zoom", 1f))
            btZoom.text = rotuloZoom()
            if (retomar) { retomar = false; proximaEmenda = false; iniciarParte() }
            if (j.som && !temMic()) mostrarAviso("Sem acesso ao microfone: o vídeo vai ficar sem som e os dois vídeos não se acertam. Libere o Microfone nos ajustes do app.")
        }, { erro -> mostrarAviso(erro) })
    }

    /* avisa quando o celular não aceitou a qualidade escolhida */
    private fun conferirQualidade(etiqueta: String) {
        when {
            cam.qualidade.startsWith("4k") && !cam.em4k ->
                mostrarAviso("Esta lente não grava em 4K pelo app. Está em ${etiqueta.substringBefore(" ·")}.")
            cam.qualidade == "4k60" && !etiqueta.contains("60 FPS") ->
                mostrarAviso("O celular não liberou 4K a 60 para o app. Está em 4K a 30, sem câmera lenta.")
            cam.qualidade == "1080p60" && !etiqueta.contains("60 FPS") ->
                mostrarAviso("O celular não liberou 60 quadros para o app. Está gravando a 30.")
        }
    }

    private fun nomeQualidade(q: String) = when (q) {
        "1080p60" -> "1080p a 60 quadros"
        "4k30" -> "4K a 30 quadros"
        "4k60" -> "4K a 60 quadros"
        else -> "1080p a 30 quadros"
    }

    private fun trocarQualidade() {
        if (gravacao != null) { aviso("Finalize a parte antes de trocar a qualidade"); return }
        val ops = arrayOf("1080p60", "4k30", "4k60", "1080p30")
        val textos = arrayOf(
            "1080p a 60 quadros · com câmera lenta · 9 GB por hora",
            "4K a 30 quadros · mais detalhe, sem câmera lenta · 18 GB por hora",
            "4K a 60 quadros · detalhe e câmera lenta, se o celular aceitar · 27 GB por hora",
            "1080p a 30 quadros · melhor com pouca luz, sem câmera lenta · 5,5 GB por hora"
        )
        AlertDialog.Builder(this)
            .setTitle("Qualidade do vídeo")
            .setSingleChoiceItems(textos, ops.indexOf(cam.qualidade).coerceAtLeast(0)) { d, i ->
                d.dismiss()
                cam.qualidade = ops[i]
                fpsConferido = false
                fpsReal = 0
                trocouPorCalor = false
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
            if (st >= PowerManager.THERMAL_STATUS_CRITICAL) baixarPorCalor()
        } else if (st == PowerManager.THERMAL_STATUS_MODERATE && cam.qualidade.startsWith("4k")) {
            mostrarAviso("O celular está esquentando com o 4K. Deixe na sombra e sem capa.")
        }
    }

    /* calor crítico: troca sozinho para 1080p 30 para o Android não desligar a câmera */
    private fun baixarPorCalor() {
        if (trocouPorCalor || cam.qualidade == "1080p30") return
        trocouPorCalor = true
        val trocar = {
            cam.qualidade = "1080p30"
            fpsReal = 0
            val et = runCatching { cam.montar() }.getOrElse { "erro ao trocar" }
            tvEtiqueta.text = et
            mostrarAviso("Celular muito quente: troquei para 1080p 30 para não parar a gravação")
        }
        val g = gravacao
        if (g == null || pausado) { trocar(); return }
        depoisDeFechar = {
            trocar()
            continuarEmendando(600L)
        }
        g.stop()
    }

    /* ---------- tela ---------- */

    private fun montarTela() {
        val raiz = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        raiz.addView(cam.vista, FrameLayout.LayoutParams(MATCH, MATCH))
        grade = Grade(this).apply { some(!prefs.getBoolean("grade", false)) }
        raiz.addView(grade, FrameLayout.LayoutParams(MATCH, MATCH))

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
        tvEtiqueta = texto("abrindo câmera…", 11f, Cor.ALERTA, negrito = true)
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

        topo.addView(texto("#${j.codigo}", 15f, Cor.ALERTA, negrito = true).apply { setPadding(dp(6), 0, dp(6), 0) })
        if (!j.extra) topo.addView(botao("↶", Cor.VEU, tam = 22f) { desfazer() }, lp(dp(52), dp(44)).margem(this, dir = 6))
        btZoom = botao(rotuloZoom(), Cor.VEU, tam = 16f) { ajustarZoom() }
        topo.addView(btZoom, lp(dp(64), dp(44)).margem(this, dir = 6))
        topo.addView(botao("⚙", Cor.VEU, tam = 20f) { configuracoes() }, lp(dp(52), dp(44)))
        centro.addView(topo)

        tvAviso = texto("", 13f, Cor.NOITE, negrito = true).apply {
            background = fundo(Cor.ALERTA, dp(8).toFloat())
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
        tvInsta = texto("", 13f, Cor.REDE, negrito = true).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        quadroExtra.addView(tvInsta, FrameLayout.LayoutParams(MATCH, MATCH))
        quadroExtra.setOnClickListener { menuInsta() }
        area.addView(quadroExtra, FrameLayout.LayoutParams(dp(190), dp(76), Gravity.TOP or Gravity.END).apply { topMargin = dp(8) })
        centro.addView(area, lp(MATCH, 0, 1f))

        linha = Linha(this).apply { jogo = j }
        centro.addView(linha, lp(MATCH, dp(18)).margem(this, baixo = 8))

        val baixo = horizontal()
        btGravar = botao("● Gravar", Cor.PERIGO, tam = 18f) { gravarOuPausar() }
        baixo.addView(btGravar, lp(0, dp(60), 1f).margem(this, dir = 6))
        baixo.addView(botao("LANCE", Cor.DESTAQUE, Cor.NOITE, 26f) { lance() }, lp(0, dp(60), 1.4f))
        baixo.addView(botao("LANCE LENTO", Cor.REDE, Cor.QUADRA, 20f) { lance(true) }, lp(0, dp(60), 1.3f).margem(this, esq = 6))
        if (j.doisCelulares) baixo.addView(botao("Palma", Cor.VEU, tam = 15f) { palma() }, lp(0, dp(60), 0.8f).margem(this, esq = 6))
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
                // troca de arquivo de segurança; o normal é trocar logo depois de um ponto (ver ponto())
                if (!pausado && tParte() > limiteParte() && depoisDeFechar == null) dividir()
            }
            linha.invalidate()
            val agora = SystemClock.elapsedRealtime()
            if (agora - ultimaChecagem > 15_000L) {
                ultimaChecagem = agora
                conferirEspaco()
                conferirBateria()
            }
            conferirInsta(agora)
            relogio.postDelayed(this, 500)
        }
    }

    /* tamanho de cada arquivo: 4K troca a cada ~10 min, 1080p a cada ~20 min (perde menos se o celular desligar) */
    private fun limiteParte(): Long = if (cam.em4k) 10 * 60_000L else 20 * 60_000L
    private fun parteBoa(): Long = if (cam.em4k) 7 * 60_000L else 15 * 60_000L

    private fun minutosLivres(): Long = livre() / cam.taxa().coerceAtLeast(1) / 60

    private fun conferirEspaco() {
        val min = minutosLivres()
        when {
            gravacao != null && min < 2 -> pararSeguro("O espaço do celular acabou. Parei e salvei o vídeo. Libere espaço para continuar.")
            min < 6 && avisoEspaco < 2 -> { avisoEspaco = 2; mostrarAviso("Espaço para só uns $min minutos de vídeo nesta qualidade") }
            min < 20 && avisoEspaco < 1 -> { avisoEspaco = 1; mostrarAviso("Espaço para uns $min minutos de vídeo nesta qualidade") }
        }
    }

    private fun conferirBateria() {
        val b = runCatching { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull() ?: return
        val nivel = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val escala = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (nivel < 0) return
        val pct = nivel * 100 / escala
        val carregando = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (carregando) return
        when {
            pct <= 3 && gravacao != null -> pararSeguro("Bateria em $pct%. Parei e salvei o vídeo antes do celular desligar.")
            pct <= 15 && !avisoBateria -> { avisoBateria = true; mostrarAviso("Bateria em $pct%. Ligue o carregador ou um power bank.") }
        }
    }

    /* fecha o arquivo direitinho (para não perder o vídeo) e não volta a gravar sozinho */
    private fun pararSeguro(msg: String) {
        val g = gravacao ?: return
        if (paradaSegura) return
        paradaSegura = true
        depoisDeFechar = { mostrarAviso(msg); paradaSegura = false }
        g.stop()
    }

    private fun livre(): Long = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    override fun onStart() {
        super.onStart()
        relogio.post(tique)
        runCatching { (getSystemService(POWER_SERVICE) as PowerManager).addThermalStatusListener(ContextCompat.getMainExecutor(this), calor) }
        if (retomar && cameraPronta && gravacao == null) voltarAGravar()
    }

    private fun voltarAGravar() {
        retomar = false
        proximaEmenda = false
        relogio.postDelayed({ if (gravacao == null && !isFinishing) iniciarParte() }, 700)
    }

    override fun onStop() {
        relogio.removeCallbacks(tique)
        runCatching { (getSystemService(POWER_SERVICE) as PowerManager).removeThermalStatusListener(calor) }
        if (gravacao != null) {
            // se estava em pausa, não volta a gravar sozinho
            retomar = !pausado
            gravacao?.stop()
        } else if (proximaEmenda && !isFinishing) retomar = true
        Repo.salvarGravacao(this, j)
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
        val parte = Parte("$nome.mp4", inicio = System.currentTimeMillis(), emenda = proximaEmenda)
        proximaEmenda = false
        j.partes.add(parte)
        var prep = vc.output.prepareRecording(this, cam.opcoesArquivo(nome))
        if (j.som && temMic()) prep = prep.withAudioEnabled()
        durNs = 0L
        pausado = false
        statusEm = SystemClock.elapsedRealtime()
        try {
            gravacao = prep.start(ContextCompat.getMainExecutor(this)) { ev -> aoEvento(ev, parte) }
            tentativasInicio = 0
            gravarInsta()
        } catch (e: IllegalStateException) {
            // a câmera ainda está fechando o arquivo anterior: tenta de novo daqui a pouco
            j.partes.remove(parte)
            proximaEmenda = parte.emenda
            if (tentativasInicio++ < 10) relogio.postDelayed({ if (!isFinishing && gravacao == null && !retomar) iniciarParte() }, 300)
            else { tentativasInicio = 0; mostrarAviso("Não consegui voltar a gravar. Toque em Gravar.") }
            return
        }
        salvar()
        atualizar()
    }
    private var tentativasInicio = 0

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
                // sair do app desliga a câmera: não é defeito do vídeo
                if (ev.hasError() && !(ev.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE && parte.uri.isNotEmpty())) parte.erro = "erro ${ev.error}" + (ev.cause?.message?.let { ": $it" } ?: "")
                if (parte.uri.isEmpty()) mostrarAviso("A parte ${j.partes.indexOf(parte) + 1} não foi salva (${parte.erro})")
                gravacao = null
                pausado = false
                salvar()
                if (parte.uri.isNotEmpty() && !fpsConferido) conferirQuadros(Uri.parse(parte.uri))
                val seguir = depoisDeFechar
                depoisDeFechar = null
                if (seguir != null) seguir()
                // fora da tela (saiu em pausa) não volta a gravar
                else if (!retomar && !isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) paradaInesperada(ev.error)
                // saiu e voltou tão rápido que o arquivo só fechou agora
                else if (retomar && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && cameraPronta && !isFinishing) voltarAGravar()
                if (!isFinishing) atualizar()
            }
            else -> {}
        }
    }

    /* fecha o arquivo atual e começa outro na hora (fim de set e troca de arquivo de segurança) */
    private fun dividir() {
        val g = gravacao ?: return
        if (pausado) return
        depoisDeFechar = { continuarEmendando(150L) }
        g.stop()
    }

    /* abre o próximo arquivo logo em seguida, marcado como continuação do anterior */
    private fun continuarEmendando(espera: Long) {
        proximaEmenda = true
        relogio.postDelayed({
            if (!isFinishing && gravacao == null && !retomar) iniciarParte()
        }, espera)
    }

    /* a gravação parou sem ninguém pedir (câmera caiu, arquivo no limite): volta sozinha */
    private fun paradaInesperada(erro: Int) {
        if (erro == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE) {
            mostrarAviso("O espaço do celular acabou e a gravação parou. O vídeo até aqui foi salvo.")
            return
        }
        val agora = SystemClock.elapsedRealtime()
        while (reinicios.isNotEmpty() && agora - reinicios.first() > 5 * 60_000L) reinicios.removeFirst()
        if (reinicios.size >= 4) {
            mostrarAviso("A câmera parou várias vezes. Toque em Gravar para tentar de novo.")
            return
        }
        reinicios.addLast(agora)
        if (erro != VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED)
            mostrarAviso("A gravação parou sozinha e eu voltei a gravar. O vídeo até aqui está salvo.")
        continuarEmendando(if (erro == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED) 150L else 1000L)
    }

    /* confere quantos quadros por segundo o celular gravou de verdade na primeira parte */
    private fun conferirQuadros(u: Uri) {
        fpsConferido = true
        val pediu60 = cam.qualidade.endsWith("60")
        Thread {
            val fps = Cortes.quadros(applicationContext, u) ?: return@Thread
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val real = Math.round(fps).toInt()
                fpsReal = real
                tvEtiqueta.text = tvEtiqueta.text.toString().replace(Regex("\\d+ FPS"), "$real FPS")
                if (pediu60 && fps < 45) mostrarAviso("Você pediu 60 quadros, mas o celular gravou a $real. Sem 60 quadros não sai câmera lenta.")
            }
        }.start()
    }
    private var fpsReal = 0

    /* câmera lenta boa precisa de 60 quadros por segundo */
    private fun daLenta() = if (fpsReal > 0) fpsReal > 45 else cam.quadrosPedidos >= 60

    /* ---------- placar e lances ---------- */

    private fun parteAtual() = if (gravacao != null) j.partes.size else 0

    private fun evento(tipo: String, desc: String): Evento {
        var parte = parteAtual()
        var t = tParte()
        // no segundo em que o app troca de arquivo, o lance fica no fim do arquivo anterior
        val ultima = j.partes.lastOrNull()
        if (parte == 0 && ultima != null && ultima.uri.isNotEmpty() && (depoisDeFechar != null || proximaEmenda)) {
            parte = j.partes.size
            t = ultima.dur
        }
        val e = Evento(System.nanoTime(), tipo, parte, t, System.currentTimeMillis(), j.placar(), j.setAtual, desc)
        j.eventos.add(e)
        return e
    }

    private fun empilhar(): Acao {
        val a = Acao(j.estadoPlacar())
        pilha.addLast(a)
        if (pilha.size > 200) pilha.removeFirst()
        return a
    }

    private fun salvar() = Repo.salvarGravacao(this, j)

    private fun tocar() = window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

    private fun ponto(t: Int) {
        if (j.extra) return
        tocar()
        val a = empilhar()
        j.pts[t]++
        a.ids += evento("ponto", "Ponto ${j.times[t]}").id
        salvar()
        atualizar()
        // a jogada acabou: bom momento para trocar de arquivo sem cortar nenhum rali
        if (gravacao != null && !pausado && depoisDeFechar == null && tParte() > parteBoa()) dividir()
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

    private fun lance(lento: Boolean = false) {
        tocar()
        val a = empilhar()
        val e = evento("lance", "Lance")
        e.lenta = lento
        a.ids += e.id
        salvar()
        atualizar()
        aviso(if (gravacao == null) "Lance marcado, mas a câmera não está gravando" else if (!lento) "Lance marcado: o vídeo vai pegar os 30 segundos antes"
            else if (daLenta()) "Lance marcado: normal e câmera lenta"
            else "Lance marcado, mas só normal: a câmera lenta precisa de 60 quadros")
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

    /* ---------- Insta360 por Wi-Fi ---------- */

    private fun ligarInsta() = conectarInsta { ok ->
        if (!ok) return@conectarInsta
        if (!j.som) mostrarAviso("Este jogo está sem som. Sem som, os dois vídeos são acertados só pela hora.")
        instaUso = true
        instaParada = false
        instaTexto = "preparando…"
        pintarInsta()
        Insta.pedir({ Insta.preparar(); Insta.estado() }) { r ->
            r.onSuccess { mostrarEstado(it); if (gravacao != null) gravarInsta() }
                .onFailure { instaTexto = "não respondeu"; pintarInsta(); mostrarAviso(it.message ?: "A Insta360 não respondeu") }
        }
    }

    /* a câmera começa junto com a primeira parte e só para no fim do jogo: as pausas são só do celular */
    private fun gravarInsta() {
        if (!instaUso || instaParada || instaGravando != null) return
        val x = Externa(System.currentTimeMillis(), 0L, "")
        instaGravando = x
        val ctx = applicationContext
        val id = j.id
        Insta.pedir({
            val antes = Insta.ultimoVideo   // aqui, na fila da câmera: a preparação já terminou
            val a = System.currentTimeMillis()
            Insta.gravar()
            Externa((a + System.currentTimeMillis()) / 2, 0L, antes)
        }) { r ->
            r.onSuccess { y ->
                if (instaGravando === x) { instaGravando = y; j.externas.add(y); salvar(); pintarInsta() }
                else encerrarInsta(ctx, id, y)   // mandaram parar antes de a câmera responder
            }.onFailure {
                if (instaGravando === x) instaGravando = null
                pintarInsta()
                mostrarAviso("A Insta360 não começou a gravar. ${it.message ?: ""} O celular continua gravando.")
            }
        }
    }

    private fun pararInsta() {
        val x = instaGravando ?: return
        instaGravando = null
        if (x !in j.externas) return   // ainda estava começando: para assim que ela responder
        encerrarInsta(applicationContext, j.id, x)
    }

    private fun encerrarInsta(ctx: Context, id: String, x: Externa) {
        x.fim = System.currentTimeMillis()
        if (x !in j.externas) j.externas.add(x)
        instaTexto = "parando…"
        pintarInsta()
        salvar()
        // continua mesmo com esta tela fechada; se falhar, os vídeos são procurados no cartão na hora de trazer
        Insta.pedir({
            val u = Insta.parar()
            Insta.anotarUltimo()
            Repo.mudar(ctx, id) { n -> n.externas.find { it.inicio == x.inicio }?.apply { urls = u; ate = Insta.ultimoVideo } }
            u
        }) { r ->
            r.onSuccess { x.urls = it; x.ate = Insta.ultimoVideo }
                .onFailure { android.widget.Toast.makeText(ctx, "A Insta360 não respondeu. Pare a gravação na própria câmera.", android.widget.Toast.LENGTH_LONG).show() }
            instaChecagem = 0L
            if (!isFinishing) pintarInsta()
        }
    }

    private fun mostrarEstado(e: Insta.Estado) {
        instaTexto = "bateria ${e.bateria}%" + when (e.cartao) {
            "pass", "" -> ""
            "noCard" -> " · SEM CARTÃO"
            "noSpace" -> " · CARTÃO CHEIO"
            else -> " · problema no cartão"
        }
        pintarInsta()
    }

    private fun conferirInsta(agora: Long) {
        if (!instaUso) return
        if (instaGravando != null) pintarInsta()
        if (agora - instaChecagem < 8_000L) return
        instaChecagem = agora
        Insta.pedir({ runCatching { Insta.estado() }.getOrElse { if (Insta.procurar(applicationContext)) Insta.estado() else throw it } }) { r ->
            if (isFinishing) return@pedir
            r.onSuccess { mostrarEstado(it) }.onFailure { instaTexto = if (instaGravando != null) "sem sinal: ela segue gravando" else "sem sinal"; pintarInsta() }
        }
    }

    private fun pintarInsta() {
        quadroExtra.some(!instaUso)
        val x = instaGravando
        val hora = if (x != null && x in j.externas) "● REC " + tempo(System.currentTimeMillis() - x.inicio) else if (x != null) "começando…" else "○ parada"
        tvInsta.text = "Insta360${if (Insta.modelo.contains("X")) " " + Insta.modelo.substringAfterLast(' ') else ""}\n$hora\n$instaTexto"
        tvInsta.setTextColor(if (instaTexto.startsWith("sem sinal") || "CARTÃO" in instaTexto) Cor.ALERTA else Cor.REDE)
    }

    /* confere a câmera antes do jogo e mostra uma lista do que está certo e do que falta */
    private fun testarInsta() = conectarInsta { ok ->
        if (!ok) return@conectarInsta
        val ctx = applicationContext
        val d = AlertDialog.Builder(this).setTitle("Testando a Insta360").setMessage("Espere uns 20 segundos…").setCancelable(false).show()
        Insta.pedir({ Insta.testar(ctx) { t -> runOnUiThread { if (d.isShowing) d.setMessage(t) } } }) { r ->
            if (isFinishing || isDestroyed) return@pedir
            d.dismiss()
            val l = r.getOrDefault(emptyList())
            AlertDialog.Builder(this).setTitle(if (l.isNotEmpty() && l.all { it.first }) "Insta360 pronta para o jogo" else "Insta360: veja o que falta")
                .setMessage(l.joinToString("\n\n") { (if (it.first) "✓ " else "✗ ") + it.second } + "\n\nO vídeo do teste ficou no cartão da câmera.")
                .setPositiveButton("Fechar", null).show()
        }
    }

    private fun menuInsta() {
        val itens = mutableListOf<Pair<String, () -> Unit>>()
        if (instaGravando != null) itens += "Parar só a Insta360" to { instaParada = true; pararInsta() }
        else if (gravacao != null) itens += "Começar a gravar na Insta360" to { instaParada = false; gravarInsta() }
        if (instaGravando == null && gravacao == null) itens += "Testar a Insta360" to { testarInsta() }
        itens += "Conectar de novo" to { ligarInsta() }
        if (instaGravando == null) itens += "Não usar a Insta360" to { instaUso = false; Insta.soltar(this); pintarInsta() }
        AlertDialog.Builder(this).setTitle("Insta360").setItems(itens.map { it.first }.toTypedArray()) { _, i -> itens[i].second() }.show()
    }

    /* botões de volume, ou um controle Bluetooth de selfie: marcam o lance sem encostar na tela */
    private fun eVolume(k: Int) = k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN

    override fun onKeyDown(k: Int, ev: KeyEvent): Boolean {
        if (!eVolume(k) || gravacao == null) return super.onKeyDown(k, ev)
        if (ev.repeatCount == 0) lance(k == KeyEvent.KEYCODE_VOLUME_DOWN)
        return true
    }

    override fun onKeyUp(k: Int, ev: KeyEvent): Boolean = if (eVolume(k) && gravacao != null) true else super.onKeyUp(k, ev)

    /* ---------- menus ---------- */

    private fun configuracoes() {
        val itens = mutableListOf<Pair<String, () -> Unit>>()
        if (!j.extra) {
            itens += "Trocar os lados dos times" to { j.lados = !j.lados; salvar(); atualizar() }
            itens += "Fechar o set agora" to { escolherVencedor() }
        }
        itens += "Qualidade do vídeo (agora: ${nomeQualidade(cam.qualidade)})" to { trocarQualidade() }
        itens += "Imagem (agora: ${nomeImagem(cam.modoImagem)})" to { ajustarImagem() }
        itens += (if (grade.visibility == View.VISIBLE) "Esconder a grade" else "Mostrar a grade para enquadrar") to {
            val v = grade.visibility != View.VISIBLE
            grade.some(!v)
            prefs.edit().putBoolean("grade", v).apply()
        }
        if (!j.extra) itens += (if (instaUso) "Insta360 (conectada)" else "Conectar a Insta360 pelo Wi-Fi") to { if (instaUso) menuInsta() else ligarInsta() }
        if (!j.extra && !instaUso && gravacao == null) itens += "Testar a Insta360" to { testarInsta() }
        itens += "Trocar a câmera (lente)" to { trocarLente() }
        if (j.doisCelulares) itens += "Como acertar os dois celulares" to { explicarPalma() }
        itens += "O que este celular aceita gravar" to {
            AlertDialog.Builder(this).setTitle("O que este celular aceita").setMessage(cam.relatorio()).setPositiveButton("Fechar", null).show()
        }
        itens += "Liberar espaço (abrir armazenamento)" to {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }
        }
        AlertDialog.Builder(this)
            .setTitle("Configurações")
            .setItems(itens.map { it.first }.toTypedArray()) { _, i -> itens[i].second() }
            .show()
    }

    private fun nomeImagem(m: String) = when (m) { "travada" -> "travada"; "ginasio" -> "ginásio"; else -> "automática" }

    private fun ajustarImagem() {
        val modos = arrayOf("auto", "travada", "ginasio")
        AlertDialog.Builder(this)
            .setTitle("Imagem")
            .setSingleChoiceItems(arrayOf(
                "Automática: a câmera se ajusta sozinha",
                "Travada: luz, cor e foco não mudam durante o jogo",
                "Ginásio: bola menos borrada e sem luz piscando"
            ), modos.indexOf(cam.modoImagem)) { d, i ->
                d.dismiss()
                if (cam.modoImagem != "auto" && modos[i] != "auto") {
                    // volta ao automático um instante, para medir a luz de agora
                    cam.imagem("auto")
                    relogio.postDelayed({ aplicarImagem(modos[i]) }, 1200)
                } else aplicarImagem(modos[i])
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun aplicarImagem(m: String) {
        aviso(runCatching { cam.imagem(m) }.getOrNull() ?: "Este celular não deixa o app controlar isso")
    }

    private fun rotuloZoom() = "%.1f×".format(java.util.Locale("pt", "BR"), cam.zoomAtual)

    private fun ajustarZoom() {
        val (menor, maior) = cam.limitesZoom()
        if (maior <= menor) { aviso("Esta lente não tem zoom"); return }
        val barra = SeekBar(this).apply {
            max = 100
            progress = ((cam.zoomAtual - menor) / (maior - menor) * 100).toInt()
            setPadding(dp(28), dp(16), dp(28), dp(16))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) {
                    if (!u) return
                    cam.zoom(menor + (maior - menor) * p / 100f)
                    btZoom.text = rotuloZoom()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        val d = AlertDialog.Builder(this)
            .setTitle("Zoom")
            .setView(barra)
            .setPositiveButton("Pronto", null)
            .setNeutralButton("Voltar para 1×") { _, _ -> cam.zoom(1f) }
            .setOnDismissListener { btZoom.text = rotuloZoom(); prefs.edit().putFloat("zoom", cam.zoomAtual).apply() }
            .show()
        // deixa ver a quadra enquanto mexe no zoom
        d.window?.apply { setDimAmount(0f); setGravity(Gravity.BOTTOM) }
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
        fpsConferido = false
        fpsReal = 0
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
            .setMessage("1. Comece a gravar nos dois celulares.\n2. Fique na frente das duas câmeras e bata uma palma forte.\n3. Na mesma hora, toque em Palma neste celular.\n\nNo fim, envie os vídeos do outro celular para este e toque em Juntar outro ângulo. O app acerta os dois pelo som. O outro celular usa o código #${j.codigo}.")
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
                    1 -> { pararInsta(); sair { finish() } }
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
        relogio.postDelayed({ uma() }, 10_000)
    }

    private fun finalizar() {
        j.encerrado = true
        pararInsta()
        salvar()
        sair {
            startActivity(Intent(this, JogoActivity::class.java).putExtra("id", j.id).putExtra("trazer", j.externas.isNotEmpty()))
            finish()
        }
    }

    override fun onDestroy() {
        relogio.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

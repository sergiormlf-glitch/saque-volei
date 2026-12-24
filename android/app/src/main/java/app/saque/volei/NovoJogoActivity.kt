package app.saque.volei

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/* Assistente de 3 passos: jogo, times, preparar o celular */
class NovoJogoActivity : AppCompatActivity() {
    private var passo = 1
    private var codigoExtra: String? = null
    private val prefs by lazy { getSharedPreferences("saque", MODE_PRIVATE) }

    private var nome = ""
    private var esporte = 0
    private var modo = "Amistoso"
    private var timeA = ""
    private var timeB = ""
    private var corA = CORES_TIMES[0].second
    private var corB = CORES_TIMES[1].second
    private var som = true
    private var dois = false
    private var insta = false
    private var qualidade = "1080p60"

    private lateinit var conteudo: FrameLayout
    private lateinit var tvPasso: TextView
    private lateinit var barra: LinearLayout
    private lateinit var btSeguir: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        codigoExtra = intent.getStringExtra("codigo")
        nome = "Jogo " + SimpleDateFormat("dd/MM", Locale.ROOT).format(Date())
        timeA = prefs.getString("timeA", "Meu time") ?: "Meu time"
        timeB = prefs.getString("timeB", "Adversário") ?: "Adversário"
        corA = prefs.getInt("corA", corA)
        corB = prefs.getInt("corB", corB)
        som = prefs.getBoolean("som", true)
        esporte = prefs.getInt("esporte", 0)
        modo = prefs.getString("modo", "Amistoso") ?: "Amistoso"
        qualidade = prefs.getString("qualidade", "1080p60") ?: "1080p60"

        val raiz = vertical().apply { setPadding(dp(18), dp(16), dp(18), dp(16)) }
        val topo = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        topo.addView(botao("←", Cor.NOITE, tam = 24f) { voltar() })
        tvPasso = texto("", 17f, Cor.REDE, negrito = true, cond = true).apply { gravity = Gravity.CENTER }
        topo.addView(tvPasso, lp(0, WRAP, 1f))
        topo.addView(botao("✕", Cor.NOITE, tam = 20f) { finish() })
        raiz.addView(topo)
        barra = horizontal()
        raiz.addView(barra, lp(MATCH, dp(6)).margem(this, cima = 6, baixo = 12))
        conteudo = FrameLayout(this)
        raiz.addView(ScrollView(this).apply { addView(conteudo) }, lp(MATCH, 0, 1f))
        btSeguir = botao("Continuar", Cor.DESTAQUE, Cor.NOITE, 20f) { seguir() }
        raiz.addView(btSeguir, lp(MATCH, dp(56)).margem(this, cima = 10))
        setContentView(raiz)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = voltar()
        })
        mostrar()
    }

    private val total get() = if (codigoExtra != null) 2 else 3

    private fun voltar() {
        if (passo > 1) { passo--; mostrar() } else finish()
    }

    private fun seguir() {
        lerCampos()
        if (passo < total) { passo++; mostrar() } else comecar()
    }

    private var campoNome: EditText? = null
    private var campoA: EditText? = null
    private var campoB: EditText? = null

    private fun lerCampos() {
        campoNome?.let { nome = it.text.toString().trim().ifEmpty { nome } }
        campoA?.let { timeA = it.text.toString().trim().ifEmpty { "Time A" } }
        campoB?.let { timeB = it.text.toString().trim().ifEmpty { "Time B" } }
    }

    private fun mostrar() {
        campoNome = null; campoA = null; campoB = null
        tvPasso.text = (if (codigoExtra != null) "Câmera extra" else "Gravar agora") + " · Passo $passo de $total"
        barra.removeAllViews()
        for (i in 1..total) {
            barra.addView(View(this).apply { background = fundo(if (i <= passo) Cor.DESTAQUE else Cor.QUADRA, dp(3).toFloat()) },
                lp(0, MATCH, 1f).margem(this, esq = 2, dir = 2))
        }
        conteudo.removeAllViews()
        val v = when {
            codigoExtra != null && passo == 1 -> passoExtra()
            passo == 1 -> passoJogo()
            passo == 2 && codigoExtra == null -> passoTimes()
            else -> passoPreparar()
        }
        conteudo.addView(v)
        btSeguir.text = if (passo == total) "Começar a gravar" else "Continuar"
    }

    private fun titulo(t: String) = texto(t, 30f, Cor.REDE, negrito = true, cond = true).apply { setPadding(0, 0, 0, dp(12)) }
    private fun secao(t: String) = texto(t, 16f, Cor.MUDO, negrito = true).apply { setPadding(0, dp(18), 0, dp(8)) }

    private fun campo(valor: String, dica: String) = EditText(this).apply {
        setText(valor)
        hint = dica
        setTextColor(Cor.REDE)
        setHintTextColor(Cor.MUDO)
        textSize = 18f
        isSingleLine = true
        background = fundo(Cor.QUADRA, dp(12).toFloat(), dp(1), Cor.LINHA)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setSelectAllOnFocus(true)
    }

    private fun opcao(t: String, sub: String, marcado: Boolean, acao: () -> Unit) = vertical().apply {
        background = fundo(if (marcado) Cor.LINHA else Cor.QUADRA, dp(14).toFloat(), if (marcado) dp(2) else 0, Cor.DESTAQUE)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(texto(t, 20f, Cor.REDE, negrito = true, cond = true))
        addView(texto(sub, 14f, Cor.MUDO))
        isClickable = true
        setOnClickListener { lerCampos(); acao(); mostrar() }
    }

    private fun passoJogo(): View {
        val c = vertical()
        c.addView(titulo("Dê um nome para esse jogo"))
        val n = campo(nome, "Ex.: Final do torneio")
        campoNome = n
        c.addView(n)
        c.addView(secao("Selecione o esporte"))
        val linha = horizontal()
        linha.addView(opcao("Vôlei", "6 x 6 · sets de 25", esporte == 0) { esporte = 0 }, lp(0, WRAP, 1f).margem(this, dir = 6))
        linha.addView(opcao("Vôlei", "2 x 2 · sets de 21", esporte == 1) { esporte = 1 }, lp(0, WRAP, 1f).margem(this, esq = 6))
        c.addView(linha)
        c.addView(secao("Selecione o modo de jogo"))
        val modos = listOf(
            Triple("Amistoso", "Partida livre, time x time", "Amistoso"),
            Triple("Campeonato", "Regras de set e fim de jogo", "Campeonato"),
            Triple("Treino", "Tudo livre, sem fim de set", "Treino")
        )
        for ((t, s, m) in modos) c.addView(opcao(t, s, modo == m) { modo = m }, lp().margem(this, baixo = 8))
        return c
    }

    private fun passoTimes(): View {
        val c = vertical()
        c.addView(titulo("Quem vai jogar?"))
        c.addView(secao("Time da esquerda"))
        val a = campo(timeA, "Nome do time")
        campoA = a
        c.addView(a)
        c.addView(cores(corA) { corA = it })
        c.addView(secao("Time da direita"))
        val b = campo(timeB, "Nome do time")
        campoB = b
        c.addView(b)
        c.addView(cores(corB) { corB = it })
        c.addView(chave("Gravar com som", som) { som = it }, lp().margem(this, cima = 18))
        c.addView(chave("Vou usar um segundo celular (câmera extra)", dois) { dois = it }, lp().margem(this, cima = 8))
        c.addView(chave("Vou usar uma Insta360 pelo Wi-Fi", insta) { insta = it }, lp().margem(this, cima = 8))
        return c
    }

    private fun cores(atual: Int, escolher: (Int) -> Unit): View {
        val l = horizontal().apply { setPadding(0, dp(10), 0, 0) }
        for ((nomeCor, cor) in CORES_TIMES) {
            val b = TextView(this).apply {
                contentDescription = nomeCor
                background = fundo(cor, dp(18).toFloat(), if (cor == atual) dp(3) else dp(1), if (cor == atual) Cor.DESTAQUE else Cor.LINHA)
                isClickable = true
                setOnClickListener { lerCampos(); escolher(cor); mostrar() }
            }
            l.addView(b, lp(0, dp(36), 1f).margem(this, esq = 3, dir = 3))
        }
        return l
    }

    private fun chave(t: String, ligado: Boolean, mudar: (Boolean) -> Unit) = SwitchCompat(this).apply {
        text = t
        textSize = 16f
        setTextColor(Cor.REDE)
        isChecked = ligado
        setOnCheckedChangeListener { _, v -> mudar(v) }
    }

    private fun passoExtra(): View {
        val c = vertical()
        c.addView(titulo("Câmera extra do jogo #$codigoExtra"))
        c.addView(texto("Este celular só grava. O placar e os lances ficam no celular principal.\n\nNo fim, abra este jogo e toque em Enviar os vídeos. No celular principal, toque em Juntar outro ângulo. O som fica sempre ligado, porque é por ele que o app acerta os dois vídeos.", 16f, Cor.MUDO))
        c.addView(secao("Nome do jogo"))
        val n = campo(nome, "Ex.: Final do torneio")
        campoNome = n
        c.addView(n)
        return c
    }

    private fun passoPreparar(): View {
        val c = vertical()
        c.addView(titulo("Prepare o celular"))
        c.addView(secao("Qualidade do vídeo"))
        val quals = listOf(
            Triple("1080p · 60 quadros", "Recomendado: tem câmera lenta. Cerca de 9 GB por hora", "1080p60"),
            Triple("4K · 30 quadros", "Mais detalhe, sem câmera lenta. Cerca de 18 GB por hora", "4k30"),
            Triple("4K · 60 quadros", "Detalhe e câmera lenta, se o celular aceitar. Esquenta mais. Cerca de 27 GB por hora", "4k60"),
            Triple("1080p · 30 quadros", "Para ginásio escuro, sem câmera lenta. Cerca de 5,5 GB por hora", "1080p30")
        )
        for ((t, sub, q) in quals) c.addView(opcao(t, sub, qualidade == q) { qualidade = q }, lp().margem(this, baixo = 8))
        c.addView(secao("Conferência"))
        val bat = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val nivel = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val escala = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (nivel >= 0) nivel * 100 / escala else -1
        val plug = (bat?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val batOk = plug || pct >= 50
        c.addView(item(batOk, "Bateria", if (pct < 0) "Não consegui ler" else "$pct%" + if (plug) ", carregando" else if (!batOk) ". Um jogo inteiro gasta muito: ligue o carregador" else ""))

        val livre = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(0L)
        val taxa = when (qualidade) { "4k30" -> 40.3e6; "4k60" -> 60.3e6; "1080p60" -> 20.3e6; else -> 12.3e6 }
        val horas = livre * 8.0 / taxa / 3600.0
        c.addView(item(horas >= 2, "Armazenamento", "Livre: %.1f GB, cabem umas %.1f horas de vídeo".format(Locale("pt", "BR"), livre / 1e9, horas)))

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val eco = pm.isPowerSaveMode
        c.addView(item(!eco, "Economia de energia", if (eco) "Ligada. Ela pode parar a gravação: desligue nos ajustes rápidos" else "Desligada"))

        c.addView(texto("Apoie o celular deitado, num lugar firme e alto, de onde ele veja a quadra inteira. Atrás da linha de fundo costuma ficar melhor.", 16f, Cor.MUDO).apply { setPadding(0, dp(18), 0, 0) })
        return c
    }

    private fun item(ok: Boolean, t: String, sub: String): View {
        val l = horizontal().apply {
            background = fundo(Cor.QUADRA, dp(12).toFloat())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            gravity = Gravity.CENTER_VERTICAL
        }
        l.addView(texto(if (ok) "✓" else "!", 24f, if (ok) Cor.OK else Cor.ALERTA, negrito = true).apply { gravity = Gravity.CENTER }, lp(dp(36), WRAP))
        val col = vertical()
        col.addView(texto(t, 17f, Cor.REDE, negrito = true))
        col.addView(texto(sub, 14f, Cor.MUDO))
        l.addView(col, lp(0, WRAP, 1f))
        val p = lp().margem(this, baixo = 8)
        l.layoutParams = p
        return l
    }

    private fun comecar() {
        val extra = codigoExtra != null
        prefs.edit().apply {
            putBoolean("som", som)
            putString("qualidade", qualidade)
            if (!extra) {
                putString("timeA", timeA); putString("timeB", timeB)
                putInt("corA", corA); putInt("corB", corB)
                putInt("esporte", esporte); putString("modo", modo)
            }
        }.apply()
        val j = Jogo(
            id = "j" + System.currentTimeMillis().toString(36),
            codigo = codigoExtra ?: Jogo.novoCodigo(),
            nome = nome,
            esporte = esporte,
            modo = if (extra) "Câmera extra" else modo,
            papel = if (extra) "extra" else if (dois) "principal" else "unico",
            times = arrayOf(timeA, timeB),
            cores = intArrayOf(corA, corB),
            som = som || dois || extra || insta,   // o som acerta os dois vídeos
            criado = System.currentTimeMillis()
        )
        Repo.salvar(this, j)
        startActivity(Intent(this, GravarActivity::class.java).putExtra("id", j.id).putExtra("insta", insta && !extra))
        finish()
    }
}

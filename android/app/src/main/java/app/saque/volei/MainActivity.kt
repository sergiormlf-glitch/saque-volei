package app.saque.volei

import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var lista: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = vertical().apply { setPadding(dp(18), dp(24), dp(18), dp(32)) }

        val topo = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        topo.addView(bola(), lp(dp(52), dp(52)).margem(this, dir = 12))
        val marca = vertical()
        marca.addView(texto("SAQUE", 40f, Cor.REDE, cond = true).apply { includeFontPadding = false })
        marca.addView(texto("Seu jogo de vôlei, gravado", 15f, Cor.MUDO))
        topo.addView(marca)
        col.addView(topo)

        // cartão principal: a bola sai pelo canto
        val principal = FrameLayout(this).apply {
            background = degrade(Cor.DESTAQUE, 0xFFFFB800.toInt(), dp(24).toFloat())
            clipToOutline = true
            isClickable = true
            toque(24)
            setOnClickListener { startActivity(Intent(this@MainActivity, NovoJogoActivity::class.java)) }
        }
        principal.addView(bola(), FrameLayout.LayoutParams(dp(170), dp(170), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, -dp(38), -dp(46)) })
        val dentro = vertical().apply { setPadding(dp(20), dp(20), dp(120), dp(22)) }
        dentro.addView(texto("Gravar agora", 32f, Cor.NOITE, cond = true))
        dentro.addView(texto("Placar, lances e câmera lenta", 16f, Cor.NOITE, negrito = true))
        principal.addView(dentro, FrameLayout.LayoutParams(MATCH, WRAP))
        col.addView(principal, lp().margem(this, cima = 22, baixo = 12))
        col.addView(vertical().apply {
            background = fundo(Cor.QUADRA, dp(20).toFloat(), dp(1), Cor.LINHA)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            addView(texto("Usar como segunda câmera", 22f, Cor.REDE, cond = true))
            addView(texto("Filme o mesmo jogo de outro ângulo", 15f, Cor.MUDO))
            isClickable = true
            toque(20)
            setOnClickListener { pedirCodigo() }
        })

        col.addView(texto("Meus jogos", 24f, Cor.REDE, cond = true).apply { setPadding(0, dp(28), 0, dp(8)) })
        lista = vertical()
        col.addView(lista)

        col.addView(texto("Os vídeos ficam na galeria, na pasta Movies/Saque. Nada é enviado para a internet.\nVersão " + (runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""), 13f, Cor.MUDO).apply {
            setPadding(0, dp(28), 0, 0); gravity = Gravity.CENTER
        })
        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        montarLista()
    }

    private fun pedirCodigo() {
        val campo = EditText(this).apply {
            hint = "Ex.: N4J"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(InputFilter.LengthFilter(3), InputFilter.AllCaps())
            textSize = 28f
            gravity = Gravity.CENTER
        }
        AlertDialog.Builder(this)
            .setTitle("Código do jogo")
            .setMessage("No celular principal, o código aparece no alto da tela de gravação.")
            .setView(campo)
            .setPositiveButton("Entrar") { _, _ ->
                val cod = campo.text.toString().trim().uppercase(Locale.ROOT)
                if (cod.length != 3) aviso("O código tem 3 letras ou números")
                else startActivity(Intent(this, NovoJogoActivity::class.java).putExtra("codigo", cod))
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun montarLista() {
        lista.removeAllViews()
        val jogos = Repo.todos(this)
        if (jogos.isEmpty()) {
            lista.addView(texto("Nenhum jogo ainda. Toque em Gravar agora.", 15f, Cor.MUDO))
            return
        }
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.ROOT)
        for (j in jogos) {
            val c = vertical().apply {
                background = fundo(Cor.QUADRA, dp(18).toFloat())
                toque(18)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = true
                setOnClickListener { abrir(j) }
            }
            val topo = horizontal()
            topo.addView(texto("${j.nomeEsporte} · ${j.modo}", 13f, Cor.MUDO), lp(0, WRAP, 1f))
            topo.addView(texto("#${j.codigo}", 13f, Cor.MUDO, negrito = true))
            c.addView(topo)
            c.addView(texto(j.nome, 19f, Cor.REDE, negrito = true, cond = true))
            val linha = if (j.extra) "Câmera extra" else "${j.times[0]}  ${j.sets[0]} x ${j.sets[1]}  ${j.times[1]}"
            c.addView(texto(linha, 16f))
            val status = (if (j.encerrado) "Encerrado" else "Em andamento") + " · " + fmt.format(Date(j.criado)) +
                " · ${j.eventos.count { it.tipo == "lance" }} lances"
            c.addView(texto(status, 13f, if (j.encerrado) Cor.MUDO else Cor.ALERTA))
            lista.addView(c, lp().margem(this, baixo = 10))
        }
    }

    private fun abrir(j: Jogo) {
        if (j.encerrado) {
            startActivity(Intent(this, JogoActivity::class.java).putExtra("id", j.id))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(j.nome)
            .setItems(arrayOf("Continuar gravando", "Ver lances")) { _, i ->
                val alvo = if (i == 0) GravarActivity::class.java else JogoActivity::class.java
                startActivity(Intent(this, alvo).putExtra("id", j.id))
            }
            .show()
    }
}

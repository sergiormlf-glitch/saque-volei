package app.saque.volei

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val PRE = 30_000L  // 30 segundos antes de cada lance no corte
const val POS = 3_000L   // 3 segundos depois
const val PRE_LENTA = 10_000L  // a câmera lenta pega os 10 segundos finais da jogada (e os 3 depois)
const val SEM_LENTA = "-"      // o vídeo não tem 60 quadros: não dá câmera lenta boa

class Evento(
    val id: Long,
    val tipo: String,
    val parte: Int,
    val tVideo: Long,
    val hora: Long,
    val placar: String,
    val set: Int,
    val desc: String,
    var corte: String = "",    // vídeo curto do lance (30 s antes + 3 s depois)
    var lenta: Boolean = false, // pediu também o vídeo em câmera lenta
    var corteLento: String = "",
    var juntos: String = ""    // vídeo pronto com as duas imagens
) {
    fun json(): JSONObject = JSONObject()
        .put("id", id).put("tipo", tipo).put("parte", parte).put("tVideo", tVideo)
        .put("hora", hora).put("placar", placar).put("set", set).put("desc", desc).put("corte", corte)
        .put("lenta", lenta).put("corteLento", corteLento).put("juntos", juntos)

    companion object {
        fun de(o: JSONObject) = Evento(
            o.optLong("id"), o.optString("tipo"), o.optInt("parte"), o.optLong("tVideo"),
            o.optLong("hora"), o.optString("placar"), o.optInt("set", 1), o.optString("desc"),
            o.optString("corte"), o.optBoolean("lenta"), o.optString("corteLento"), o.optString("juntos")
        )
    }
}

/* emenda = esta parte começou logo depois da anterior (troca automática de arquivo), sem pausa no meio */
class Parte(var nome: String, var uri: String = "", var inicio: Long = 0L, var dur: Long = 0L, var erro: String = "", var emenda: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("nome", nome).put("uri", uri).put("inicio", inicio).put("dur", dur).put("erro", erro).put("emenda", emenda)

    companion object {
        fun de(o: JSONObject) = Parte(o.optString("nome"), o.optString("uri"), o.optLong("inicio"), o.optLong("dur"), o.optString("erro"), o.optBoolean("emenda"))
    }
}

/* vídeo de outro celular ou câmera, juntado a este jogo. ajuste = correção feita à mão, em ms */
class Angulo(
    val uri: String, val nome: String, var ajuste: Long = 0L, var buscado: Boolean = false,
    val lance: Long = 0L,          // veio da câmera por Wi-Fi só para este lance
    val palpite: Ancora? = null,   // acerto pela hora, usado se o som não ajudar
    val lenta: String = "",        // o mesmo lance em câmera lenta
    var horaIni: Long = 0L,        // vídeo inteiro da câmera: quando começou, pelo relógio do celular
    val dur: Long = 0L,
    val arquivo: String = ""       // nome no cartão da câmera
) {
    fun json(): JSONObject = JSONObject().put("uri", uri).put("nome", nome).put("ajuste", ajuste).put("buscado", buscado)
        .put("lance", lance).put("lenta", lenta).put("horaIni", horaIni).put("dur", dur).put("arquivo", arquivo).apply { palpite?.let { put("palpite", it.json()) } }
    companion object {
        fun de(o: JSONObject) = Angulo(o.optString("uri"), o.optString("nome"), o.optLong("ajuste"), o.optBoolean("buscado"), o.optLong("lance"), o.optJSONObject("palpite")?.let { Ancora.de(it) }, o.optString("lenta"),
            o.optLong("horaIni"), o.optLong("dur"), o.optString("arquivo"))
    }
}

/* o mesmo instante nos dois vídeos: tMs na parte deste jogo = outroMs no arquivo do outro ângulo */
class Ancora(val parte: Int, val angulo: String, val tMs: Long, val outroMs: Long, val pelaHora: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("parte", parte).put("angulo", angulo).put("tMs", tMs).put("outroMs", outroMs).put("pelaHora", pelaHora)
    companion object {
        fun de(o: JSONObject) = Ancora(o.optInt("parte"), o.optString("angulo"), o.optLong("tMs"), o.optLong("outroMs"), o.optBoolean("pelaHora"))
    }
}

/*
 * Gravação feita numa câmera por Wi-Fi, ligada e parada por este celular. As horas são do relógio do celular.
 * antes e ate = nomes do último vídeo que já estava no cartão antes e depois dela.
 */
class Externa(val inicio: Long, var fim: Long, val antes: String, var ate: String = "", var urls: List<String> = emptyList(), var completa: Boolean = false) {
    /* se o app fechou antes de parar a câmera, vale o fim do último vídeo do celular */
    fun termina(j: Jogo): Long = if (fim > 0) fim else j.partes.lastOrNull()?.let { it.inicio + it.dur } ?: inicio

    fun json(): JSONObject = JSONObject().put("inicio", inicio).put("fim", fim).put("antes", antes).put("ate", ate).put("urls", JSONArray(urls)).put("completa", completa)
    companion object {
        fun de(o: JSONObject) = Externa(o.optLong("inicio"), o.optLong("fim"), o.optString("antes"), o.optString("ate"),
            o.optJSONArray("urls")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), o.optBoolean("completa"))
    }
}

class Jogo(
    val id: String,
    val codigo: String,
    var nome: String,
    val esporte: Int,          // 0 = vôlei 6x6, 1 = vôlei 2x2
    val modo: String,          // Amistoso, Campeonato, Treino
    val papel: String,         // unico, principal, extra
    val times: Array<String>,
    val cores: IntArray,
    val som: Boolean,
    val criado: Long
) {
    var pts = IntArray(2)
    var sets = IntArray(2)
    var setAtual = 1
    var lados = false
    var encerrado = false
    val parciais = mutableListOf<String>()
    val eventos = mutableListOf<Evento>()
    val partes = mutableListOf<Parte>()
    val angulos = mutableListOf<Angulo>()
    val ancoras = mutableListOf<Ancora>()
    val externas = mutableListOf<Externa>()
    val edicoes = mutableListOf<Edicao>()

    /* o acerto pelo som mais próximo deste ponto (até 3 min); null = o outro ângulo não mostra este momento */
    fun ancora(parte: Int, t: Long, lance: Long = 0L): Ancora? {
        val perto = ancoras.filter { it.parte == parte && kotlin.math.abs(it.tMs - t) < 180_000L && mostra(it, t) }
        // o vídeo trazido para este lance vale mais que o de um lance vizinho
        val doLance = if (lance == 0L) emptyList() else perto.filter { x -> angulos.any { it.uri == x.angulo && it.lance == lance } }
        return doLance.ifEmpty { perto }.minByOrNull { kotlin.math.abs(it.tMs - t) }
    }

    /* neste momento o outro vídeo já tinha começado e ainda não tinha acabado? */
    private fun mostra(x: Ancora, t: Long): Boolean {
        val a = angulos.find { it.uri == x.angulo } ?: return true
        val la = t + x.outroMs - x.tMs + a.ajuste
        return la >= 0 && (a.dur == 0L || la < a.dur)
    }

    val extra get() = papel == "extra"
    val doisCelulares get() = papel != "unico"
    val nomeEsporte get() = if (esporte == 0) "Vôlei 6x6" else "Vôlei 2x2"

    fun alvo(): Int = if (esporte == 0) (if (setAtual >= 5) 15 else 25) else (if (setAtual >= 3) 15 else 21)
    fun setsParaVencer(): Int = if (esporte == 0) 3 else 2
    fun placar(): String = "${pts[0]}x${pts[1]}"

    fun estadoPlacar(): JSONObject = JSONObject()
        .put("pts", JSONArray(pts.toList())).put("sets", JSONArray(sets.toList()))
        .put("setAtual", setAtual).put("lados", lados).put("parciais", JSONArray(parciais))

    fun voltarPlacar(o: JSONObject) {
        pts = intArr(o.getJSONArray("pts"))
        sets = intArr(o.getJSONArray("sets"))
        setAtual = o.getInt("setAtual")
        lados = o.getBoolean("lados")
        parciais.clear()
        val p = o.getJSONArray("parciais")
        for (i in 0 until p.length()) parciais.add(p.getString(i))
    }

    fun sufixoCamera(): String = when (papel) {
        "principal" -> "_cam1"
        "extra" -> "_cam2"
        else -> ""
    }

    fun nomeArquivo(n: Int): String {
        val base = nome.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "jogo" }
        return "Saque_${base}_${codigo}${sufixoCamera()}_parte$n"
    }

    fun json(): JSONObject {
        val o = JSONObject()
            .put("id", id).put("codigo", codigo).put("nome", nome).put("esporte", esporte)
            .put("modo", modo).put("papel", papel).put("times", JSONArray(times.toList()))
            .put("cores", JSONArray(cores.toList())).put("som", som).put("criado", criado)
            .put("encerrado", encerrado)
        o.put("placar", estadoPlacar())
        o.put("eventos", JSONArray().apply { eventos.forEach { put(it.json()) } })
        o.put("partes", JSONArray().apply { partes.forEach { put(it.json()) } })
        o.put("angulos", JSONArray().apply { angulos.forEach { put(it.json()) } })
        o.put("externas", JSONArray().apply { externas.forEach { put(it.json()) } })
        o.put("edicoes", JSONArray().apply { edicoes.forEach { put(it.json()) } })
        o.put("ancoras", JSONArray().apply { ancoras.forEach { put(it.json()) } })
        return o
    }

    companion object {
        private fun intArr(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }

        fun de(o: JSONObject): Jogo {
            val t = o.getJSONArray("times")
            val j = Jogo(
                o.getString("id"), o.optString("codigo"), o.optString("nome"), o.optInt("esporte"),
                o.optString("modo", "Amistoso"), o.optString("papel", "unico"),
                arrayOf(t.getString(0), t.getString(1)), intArr(o.getJSONArray("cores")),
                o.optBoolean("som", true), o.optLong("criado")
            )
            j.encerrado = o.optBoolean("encerrado")
            o.optJSONObject("placar")?.let { j.voltarPlacar(it) }
            o.optJSONArray("eventos")?.let { a -> for (i in 0 until a.length()) j.eventos.add(Evento.de(a.getJSONObject(i))) }
            o.optJSONArray("partes")?.let { a -> for (i in 0 until a.length()) j.partes.add(Parte.de(a.getJSONObject(i))) }
            o.optJSONArray("angulos")?.let { a -> for (i in 0 until a.length()) j.angulos.add(Angulo.de(a.getJSONObject(i))) }
            o.optJSONArray("ancoras")?.let { a -> for (i in 0 until a.length()) j.ancoras.add(Ancora.de(a.getJSONObject(i))) }
            o.optJSONArray("externas")?.let { a -> for (i in 0 until a.length()) j.externas.add(Externa.de(a.getJSONObject(i))) }
            o.optJSONArray("edicoes")?.let { a -> for (i in 0 until a.length()) j.edicoes.add(Edicao.de(a.getJSONObject(i))) }
            return j
        }

        fun novoCodigo(): String {
            val letras = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            return (1..3).map { letras.random() }.joinToString("")
        }
    }
}

object Repo {
    private fun pasta(c: Context) = File(c.filesDir, "jogos").apply { mkdirs() }

    @Synchronized
    fun salvar(c: Context, j: Jogo) {
        val tmp = File(pasta(c), j.id + ".tmp")
        tmp.writeText(j.json().toString())
        tmp.renameTo(File(pasta(c), j.id + ".json"))
    }

    fun carregar(c: Context, id: String): Jogo? =
        runCatching { Jogo.de(JSONObject(File(pasta(c), "$id.json").readText())) }.getOrNull()

    /*
     * Salva o jogo da tela de gravação sem apagar o que outra tela registrou nesse meio tempo
     * (vídeos dos lances e segundo ângulo): ela ainda salva uns segundos depois de Finalizar.
     */
    @Synchronized
    fun salvarGravacao(c: Context, j: Jogo) {
        if (!existe(c, j.id)) return   // o jogo foi apagado: não recria
        carregar(c, j.id)?.let { d ->
            val antes = d.eventos.associateBy { it.id }
            for (e in j.eventos) antes[e.id]?.let { x ->
                if (e.corte.isEmpty()) e.corte = x.corte
                if (e.corteLento.isEmpty()) e.corteLento = x.corteLento
                if (e.juntos.isEmpty()) e.juntos = x.juntos
                e.lenta = e.lenta || x.lenta
            }
            for (x in j.externas) d.externas.find { it.inicio == x.inicio }?.let { v ->
                if (x.urls.isEmpty()) x.urls = v.urls
                if (x.ate.isEmpty()) x.ate = v.ate
                x.completa = x.completa || v.completa
            }
            j.angulos.clear(); j.angulos.addAll(d.angulos)
            j.ancoras.clear(); j.ancoras.addAll(d.ancoras)
            j.edicoes.clear(); j.edicoes.addAll(d.edicoes)
        }
        salvar(c, j)
    }

    /* lê, muda e grava de uma vez, para duas tarefas em segundo plano não apagarem o trabalho uma da outra */
    @Synchronized
    fun mudar(c: Context, id: String, f: (Jogo) -> Unit): Jogo? {
        val j = carregar(c, id) ?: return null
        f(j)
        salvar(c, j)
        return j
    }

    fun todos(c: Context): List<Jogo> =
        (pasta(c).listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { f -> runCatching { Jogo.de(JSONObject(f.readText())) }.getOrNull() }
            .sortedByDescending { it.criado }

    fun existe(c: Context, id: String) = File(pasta(c), "$id.json").exists()

    fun apagar(c: Context, id: String) {
        File(pasta(c), "$id.json").delete()
    }
}

private val fmtHora = SimpleDateFormat("yyyy-MM-dd HH:mm:ss,SSS", Locale.ROOT)
fun horaReal(ms: Long): String = if (ms <= 0) "" else fmtHora.format(Date(ms))

fun rotulo(e: Evento): String = when (e.tipo) {
    "lance" -> if (e.lenta) "Lance (com câmera lenta)" else "Lance"
    "ponto" -> e.desc
    "fim_set" -> e.desc
    "pausa" -> "Pausa"
    "retoma" -> "Volta a gravar"
    "palma" -> "Palma (acerto dos dois celulares)"
    "inicio_video" -> "Começo do vídeo"
    "corrige" -> e.desc
    else -> e.desc
}

/* lista de lances para o editor de vídeo (abre no Excel e no Planilhas) */
fun csv(j: Jogo): String {
    val sb = StringBuilder()
    sb.append("parte;tempo;segundos;inicio_corte;fim_corte;tipo;descricao;placar;set;arquivo;hora_real;camera\n")
    val cam = when (j.papel) { "principal" -> "1"; "extra" -> "2"; else -> "" }
    for (e in j.eventos.sortedBy { it.hora }) {
        val arq = if (e.parte > 0) j.partes.getOrNull(e.parte - 1)?.nome ?: "" else ""
        val ini = if (e.tipo == "lance") tempo((e.tVideo - PRE).coerceAtLeast(0)) else ""
        val fim = if (e.tipo == "lance") tempo(e.tVideo + POS) else ""
        val desc = rotulo(e).replace(";", ",")
        sb.append(listOf(
            if (e.parte > 0) e.parte.toString() else "",
            if (e.parte > 0) tempo(e.tVideo) else "",
            if (e.parte > 0) "%.1f".format(Locale.ROOT, e.tVideo / 1000.0) else "",
            ini, fim, e.tipo, desc, if (j.extra) "" else e.placar, if (j.extra) "" else e.set.toString(),
            arq, horaReal(e.hora), cam
        ).joinToString(";")).append('\n')
    }
    return sb.toString()
}

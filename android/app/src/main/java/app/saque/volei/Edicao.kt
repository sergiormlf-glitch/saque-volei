package app.saque.volei

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

const val VER_CELULAR = 0
const val VER_OUTRO = 1
const val VER_LADO = 2
const val VER_CANTO = 3

/* a partir de t aparece esta imagem, nesta velocidade */
class Marca(val t: Long, val modo: Int, val lento: Boolean)

/* pedaço do vídeo pronto, no tempo da parte do jogo */
class Pedaco(val de: Long, val ate: Long, val modo: Int, val lento: Boolean) {
    val dura get() = (ate - de) * (if (lento) 2 else 1)
}

/*
 * Edição de um trecho filmado pelas duas câmeras. Tudo é guardado no tempo do vídeo do celular,
 * então cada corte, troca de imagem ou câmera lenta vale para as duas imagens ao mesmo tempo.
 * Os vídeos originais nunca mudam.
 */
class Edicao(val parte: Int, val ini: Long, val fim: Long) {
    var de = ini
    var ate = fim
    var trocado = false
    val marcas = mutableListOf(Marca(ini, VER_LADO, false))

    fun em(t: Long): Marca = marcas.lastOrNull { it.t <= t } ?: marcas.first()

    val mexida get() = de != ini || ate != fim || marcas.size > 1 || marcas[0].lento

    /* muda daqui até a próxima marca */
    fun marcar(t: Long, modo: Int = em(t).modo, lento: Boolean = em(t).lento) {
        // toque quase em cima de uma marca muda a própria marca, sem criar pedaços minúsculos
        val perto = marcas.filter { abs(it.t - t) < 300 }.minByOrNull { abs(it.t - t) }
        val onde = perto?.t ?: t.coerceIn(ini, fim)
        if (perto != null) marcas.remove(perto)
        marcas += Marca(onde, modo, lento)
        marcas.sortBy { it.t }
        var i = 1
        while (i < marcas.size) if (marcas[i].modo == marcas[i - 1].modo && marcas[i].lento == marcas[i - 1].lento) marcas.removeAt(i) else i++
    }

    fun comecar(t: Long): Boolean { if (t > ate - 1_000) return false; de = t.coerceAtLeast(ini); return true }
    fun terminar(t: Long): Boolean { if (t < de + 1_000) return false; ate = t.coerceAtMost(fim); return true }

    /* os pedaços na ordem, só dentro do que existe nos dois vídeos */
    fun pedacos(minimo: Long = de, maximo: Long = ate): List<Pedaco> {
        val a = maxOf(de, minimo)
        val z = minOf(ate, maximo)
        return marcas.mapIndexedNotNull { i, m ->
            val x = maxOf(m.t, a)
            val y = minOf(marcas.getOrNull(i + 1)?.t ?: fim, z)
            if (y > x) Pedaco(x, y, m.modo, m.lento) else null
        }
    }

    fun json(): JSONObject = JSONObject().put("parte", parte).put("ini", ini).put("fim", fim).put("de", de).put("ate", ate).put("trocado", trocado)
        .put("marcas", JSONArray().apply { marcas.forEach { put(JSONObject().put("t", it.t).put("modo", it.modo).put("lento", it.lento)) } })

    companion object {
        fun de(o: JSONObject) = Edicao(o.optInt("parte"), o.optLong("ini"), o.optLong("fim")).apply {
            de = o.optLong("de", ini)
            ate = o.optLong("ate", fim)
            trocado = o.optBoolean("trocado")
            o.optJSONArray("marcas")?.let { a ->
                if (a.length() > 0) { marcas.clear(); for (i in 0 until a.length()) a.getJSONObject(i).let { marcas += Marca(it.optLong("t"), it.optInt("modo"), it.optBoolean("lento")) } }
            }
        }
    }
}

/* o que montar: os dois vídeos e os pedaços. nulo em planejar() = os dois não mostram juntos este momento */
class Plano(val jogo: String, val outro: String, val diferenca: Long, val pedacos: List<Pedaco>, val trocado: Boolean) {
    val dura get() = pedacos.sumOf { it.dura }
}

fun Jogo.edicao(parte: Int, ini: Long, fim: Long): Edicao? = edicoes.find { it.parte == parte && it.ini == ini && it.fim == fim }

/* o trecho de um lance dentro da parte: 30 s antes e 3 depois */
fun Jogo.trechoDo(e: Evento): Pair<Long, Long> {
    val dur = partes[e.parte - 1].dur
    return (e.tVideo - PRE).coerceAtLeast(0) to (e.tVideo + POS).let { if (dur > 0) it.coerceAtMost(dur) else it }
}

/* duraOutro = tamanho do vídeo do outro ângulo, em ms (0 = não sei) */
fun Jogo.planejar(e: Evento, modo: Int, duraOutro: (String) -> Long): Plano? {
    val p = partes.getOrNull(e.parte - 1)?.takeIf { it.uri.isNotEmpty() } ?: return null
    val an = ancora(e.parte, e.tVideo) ?: return null
    val ang = angulos.find { it.uri == an.angulo } ?: return null
    val dif = an.outroMs - an.tMs + ang.ajuste
    val (ini, fim) = trechoDo(e)
    val ed = edicao(e.parte, ini, fim) ?: Edicao(e.parte, ini, fim).apply { marcar(ini, modo) }
    val dur = duraOutro(ang.uri)
    val ps = ed.pedacos(-dif, if (dur > 0) dur - dif else Long.MAX_VALUE)
    return if (ps.sumOf { it.dura } < 2_000) null else Plano(p.uri, ang.uri, dif, ps, ed.trocado)
}

/* lances com as duas imagens acertadas e ainda sem o vídeo montado */
fun Jogo.paraMontar(): List<Evento> = eventos.filter { e ->
    e.tipo == "lance" && e.juntos.isEmpty() && partes.getOrNull(e.parte - 1)?.uri?.isNotEmpty() == true && ancora(e.parte, e.tVideo)?.let { an ->
        val ang = angulos.find { it.uri == an.angulo } ?: return@let false
        // a outra câmera já filmava neste momento? (e ainda, quando se sabe o tamanho do vídeo dela)
        val la = e.tVideo + an.outroMs - an.tMs + ang.ajuste
        la > 0 && (ang.dur == 0L || la < ang.dur)
    } == true
}.sortedBy { it.hora }

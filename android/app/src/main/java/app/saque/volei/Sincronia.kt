package app.saque.volei

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Acerta dois vídeos do mesmo jogo pelo som. Não usa nada do Android, para poder ser testado no computador.
 * O som vira uma lista de "ataques" (quanto a energia subiu a cada 5 ms), em duas faixas:
 * o som inteiro e só os agudos (bola, apito, palma). Um trecho de um vídeo é procurado dentro do outro.
 */
const val QPS = 200          // medidas por segundo (uma a cada 5 ms)
const val JANELA_S = 30      // tamanho do trecho procurado
private const val PASSO_S = 30
private const val ESPALHA = 6

/* a = som inteiro, b = agudos; inicioMs = quando o som começa dentro do arquivo */
class Ataques(val a: FloatArray, val b: FloatArray, val inicioMs: Long)

class Medidor(private val taxa: Int) {
    private var a = FloatArray(1 shl 14)
    private var b = FloatArray(1 shl 14)
    private var n = 0
    private var amostra = 0L
    private var fimQuadro = taxa.toLong() / QPS
    private var somaA = 0.0
    private var somaB = 0.0
    private var conta = 0
    private var anterior = 0f

    fun bloco(x: ShortArray, n: Int, canais: Int) {
        var i = 0
        while (i + canais <= n) {
            // o primeiro canal basta: os microfones do celular ouvem a mesma jogada
            som(x[i] / 32768f)
            i += canais
        }
    }

    fun bloco(x: FloatArray, n: Int, canais: Int) {
        var i = 0
        while (i + canais <= n) { som(x[i]); i += canais }
    }

    fun som(x: Float) {
        val d = x - anterior
        anterior = x
        somaA += x * x
        somaB += d * d
        conta++
        amostra++
        if (amostra >= fimQuadro) {
            if (n == a.size) { a = a.copyOf(n * 2); b = b.copyOf(n * 2) }
            a[n] = ln(somaA / conta + 1e-7).toFloat()
            b[n] = ln(somaB / conta + 1e-8).toFloat()
            n++
            somaA = 0.0; somaB = 0.0; conta = 0
            fimQuadro = (n + 1L) * taxa / QPS
        }
    }

    fun fim(inicioMs: Long) = Ataques(subidas(a), subidas(b), inicioMs)

    /*
     * Quanto a energia subiu em 20 ms, acima do ruído de fundo, espalhado em ~60 ms: com os celulares
     * em lados opostos, o mesmo som chega a cada um com até 50 ms de diferença, conforme o ponto da quadra.
     */
    private fun subidas(e: FloatArray): FloatArray {
        val alto = FloatArray(n) { i -> if (i < 4) 0f else max(0f, max(e[i], e[i - 1]) - max(e[i - 3], e[i - 4])) }
        val m = alto.average().toFloat()
        val limpo = FloatArray(n) { i -> max(0f, alto[i] - 2 * m) }
        val soma = DoubleArray(n + 1)
        for (i in 0 until n) soma[i + 1] = soma[i] + limpo[i]
        return FloatArray(n) { i ->
            val x = max(0, i - ESPALHA)
            val y = min(n, i + ESPALHA + 1)
            ((soma[y] - soma[x]) / (y - x)).toFloat()
        }
    }
}

/* no ponto tMs da parte, o outro ângulo está em outroMs; forca = quanto o pico se destaca do ruído */
class Achado(val tMs: Long, val outroMs: Long, val forca: Double, val claro: Boolean)

class Sincronia(private val alvo: Ataques) {
    private val tam = alvo.a.size
    private val nfft: Int
    private val re: DoubleArray
    private val im: DoubleArray
    private val soma2 = DoubleArray(tam + 1)

    init {
        var k = 1
        while (k < tam + JANELA_S * QPS) k = k shl 1
        nfft = k
        re = DoubleArray(k)
        im = DoubleArray(k)
        val ma = alvo.a.average()
        val mb = alvo.b.average()
        for (i in 0 until tam) {
            re[i] = alvo.a[i] - ma
            im[i] = alvo.b[i] - mb
            soma2[i + 1] = soma2[i] + re[i] * re[i] + im[i] * im[i]
        }
        fft(re, im, false)
    }

    private fun buscar(p: Ataques) =
        if (p.a.size < 120 * QPS) pontos(p, 15, 10) else pontos(p)

    /* procura no alvo o trecho de 30 s que começa na medida "ini" e devolve o melhor lugar */
    private fun achar(p: Ataques, ini: Int, janela: Int): Achado? {
        val w = min(janela * QPS, min(p.a.size - ini, tam))
        if (w < 8 * QPS) return null
        val xr = DoubleArray(nfft)
        val xi = DoubleArray(nfft)
        var ma = 0.0
        var mb = 0.0
        for (i in 0 until w) { ma += p.a[ini + i]; mb += p.b[ini + i] }
        ma /= w; mb /= w
        var energia = 0.0
        for (i in 0 until w) {
            xr[i] = p.a[ini + i] - ma
            xi[i] = p.b[ini + i] - mb
            energia += xr[i] * xr[i] + xi[i] * xi[i]
        }
        if (energia < 1e-3) return null
        fft(xr, xi, false)
        for (i in 0 until nfft) {
            val r = re[i] * xr[i] + im[i] * xi[i]
            val m = im[i] * xr[i] - re[i] * xi[i]
            xr[i] = r; xi[i] = m
        }
        fft(xr, xi, true)
        val ultimo = tam - w
        var melhor = -1
        var pico = 0.0
        var q = 0.0
        for (i in 0..ultimo) {
            val v = xr[i] / sqrt(energia * (soma2[i + w] - soma2[i]) + 1e-9)
            xr[i] = v
            q += v * v
            if (v > pico) { pico = v; melhor = i }
        }
        if (melhor < 0) return null
        var segundo = 0.0
        for (i in 0..ultimo) if (i < melhor - QPS / 2 || i > melhor + QPS / 2) segundo = max(segundo, xr[i])
        // desvio esperado do acaso: 1/raiz(medidas); se o som repete muito, usa o desvio real
        val ruido = max(1.0 / sqrt(w.toDouble()), if (ultimo > 5 * QPS) sqrt(q / (ultimo + 1)) else 0.0)
        val forca = pico / ruido
        if (forca < 5.0) return null
        return Achado(p.inicioMs + ini * 1000L / QPS, alvo.inicioMs + melhor * 1000L / QPS, forca, forca > 9 && pico > segundo * 1.5)
    }

    /*
     * Procura vários trechos da parte dentro do alvo. Mais de um ponto cobre as pausas
     * e a pequena diferença de velocidade entre os relógios dos aparelhos.
     */
    fun pontos(p: Ataques, janela: Int = JANELA_S, passo: Int = PASSO_S): List<Achado> {
        val lista = ArrayList<Achado>()
        var ini = 0
        while (ini < p.a.size) {
            achar(p, ini, janela)?.let { lista += it }
            ini += passo * QPS
        }
        if (p.a.size > (janela + 10) * QPS) achar(p, p.a.size - janela * QPS, janela)?.let { if (it.tMs > (lista.lastOrNull()?.tMs ?: -1)) lista += it }
        // vale o ponto que se destaca muito, ou o que concorda com outro trecho: por acaso,
        // dois trechos quase nunca apontam para a mesma diferença de tempo
        return lista.filter { x -> x.claro || lista.any { it !== x && kotlin.math.abs((it.outroMs - it.tMs) - (x.outroMs - x.tMs)) < 120 } }
    }

    companion object {
        /* os dois mostram o mesmo momento em (tMs do primeiro, outroMs do segundo); procura sempre o mais curto no mais longo */
        fun acertar(p: Ataques, outro: Ataques): List<Achado> {
            val l = if (outro.a.size >= p.a.size) Sincronia(outro).buscar(p)
            else Sincronia(p).buscar(outro).map { Achado(it.outroMs, it.tMs, it.forca, it.claro) }.sortedBy { it.tMs }
            // o som varia conforme o lugar da jogada: usa a diferença do meio entre os 5 pontos vizinhos que concordam
            return l.map { x ->
                val d = l.filter { kotlin.math.abs((it.outroMs - it.tMs) - (x.outroMs - x.tMs)) < 120 }
                    .sortedBy { kotlin.math.abs(it.tMs - x.tMs) }.take(5).map { it.outroMs - it.tMs }.sorted()
                Achado(x.tMs, x.tMs + d[d.size / 2], x.forca, x.claro)
            }
        }

        fun fft(re: DoubleArray, im: DoubleArray, inversa: Boolean) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j or bit
                if (i < j) {
                    val a = re[i]; re[i] = re[j]; re[j] = a
                    val b = im[i]; im[i] = im[j]; im[j] = b
                }
            }
            val s = if (inversa) 1 else -1
            val cs = DoubleArray(n / 2) { cos(2 * PI * it / n) }
            val sn = DoubleArray(n / 2) { s * sin(2 * PI * it / n) }
            var len = 2
            while (len <= n) {
                val meio = len / 2
                val salto = n / len
                var i = 0
                while (i < n) {
                    for (k in 0 until meio) {
                        val c = cs[k * salto]
                        val d = sn[k * salto]
                        val u = i + k
                        val v = u + meio
                        val r = re[v] * c - im[v] * d
                        val m = re[v] * d + im[v] * c
                        re[v] = re[u] - r; im[v] = im[u] - m
                        re[u] += r; im[u] += m
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inversa) for (i in 0 until n) { re[i] /= n; im[i] /= n }
        }
    }
}

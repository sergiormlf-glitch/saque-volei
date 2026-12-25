package app.saque.volei

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.os.Looper
import android.os.PatternMatcher
import android.provider.MediaStore
import android.text.InputType
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/*
 * Câmera Insta360 (X3, X4, X5…) pelo Wi-Fi dela, com o protocolo aberto e oficial da Insta360 (OSC).
 * Liga e para a gravação, mostra bateria e cartão, e lê os vídeos direto do cartão da câmera.
 * A imagem ao vivo não faz parte deste protocolo: só vem com o pacote que a Insta360 entrega a quem pede.
 */
object Insta {
    var base = "http://192.168.42.1"
    @Volatile var rede: Network? = null
    @Volatile var modelo = ""
        private set
    @Volatile var ligada = false
        private set
    /* último vídeo que já estava no cartão: o que vier depois é da gravação nova */
    @Volatile var ultimoVideo = ""
        private set

    class Estado(val bateria: Int, val cartao: String)
    class Falha(msg: String) : IOException(msg)

    // a câmera pede um comando de cada vez: o próximo só depois da resposta do anterior
    private val fila = Executors.newSingleThreadExecutor()
    private val tela = Handler(Looper.getMainLooper())

    /* roda na fila da câmera e devolve o resultado na tela */
    fun <T> pedir(tarefa: () -> T, fim: (Result<T>) -> Unit) {
        fila.execute { val r = runCatching(tarefa); tela.post { fim(r) } }
    }

    private fun abrir(caminho: String): HttpURLConnection {
        val u = URL(if (caminho.startsWith("http")) caminho else base + caminho)
        val c = (rede?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
        c.connectTimeout = 4_000
        c.readTimeout = 20_000
        return c
    }

    private fun chamar(caminho: String, corpo: JSONObject? = null, espera: Int = 20_000): JSONObject {
        val c = abrir(caminho)
        try {
            c.readTimeout = espera
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("X-XSRF-Protected", "1")
            if (corpo != null || caminho == "/osc/state") {
                val b = (corpo?.toString() ?: "").toByteArray()
                c.requestMethod = "POST"
                c.setRequestProperty("Content-Type", "application/json;charset=utf-8")
                c.doOutput = true
                c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            val s = (if (c.responseCode < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            val r = runCatching { JSONObject(s) }.getOrNull() ?: throw Falha("A câmera respondeu algo que não entendi")
            r.optJSONObject("error")?.let { throw Falha(explicar(it.optString("code").trim(), it.optString("message"))) }
            return r
        } finally {
            c.disconnect()
        }
    }

    private fun explicar(codigo: String, msg: String) = when (codigo) {
        "unactivated" -> "Ative a câmera uma vez no app da Insta360"
        "disabledCommand" -> "A câmera está ocupada ou em outro modo. Deixe a câmera na tela de vídeo"
        else -> "A câmera recusou: " + msg.ifEmpty { codigo }
    }

    private fun comando(nome: String, par: JSONObject? = null, espera: Int = 20_000): JSONObject =
        chamar("/osc/commands/execute", JSONObject().put("name", nome).apply { if (par != null) put("parameters", par) }, espera)

    /* ---------- conexão ---------- */

    /* a câmera está respondendo em algum Wi-Fi que o celular já usa? (fora da tela principal) */
    fun procurar(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val redes: List<Network?> = cm.allNetworks.filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        for (r in (listOf(rede) + redes).filterNotNull().distinct()) {
            rede = r
            if (runCatching { apresentar() }.isSuccess) { ligada = true; return true }
        }
        rede = null
        ligada = false
        return false
    }

    private fun apresentar() {
        val i = chamar("/osc/info", espera = 5_000)
        if (i.optString("model").isEmpty()) throw Falha("Não é uma câmera")
        modelo = i.optString("model")
    }

    private var pedido: ConnectivityManager.NetworkCallback? = null

    /* o Android mostra a janela com os Wi-Fi de câmera por perto; a internet do celular continua pelos dados móveis */
    fun entrarNoWifi(c: Context, senha: String, fim: (Boolean) -> Unit) {
        val cm = c.applicationContext.getSystemService(ConnectivityManager::class.java)
        soltar(c)
        val alvo = WifiNetworkSpecifier.Builder().setSsidPattern(PatternMatcher("X", PatternMatcher.PATTERN_PREFIX))
            .apply { if (senha.length in 8..63) setWpa2Passphrase(senha) }.build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(alvo).build()
        var respondeu = false
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                rede = n
                pedir({ procurar(c.applicationContext) }) { r -> if (!respondeu) { respondeu = true; fim(r.getOrDefault(false)) } }
            }
            override fun onUnavailable() { tela.post { if (!respondeu) { respondeu = true; fim(false) } } }
            override fun onLost(n: Network) { if (rede == n) { rede = null; ligada = false } }
        }
        pedido = cb
        cm.requestNetwork(req, cb, tela, 90_000)
    }

    fun soltar(c: Context) {
        pedido?.let { runCatching { c.applicationContext.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        pedido = null
        rede = null
        ligada = false
    }

    /* ---------- gravação ---------- */

    fun estado(): Estado {
        try {
            val s = chamar("/osc/state", espera = 6_000).getJSONObject("state")
            ligada = true
            return Estado(Math.round(s.optDouble("batteryLevel", 0.0) * 100).toInt(), s.optString("_cardState"))
        } catch (e: Exception) {
            ligada = false
            throw e
        }
    }

    /* deixa a câmera em vídeo e anota o que já está no cartão, para começar a gravar na hora */
    fun preparar() {
        val modo = runCatching {
            comando("camera.getOptions", JSONObject().put("optionNames", JSONArray(listOf("captureMode"))))
                .getJSONObject("results").getJSONObject("options").optString("captureMode")
        }.getOrDefault("")
        // só troca se precisar: trocar o modo pode tirar a câmera da opção de uma lente só
        if (modo != "video") comando("camera.setOptions", JSONObject().put("options", JSONObject().put("captureMode", "video")))
        anotarUltimo()
    }

    fun anotarUltimo() { ultimoVideo = runCatching { videos().maxOfOrNull { nome(it) } ?: "0" }.getOrDefault(ultimoVideo) }

    fun gravar() { comando("camera.startCapture") }

    /* para e devolve os endereços dos vídeos no cartão (pode vir vazio) */
    fun parar(): List<String> = enderecos(comando("camera.stopCapture", espera = 40_000).optJSONObject("results")?.optJSONArray("fileUrls"))

    private fun enderecos(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

    fun nome(url: String) = url.substringAfterLast('/')

    /* todos os vídeos do cartão (sem as cópias pequenas "LRV") */
    fun videos(): List<String> {
        val achados = LinkedHashSet<String>()
        for (pagina in 0 until 20) {
            val antes = achados.size
            val r = comando("camera.listFiles", JSONObject().put("fileType", "video").put("entryCount", 100).put("maxThumbSize", 0)
                .apply { if (pagina > 0) put("startPosition", pagina * 100) }).optJSONObject("results") ?: break
            val e = r.optJSONArray("entries") ?: break
            for (i in 0 until e.length()) achados += e.getJSONObject(i).optString("fileUrl")
            if (achados.size == antes || achados.size >= r.optInt("totalEntries")) break
        }
        return achados.filter { nome(it).startsWith("VID", true) }
    }

    /* ---------- vídeos ---------- */

    /* os arquivos de uma gravação, em ordem; a câmera divide gravações longas em vários */
    fun arquivosDe(x: Externa): List<String> {
        val novos = runCatching { videos().filter { nome(it) > x.antes && (x.ate.isEmpty() || nome(it) <= x.ate) } }.getOrDefault(emptyList())
        return (if (x.antes.isNotEmpty() && novos.isNotEmpty()) novos else x.urls).distinct().sortedBy { nome(it) }
    }

    /* lê um vídeo que está na câmera, só os pedaços pedidos, sem baixar o arquivo inteiro */
    class Leitor(private val url: String) : MediaDataSource() {
        private val bloco = 1 shl 20
        private val guardados = object : LinkedHashMap<Long, ByteArray>(32, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>?) = size > 24
        }
        private var con: HttpURLConnection? = null
        private var fluxo: InputStream? = null
        private var pos = -1L
        private var tamanho = -1L

        init { ir(0) }

        private fun ir(p: Long) {
            soltar()
            val c = abrir(url)
            c.readTimeout = 8_000   // Wi-Fi parado: desiste logo e tenta de novo
            c.setRequestProperty("Range", "bytes=$p-")
            val cod = c.responseCode
            if (cod != 206) { c.disconnect(); throw Falha(if (cod == 200) SEM_PEDACOS else "A câmera não entregou o vídeo ($cod)") }
            tamanho = c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: throw Falha(SEM_PEDACOS)
            con = c
            fluxo = c.inputStream
            pos = p
        }

        private fun ler(n: Long): ByteArray {
            guardados[n]?.let { return it }
            val ini = n * bloco
            val total = minOf(bloco.toLong(), tamanho - ini).toInt()
            var ultimo: IOException? = null
            // o Wi-Fi pode falhar um instante: tenta de novo antes de desistir
            for (tentativa in 0 until 4) {
                try {
                    if (pos != ini || fluxo == null) ir(ini)
                    val b = ByteArray(total)
                    var k = 0
                    while (k < total) {
                        val r = fluxo!!.read(b, k, total - k)
                        if (r < 0) throw IOException("a conexão caiu")
                        k += r
                    }
                    pos = ini + total
                    guardados[n] = b
                    return b
                } catch (e: IOException) {
                    ultimo = e
                    soltar()
                    Thread.sleep(400L * (tentativa + 1))
                }
            }
            throw ultimo!!
        }

        @Synchronized
        override fun readAt(p: Long, b: ByteArray, of: Int, n: Int): Int {
            if (p >= tamanho) return -1
            if (n == 0) return 0
            var feito = 0
            while (feito < n && p + feito < tamanho) {
                val aqui = p + feito
                val d = ler(aqui / bloco)
                val dentro = (aqui % bloco).toInt()
                val q = minOf(n - feito, d.size - dentro)
                System.arraycopy(d, dentro, b, of + feito, q)
                feito += q
            }
            return feito
        }

        override fun getSize() = tamanho
        private fun soltar() { con?.disconnect(); con = null; fluxo = null; pos = -1 }
        // o Android chama isto depois de cada leitura, e a mesma fonte é usada de novo: só solta a conexão
        @Synchronized
        override fun close() = soltar()
    }

    const val SEM_PEDACOS = "A câmera não deixa ler só um pedaço do vídeo"
    const val CANCELADO = "Parei de trazer o vídeo"
    private const val PASTA = "Movies/Saque/Insta360"
    private const val FOLGA = 8_000L   // a hora dos dois aparelhos não bate certinho: pega um pouco mais dos dois lados

    /* lances que a câmera filmou e que ainda não vieram para o celular */
    fun faltando(j: Jogo): List<Evento> = j.eventos.filter { e ->
        e.tipo == "lance" && j.partes.getOrNull(e.parte - 1)?.uri?.isNotEmpty() == true &&
            j.externas.any { e.hora in it.inicio..(it.termina(j) + 2_000) } && j.angulos.none {
                it.lance == e.id || (it.dur > 0 && e.hora in it.horaIni..(it.horaIni + it.dur)) }
    }.sortedBy { it.hora }

    private const val EM_360 = "A câmera está em 360 (imagem redonda). Na câmera, troque para LENTE ÚNICA, em 1080p ou 4K"

    private fun quadrado(m: MediaMetadataRetriever): Boolean {
        val w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        return w != null && w == m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
    }

    /*
     * Traz da câmera só o trecho de cada lance, sem perder qualidade, e junta ao jogo como outro ângulo.
     * Devolve quantos trouxe. O acerto fino é feito depois pelo som; o palpite pela hora fica guardado
     * para o caso de o som não ajudar.
     */
    fun trazer(c: Context, id: String, progresso: (String) -> Unit): Int {
        cancelar = false
        val j = Repo.carregar(c, id) ?: return 0
        val lances = faltando(j)
        var feitos = 0
        for (x in j.externas) {
            val parou = x.termina(j)
            val meus = lances.filter { it.hora in x.inicio..(parou + 2_000) }
            if (meus.isEmpty()) continue
            progresso("Procurando os vídeos na câmera…")
            val urls = arquivosDe(x)
            if (urls.isEmpty()) throw Falha("Não achei esta gravação no cartão da câmera")
            if (urls.any { it.endsWith(".insv", true) })
                throw Falha("A câmera gravou em 360. Exporte o vídeo no app da Insta360 e use Juntar outro ângulo. Da próxima vez, use o modo de uma lente só.")
            // quando cada arquivo começou, pelo relógio do celular
            val abertas = ArrayList<MediaDataSource>()
            try {
            for (u in urls) abertas += fonte(c, u, progresso)
            if (abertas.any { x -> MediaMetadataRetriever().let { m -> m.setDataSource(x); quadrado(m).also { m.release() } } })
                throw Falha(EM_360)
            val duracoes = abertas.map { duracao(it) }
            val total = duracoes.sum()
            var ini = if (total + 15_000 < parou - x.inicio) parou - total else x.inicio
            for (k in urls.indices) {
                val fim = ini + duracoes[k]
                for (e in meus) {
                    if (e.hora !in ini until fim + (if (k == urls.lastIndex) 5_000 else 0)) continue
                    if (cancelar) throw Falha(CANCELADO)
                    progresso("Trazendo da câmera: lance ${feitos + 1} de ${lances.size}…")
                    val de = (e.hora - PRE - FOLGA - ini).coerceAtLeast(0)
                    val ate = (e.hora + POS + FOLGA - ini).coerceAtMost(duracoes[k])
                    val nome = j.nomeArquivo(e.parte).substringBefore("_cam").substringBefore("_parte") + "_insta_lance%02d".format(
                        j.eventos.filter { it.tipo == "lance" }.sortedBy { it.hora }.indexOfFirst { it.id == e.id } + 1)
                    var comeco = de
                    val r = Cortes.cortar(c, listOf(Cortes.Trecho(Uri.EMPTY, de, ate, abertas[k])), nome, pasta = PASTA) { comeco = it } ?: throw Falha("A conexão com a câmera caiu no meio do lance. Chegue perto dela e tente de novo.")
                    val noLance = e.hora - ini - comeco
                    val lenta = if (e.lenta && (Cortes.quadros(c, r) ?: 0.0) > 45)
                        Cortes.cortar(c, listOf(Cortes.Trecho(r, noLance - PRE_LENTA, noLance + POS)), nome + "_lenta", 2, PASTA)?.toString() ?: "" else ""
                    val a = Angulo(r.toString(), "$nome.mp4", lance = e.id, lenta = lenta,
                        palpite = Ancora(e.parte, r.toString(), e.tVideo, noLance, true))
                    Repo.mudar(c, id) { n -> n.angulos.add(a) }
                    feitos++
                }
                ini = fim
            }
            } finally { abertas.forEach { largar(it) } }
        }
        return feitos
    }

    @Volatile var cancelar = false

    /* o jogo todo que a câmera gravou, copiado para o celular. Devolve quantos arquivos trouxe */
    fun trazerTudo(c: Context, id: String, progresso: (String) -> Unit): Int {
        cancelar = false
        val j = Repo.carregar(c, id) ?: return 0
        var feitos = 0
        progresso("Procurando os vídeos na câmera…")
        // primeiro soma tudo, para avisar logo se não couber
        val listas = j.externas.filter { !it.completa }.map { x ->
            val urls = arquivosDe(x)
            if (urls.isEmpty()) throw Falha("Não achei esta gravação no cartão da câmera")
            if (urls.any { it.endsWith(".insv", true) })
                throw Falha("A câmera gravou em 360. Exporte o vídeo no app da Insta360 e use Juntar outro ângulo. Da próxima vez, use o modo de uma lente só.")
            // 360 com nome .mp4: olha o tamanho da imagem antes de copiar gigabytes
            urls.firstOrNull()?.let { u ->
                val em360 = runCatching { Leitor(u).use { x -> MediaMetadataRetriever().let { m -> m.setDataSource(x); quadrado(m).also { m.release() } } } }.getOrDefault(false)
                if (em360) throw Falha(EM_360)
            }
            x to urls
        }
        fun veio(u: String) = j.angulos.find { it.arquivo == nome(u) }
        val tamanhos = listas.flatMap { it.second }.filter { veio(it) == null }.associateWith { tamanho(it) }
        val total = tamanhos.values.sum()
        val livre = (c.getExternalFilesDir(null) ?: c.filesDir).usableSpace
        if (total > livre - 1_000_000_000L) throw Falha("O jogo inteiro tem ${gb(total)} e o celular só tem ${gb(livre)} livres. Libere espaço ou traga só os lances.")
        var antes = 0L
        val t0 = System.nanoTime()
        for ((x, urls) in listas) {
            var ini = x.inicio
            val vieram = ArrayList<String>()
            for ((k, u) in urls.withIndex()) {
                val ja = veio(u)
                if (ja != null) { ini = ja.horaIni + ja.dur; vieram += ja.uri; continue }
                val base = antes
                val nomeArq = j.nomeArquivo(0).substringBefore("_parte0").substringBefore("_cam") + "_insta_inteiro_" + nome(u).substringBeforeLast('.')
                val uri = copiar(c, u, nomeArq) { feito ->
                    val f = base + feito
                    val seg = (System.nanoTime() - t0) / 1e9
                    val falta = if (seg > 5 && f > 0) ((total - f) / (f / seg) / 60).toLong() + 1 else 0
                    progresso("Trazendo o jogo inteiro: ${if (total > 0) f * 100 / total else 0}% de ${gb(total)}" + (if (falta > 0) " · falta uns $falta min" else ""))
                }
                antes += tamanhos[u] ?: 0L
                val dur = Montagem.duracao(c, uri.toString())
                if (dur <= 0) { runCatching { c.contentResolver.delete(uri, null, null) }; throw Falha("O vídeo veio, mas o celular não conseguiu ler") }
                val hora = ini
                Repo.mudar(c, id) { n -> n.angulos.add(Angulo(uri.toString(), "$nomeArq.mp4", horaIni = hora, dur = dur, arquivo = nome(u))) }
                vieram += uri.toString()
                ini += dur
                feitos++
            }
            Repo.mudar(c, id) { n ->
                n.externas.find { it.inicio == x.inicio }?.completa = true
                // faltou o começo no cartão: conta de trás para a frente, a partir da hora em que a câmera parou
                val parou = x.termina(n)
                val meus = n.angulos.filter { it.uri in vieram }
                if (meus.sumOf { it.dur } + 15_000 < parou - x.inicio) { val d = parou - meus.maxOf { it.horaIni + it.dur }; meus.forEach { it.horaIni += d } }
            }
        }
        return feitos
    }

    private fun gb(b: Long) = if (b < 1_000_000_000) "${b / 1_000_000} MB" else "%.1f GB".format(java.util.Locale("pt", "BR"), b / 1e9)

    private fun tamanho(url: String): Long {
        val con = abrir(url)
        try {
            if (con.responseCode != 200) throw Falha("A câmera não entregou o vídeo (${con.responseCode})")
            return con.contentLengthLong.coerceAtLeast(0)
        } finally { con.disconnect() }
    }

    /* copia um arquivo para a galeria; se o Wi-Fi cair, continua de onde parou */
    private fun copiar(c: Context, url: String, nome: String, andou: (Long) -> Unit): Uri {
        val cr = c.contentResolver
        val destino = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$nome.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, PASTA)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw Falha("Não consegui criar o vídeo no celular")
        try {
            cr.openFileDescriptor(destino, "rw")!!.use { pfd ->
                val o = FileOutputStream(pfd.fileDescriptor).channel
                val b = ByteArray(1 shl 18)
                var feito = 0L
                var total = -1L
                var falhas = 0
                var avisado = 0L
                while (total < 0 || feito < total) {
                    var con: HttpURLConnection? = null
                    try {
                        con = abrir(url)
                        con.readTimeout = 8_000
                        if (feito > 0) con.setRequestProperty("Range", "bytes=$feito-")
                        val cod = con.responseCode
                        if (cod != 200 && cod != 206) throw Falha("A câmera não entregou o vídeo ($cod)")
                        if (cod == 200) { feito = 0; o.truncate(0); total = con.contentLengthLong }   // sem pedaços: recomeça
                        o.position(feito)
                        val e = con.inputStream
                        while (true) {
                            if (cancelar) throw Falha(CANCELADO)
                            val n = e.read(b)
                            if (n < 0) break
                            val bb = ByteBuffer.wrap(b, 0, n)
                            while (bb.hasRemaining()) o.write(bb)
                            feito += n
                            falhas = 0
                            if (feito - avisado > 4_000_000 || feito < avisado) { avisado = feito; andou(feito) }
                        }
                        if (total < 0) total = feito   // a câmera não disse o tamanho
                        if (feito < total) throw IOException("a conexão caiu")
                    } catch (e: Falha) {
                        throw e
                    } catch (e: IOException) {
                        if (cancelar) throw Falha(CANCELADO)
                        if (++falhas > 6) throw Falha("A conexão com a câmera caiu. Chegue perto dela e tente de novo.")
                        Thread.sleep(500L * falhas)
                    } finally { con?.disconnect() }
                }
                andou(feito)
            }
        } catch (e: Exception) {
            runCatching { cr.delete(destino, null, null) }
            throw e
        }
        cr.update(destino, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return destino
    }

    private fun duracao(l: MediaDataSource): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(l)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: throw Falha("Não consegui abrir o vídeo da câmera")
        } finally {
            runCatching { r.release() }
        }
    }

    /* plano B, para câmera que não entrega só um pedaço: copia o arquivo inteiro para um lugar provisório */
    class Copia(val arquivo: File) : MediaDataSource() {
        private val f = RandomAccessFile(arquivo, "r")
        @Synchronized
        override fun readAt(p: Long, b: ByteArray, of: Int, n: Int): Int { if (p >= f.length()) return -1; f.seek(p); return f.read(b, of, n) }
        override fun getSize() = f.length()
        override fun close() {}   // o Android chama isto depois de cada leitura; a cópia ainda vai ser usada
        @Synchronized
        fun apagar() { f.close(); arquivo.delete() }
    }

    private fun largar(f: MediaDataSource) { runCatching { if (f is Copia) f.apagar() else f.close() } }

    fun fonte(c: Context, url: String, progresso: (String) -> Unit): MediaDataSource {
        try { return Leitor(url) } catch (e: Falha) { if (e.message != SEM_PEDACOS) throw e }
        val con = abrir(url)
        val arq = File(c.externalCacheDir ?: c.cacheDir, "insta_" + nome(url))
        try {
            if (con.responseCode != 200) throw Falha("A câmera não entregou o vídeo (${con.responseCode})")
            val total = con.contentLengthLong
            if (total > arq.parentFile!!.usableSpace - 1_000_000_000L)
                throw Falha("Esta câmera só entrega o vídeo inteiro, e ele não cabe no celular (${total / 1_000_000_000} GB). Libere espaço e tente de novo.")
            var feito = 0L
            var pct = -1L
            arq.outputStream().use { o ->
                val b = ByteArray(1 shl 18)
                while (true) {
                    val n = con.inputStream.read(b)
                    if (n < 0) break
                    if (cancelar) throw Falha(CANCELADO)
                    o.write(b, 0, n)
                    feito += n
                    if (total > 0 && feito * 100 / total != pct) { pct = feito * 100 / total; progresso("Copiando o vídeo da câmera: $pct%…") }
                }
            }
            if (total > 0 && feito < total) throw Falha("A conexão com a câmera caiu. Chegue perto dela e tente de novo.")
            return Copia(arq)
        } catch (e: Exception) {
            arq.delete()
            throw e
        } finally {
            con.disconnect()
        }
    }

    /* ---------- teste ---------- */

    /* grava 6 segundos e confere tudo o que o Saque precisa. Cada linha: deu certo? + o que achou */
    fun testar(c: Context, progresso: (String) -> Unit): List<Pair<Boolean, String>> {
        val l = ArrayList<Pair<Boolean, String>>()
        try {
            progresso("Conversando com a câmera…")
            val i = chamar("/osc/info", espera = 5_000)
            l += true to "Conectou: ${i.optString("model")} · versão ${i.optString("firmwareVersion")}"
            val e = estado()
            l += (e.cartao == "pass") to "Cartão: ${if (e.cartao == "pass") "certo" else e.cartao} · bateria ${e.bateria}%"
            preparar()
            val antes = ultimoVideo
            progresso("Gravando 6 segundos…")
            val ini = System.currentTimeMillis()
            gravar()
            val demora = System.currentTimeMillis() - ini
            Thread.sleep(6_000)
            val urls = parar()
            l += true to "Ligou e parou pelo Saque (resposta em $demora ms)"
            progresso("Procurando o vídeo no cartão…")
            Thread.sleep(1_500)
            anotarUltimo()
            val arqs = arquivosDe(Externa(ini, 0, antes, ultimoVideo, urls))
            if (arqs.isEmpty()) { l += false to "Não achei o vídeo no cartão"; return l }
            val tipo = nome(arqs.first()).substringAfterLast('.').lowercase()
            if (tipo == "insv") { l += false to "A câmera está em 360. Mude para vídeo de UMA LENTE SÓ e teste de novo"; return l }
            l += true to "Vídeo de uma lente: ${nome(arqs.last())}"
            progresso("Abrindo o vídeo pelo Wi-Fi…")
            val pedacos = runCatching { Leitor(arqs.last()).close() }
            // queda de Wi-Fi não é o mesmo que "não entrega pedaços"
            pedacos.exceptionOrNull()?.let { if (it.message != SEM_PEDACOS) throw it }
            l += pedacos.isSuccess to if (pedacos.isSuccess) "Traz só os trechos dos lances" else "Não traz só o trecho: vai copiar o vídeo inteiro (mais demorado)"
            val f = fonte(c, arqs.last(), progresso)
            try {
                val r = MediaMetadataRetriever()
                r.setDataSource(f)
                fun m(k: Int) = r.extractMetadata(k)
                val ms = m(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                val fps = (m(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toDoubleOrNull() ?: 0.0) * 1000 / ms.coerceAtLeast(1)
                val som = m(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
                if (ms == 0L) { l += false to "O vídeo veio, mas o celular não conseguiu ler"; return l }
                // em 360 cada lente grava uma imagem redonda, num quadro quadrado, às vezes com nome .mp4
                if (quadrado(r)) { l += false to EM_360; runCatching { r.release() }; return l }
                l += (fps > 45) to "Imagem: ${m(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)}x${m(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)} a ${Math.round(fps)} quadros" + if (fps > 45) "" else " (para câmera lenta, use 60)"
                l += som to if (som) "Som: tem" else "Som: NÃO tem. Ligue o microfone da câmera"
                runCatching { r.release() }
                if (pedacos.isSuccess) {
                    progresso("Medindo o Wi-Fi…")
                    val t = System.nanoTime()
                    var lido = 0L
                    Leitor(arqs.last()).let { x ->
                        val b = ByteArray(1 shl 20)
                        while (System.nanoTime() - t < 5_000_000_000L) { val n = x.readAt(lido, b, 0, b.size); if (n <= 0) break; lido += n }
                        x.close()
                    }
                    val porSeg = lido * 1e9 / (System.nanoTime() - t)
                    val lance = f.size * 1000.0 / ms.coerceAtLeast(1) * (PRE + POS + 2 * FOLGA) / 1000
                    l += (lance / porSeg < 120) to "Wi-Fi: %.1f MB por segundo. Cada lance demora uns %d segundos para vir".format(java.util.Locale("pt", "BR"), porSeg / 1e6, Math.ceil(lance / porSeg).toInt())
                }
            } finally { largar(f) }
        } catch (e: Exception) {
            l += false to (if (e is Falha) e.message!! else "Parou aqui: ${e.javaClass.simpleName} ${e.message ?: ""}")
        }
        return l
    }
}

/* janela para conectar na câmera; chama fim(true) quando ela responder */
fun Activity.conectarInsta(fim: (Boolean) -> Unit) {
    aviso("Procurando a Insta360…")
    val app = applicationContext
    Insta.pedir({ Insta.procurar(app) }) { r ->
        if (isFinishing || isDestroyed) return@pedir
        if (r.getOrDefault(false)) { fim(true); return@pedir }
        val prefs = getSharedPreferences("saque", Context.MODE_PRIVATE)
        val campo = EditText(this).apply {
            hint = "Senha do Wi-Fi da câmera"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(prefs.getString("instaSenha", ""))
            setPadding(dp(22), dp(14), dp(22), dp(14))
        }
        AlertDialog.Builder(this).setTitle("Conectar a Insta360")
            .setMessage("1. Na câmera: LENTE ÚNICA (não 360), 1080p ou 4K, 60 quadros, som ligado e estabilização ligada, se aparecer.\n2. Na câmera, abra Configurações e Wi-Fi: ligue e veja a senha.\n3. Digite a senha aqui, toque em Conectar e escolha a câmera na janela do Android.\n\nFeche o app da Insta360 antes.")
            .setView(campo)
            .setPositiveButton("Conectar") { _, _ ->
                val senha = campo.text.toString().trim()
                prefs.edit().putString("instaSenha", senha).apply()
                if (senha.length !in 8..63) { aviso("A senha do Wi-Fi tem pelo menos 8 letras ou números"); fim(false) }
                else Insta.entrarNoWifi(app, senha) { ok ->
                    if (!isFinishing && !isDestroyed) { if (!ok) aviso("Não consegui conectar na câmera"); fim(ok) }
                }
            }
            .setNeutralButton("Abrir o Wi-Fi do celular") { _, _ -> runCatching { startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)) }; fim(false) }
            .setNegativeButton("Voltar") { _, _ -> fim(false) }
            .show()
    }
}

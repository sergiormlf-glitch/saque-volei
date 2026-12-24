package app.saque.volei

import android.app.Activity
import android.app.AlertDialog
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
import android.text.InputType
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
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
        @Volatile private var fechado = false

        init { ir(0) }

        private fun ir(p: Long) {
            soltar()
            val c = abrir(url)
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
                if (fechado) throw IOException("fechado")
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
        override fun close() { fechado = true; soltar() }
    }

    const val SEM_PEDACOS = "A câmera não deixa ler só um pedaço do vídeo"
    private const val FOLGA = 8_000L   // a hora dos dois aparelhos não bate certinho: pega um pouco mais dos dois lados

    /* lances que a câmera filmou e que ainda não vieram para o celular */
    fun faltando(j: Jogo): List<Evento> = j.eventos.filter { e ->
        e.tipo == "lance" && j.partes.getOrNull(e.parte - 1)?.uri?.isNotEmpty() == true &&
            j.externas.any { e.hora in it.inicio..(it.termina(j) + 2_000) } && j.angulos.none { it.lance == e.id }
    }.sortedBy { it.hora }

    /*
     * Traz da câmera só o trecho de cada lance, sem perder qualidade, e junta ao jogo como outro ângulo.
     * Devolve quantos trouxe. O acerto fino é feito depois pelo som; o palpite pela hora fica guardado
     * para o caso de o som não ajudar.
     */
    fun trazer(c: Context, id: String, progresso: (String) -> Unit): Int {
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
            val duracoes = urls.map { duracao(it) }
            val total = duracoes.sum()
            var ini = if (total + 15_000 < parou - x.inicio) parou - total else x.inicio
            for ((k, u) in urls.withIndex()) {
                val fim = ini + duracoes[k]
                for (e in meus) {
                    if (e.hora !in ini until fim + (if (k == urls.lastIndex) 5_000 else 0)) continue
                    progresso("Trazendo da câmera: lance ${feitos + 1} de ${lances.size}…")
                    val de = (e.hora - PRE - FOLGA - ini).coerceAtLeast(0)
                    val ate = (e.hora + POS + FOLGA - ini).coerceAtMost(duracoes[k])
                    val nome = j.nomeArquivo(e.parte).substringBefore("_cam").substringBefore("_parte") + "_insta_lance%02d".format(
                        j.eventos.filter { it.tipo == "lance" }.sortedBy { it.hora }.indexOfFirst { it.id == e.id } + 1)
                    var comeco = de
                    val leitor = Leitor(u)
                    val r = try {
                        Cortes.cortar(c, listOf(Cortes.Trecho(Uri.EMPTY, de, ate, leitor)), nome, pasta = "Movies/Saque/Insta360") { comeco = it }
                    } finally { leitor.close() } ?: throw Falha("A conexão com a câmera caiu no meio do lance. Chegue perto dela e tente de novo.")
                    val a = Angulo(r.toString(), "$nome.mp4", lance = e.id,
                        palpite = Ancora(e.parte, r.toString(), e.tVideo, e.hora - ini - comeco, true))
                    Repo.mudar(c, id) { n -> n.angulos.add(a) }
                    feitos++
                }
                ini = fim
            }
        }
        return feitos
    }

    private fun duracao(u: String): Long {
        val r = MediaMetadataRetriever()
        val l = Leitor(u)
        return try {
            r.setDataSource(l)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: throw Falha("Não consegui abrir o vídeo da câmera")
        } finally {
            runCatching { r.release() }
            l.close()
        }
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
            .setMessage("1. Ligue a câmera e escolha vídeo de uma lente só, com som.\n2. Na câmera, abra Configurações e Wi-Fi: ligue e veja a senha.\n3. Digite a senha aqui, toque em Conectar e escolha a câmera na janela do Android.\n\nFeche o app da Insta360 antes.")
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

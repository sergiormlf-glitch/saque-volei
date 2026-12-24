package app.saque.volei

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import java.nio.ByteBuffer

/*
 * Corta um trecho do vídeo do jogo sem perder qualidade (copia os quadros, não recodifica).
 * O corte começa no quadro-chave mais próximo antes do ponto pedido, então pode
 * começar até 1 segundo antes.
 * Quando o lance cai logo depois de uma troca automática de arquivo, o corte junta
 * o fim do arquivo anterior com o começo do novo, para ter os 30 segundos inteiros.
 */
object Cortes {

    /* fonte = vídeo lido de fora do celular (câmera por Wi-Fi), no lugar da uri */
    class Trecho(val uri: Uri, val iniMs: Long, val fimMs: Long, val fonte: MediaDataSource? = null)

    private fun tipo(f: MediaFormat) = (f.getString(MediaFormat.KEY_MIME) ?: "").substringBefore('/')

    /* formatos de vídeo e áudio de um arquivo, por tipo ("video", "audio") */
    private fun formatos(c: Context, u: Uri, fonte: MediaDataSource? = null): Map<String, MediaFormat> {
        val ex = MediaExtractor()
        return try {
            if (fonte != null) ex.setDataSource(fonte) else ex.setDataSource(c, u, null)
            (0 until ex.trackCount).map { ex.getTrackFormat(it) }
                .filter { tipo(it) == "video" || tipo(it) == "audio" }
                .associateBy { tipo(it) }
        } catch (e: Exception) {
            emptyMap()
        } finally {
            ex.release()
        }
    }

    private fun igual(a: MediaFormat, b: MediaFormat, chave: String, numero: Boolean): Boolean {
        if (a.containsKey(chave) != b.containsKey(chave)) return false
        if (!a.containsKey(chave)) return true
        return if (numero) a.getInteger(chave) == b.getInteger(chave)
        else a.getByteBuffer(chave) == b.getByteBuffer(chave)
    }

    /* dois arquivos só podem ser emendados se foram gravados com a mesma configuração */
    fun compativeis(c: Context, a: Uri, b: Uri): Boolean {
        val fa = formatos(c, a)
        val fb = formatos(c, b)
        if (fa.keys != fb.keys || "video" !in fa) return false
        for ((k, x) in fa) {
            val y = fb.getValue(k)
            if (x.getString(MediaFormat.KEY_MIME) != y.getString(MediaFormat.KEY_MIME)) return false
            val nums = if (k == "video") listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT)
            else listOf(MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT)
            if (!nums.all { igual(x, y, it, true) }) return false
            if (!listOf("csd-0", "csd-1").all { igual(x, y, it, false) }) return false
        }
        return true
    }

    /* quadros por segundo que o arquivo tem de verdade */
    fun quadros(c: Context, u: Uri): Double? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(c, u)
            val n = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toDoubleOrNull()
            val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull()
            if (n != null && d != null && d > 500) n * 1000 / d else null
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /*
     * vezes = 2 deixa o vídeo na metade da velocidade, sem som: os 60 quadros de cada segundo
     * passam a durar 2 segundos (30 por segundo). Como os quadros são copiados, a qualidade é a mesma.
     */
    fun cortar(c: Context, trechos: List<Trecho>, nome: String, vezes: Int = 1, pasta: String = "Movies/Saque/Lances", comecou: (Long) -> Unit = {}): Uri? {
        if (trechos.isEmpty()) return null
        val cr = c.contentResolver
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nome)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, pasta)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val destino = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        var mux: MediaMuxer? = null
        var ok = false
        try {
            val primeiro = trechos.first().uri
            val fonte1 = trechos.first().fonte
            val rot = runCatching {
                MediaMetadataRetriever().run {
                    if (fonte1 != null) setDataSource(fonte1) else setDataSource(c, primeiro)
                    val r = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    release()
                    r
                }
            }.getOrDefault(0)
            cr.openFileDescriptor(destino, "rw")?.use { pfd ->
                val m = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                mux = m
                // trilhas de saída montadas a partir do primeiro arquivo
                val saida = HashMap<String, Int>()
                var maior = 1 shl 20
                for ((k, f) in formatos(c, primeiro, fonte1)) {
                    if (vezes > 1 && k != "video") continue
                    saida[k] = m.addTrack(f)
                    if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maior = maxOf(maior, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                }
                if ("video" !in saida) return@use
                m.setOrientationHint(rot)
                m.start()
                val buf = ByteBuffer.allocate(maxOf(maior, 16 shl 20))
                val info = MediaCodec.BufferInfo()
                var desloc = 0L
                var escritos = 0
                for (tr in trechos) {
                    val ex = MediaExtractor()
                    var ultimo = desloc
                    try {
                        if (tr.fonte != null) ex.setDataSource(tr.fonte) else ex.setDataSource(c, tr.uri, null)
                        val mapa = HashMap<Int, Int>()
                        var trilhaVideo = -1
                        for (i in 0 until ex.trackCount) {
                            val k = tipo(ex.getTrackFormat(i))
                            val destinoTrilha = saida[k] ?: continue
                            mapa[i] = destinoTrilha
                            ex.selectTrack(i)
                            if (k == "video") trilhaVideo = i
                        }
                        if (trilhaVideo < 0) continue
                        ex.seekTo(tr.iniMs.coerceAtLeast(0) * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        val fimUs = tr.fimMs * 1000
                        var base = -1L
                        val acabou = HashSet<Int>()
                        while (true) {
                            val t = ex.sampleTime
                            if (t < 0) break
                            val trilha = ex.sampleTrackIndex
                            if (t > fimUs) {
                                // esta trilha terminou; quando todas terminarem, para
                                acabou.add(trilha)
                                if (acabou.containsAll(mapa.keys)) break
                                ex.advance()
                                continue
                            }
                            if (base < 0) {
                                if (trilha != trilhaVideo) { ex.advance(); continue }
                                base = t
                                if (tr === trechos.first()) comecou(t / 1000)
                            }
                            if (t < base) { ex.advance(); continue }
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) break
                            info.offset = 0
                            info.size = n
                            info.presentationTimeUs = (t - base) * vezes + desloc
                            info.flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                            m.writeSampleData(mapa.getValue(trilha), buf, info)
                            ultimo = maxOf(ultimo, info.presentationTimeUs)
                            escritos++
                            ex.advance()
                        }
                    } finally {
                        ex.release()
                    }
                    // o próximo trecho começa logo depois do último quadro escrito
                    desloc = ultimo + 40_000
                }
                m.stop()
                ok = escritos > 0
            }
        } catch (e: Exception) {
            ok = false
        } finally {
            runCatching { mux?.release() }
        }
        if (!ok) {
            runCatching { cr.delete(destino, null, null) }
            return null
        }
        cr.update(destino, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return destino
    }

    /* um quadro de silêncio em AAC, com 1 e com 2 canais */
    private val MUDO1 = byteArrayOf(0x00, 0xc8.toByte(), 0x00, 0x80.toByte(), 0x23, 0x80.toByte())
    private val MUDO2 = byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte(), 0x02, 0x19, 0x00, 0x23, 0x80.toByte())

    /*
     * Copia o trecho dos pedaços para um arquivo provisório, com os quadros dos pedaços lentos durando o dobro.
     * Não recodifica. Nos pedaços lentos o som vira silêncio, para o resto continuar no lugar certo.
     * dif = diferença entre este vídeo e o do jogo. Devolve em que ponto do arquivo novo começa o primeiro pedaço.
     */
    fun esticar(c: Context, uri: Uri, dif: Long, pedacos: List<Pedaco>, comSom: Boolean, destino: java.io.File, parar: () -> Boolean): Long {
        val zero = (pedacos.first().de + dif) * 1000
        val fim = (pedacos.last().ate + dif) * 1000 + 300_000
        // instante do vídeo original (contado do primeiro pedaço) -> instante no arquivo esticado
        fun novo(t: Long): Long {
            var saida = 0L
            for (p in pedacos) {
                val x = (p.de + dif) * 1000
                val y = (p.ate + dif) * 1000
                if (t < y) return if (t < x) t - x + saida else saida + (t - x) * (if (p.lento) 2 else 1)
                saida += p.dura * 1000
            }
            return saida + t - (pedacos.last().ate + dif) * 1000
        }
        val v = MediaExtractor()
        val s = MediaExtractor()
        val m = MediaMuxer(destino.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            v.setDataSource(c, uri, null)
            val iv = (0 until v.trackCount).first { tipo(v.getTrackFormat(it)) == "video" }
            val fv = v.getTrackFormat(iv)
            v.selectTrack(iv)
            v.seekTo(zero, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val base = v.sampleTime.coerceAtLeast(0)
            val desvio = -novo(base)   // o arquivo novo começa no quadro-chave, um pouco antes do primeiro pedaço
            // celular gravado com a tela virada para o outro lado: mantém a imagem em pé
            runCatching {
                MediaMetadataRetriever().run {
                    setDataSource(c, uri)
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?.let { m.setOrientationHint(it) }
                    release()
                }
            }
            val sv = m.addTrack(fv)
            var ss = -1
            var quadro = 0.0
            var mudo = MUDO2
            if (comSom) {
                s.setDataSource(c, uri, null)
                (0 until s.trackCount).firstOrNull { s.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC }?.let { i ->
                    val fs = s.getTrackFormat(i)
                    val canais = fs.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (canais <= 2) {
                        s.selectTrack(i)
                        s.seekTo(base, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        ss = m.addTrack(fs)
                        quadro = 1024e6 / fs.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        mudo = if (canais == 1) MUDO1 else MUDO2
                    }
                }
            }
            m.start()
            val buf = ByteBuffer.allocate(maxOf(16 shl 20, if (fv.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) fv.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0))
            val info = MediaCodec.BufferInfo()
            var nSom = 0L
            // o som sai em fila contínua: em cada quadro, o som daquele instante ou silêncio
            fun somAte(us: Long) {
                while (ss >= 0) {
                    val t = (nSom * quadro).toLong()
                    if (t > us) return
                    val o = t - desvio
                    var soma = 0L
                    var origem = zero + o
                    var lento = false
                    if (o >= 0) for (p in pedacos) {
                        val d = p.dura * 1000
                        if (o < soma + d) { lento = p.lento; origem = (p.de + dif) * 1000 + (o - soma) / (if (p.lento) 2 else 1); break }
                        soma += d
                        origem = (p.ate + dif) * 1000 + o - soma
                    }
                    var n = 0
                    if (!lento) {
                        while (s.sampleTime in 0 until origem - (quadro / 2).toLong()) s.advance()
                        n = if (s.sampleTime >= 0) s.readSampleData(buf, 0) else 0
                    }
                    if (n <= 0) { buf.clear(); buf.put(mudo); buf.flip(); n = mudo.size }
                    info.set(0, n, t, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    m.writeSampleData(ss, buf, info)
                    nSom++
                }
            }
            while (true) {
                if (parar()) throw java.io.InterruptedIOException()
                val t = v.sampleTime
                if (t < 0 || t > fim) break
                val pts = novo(t) + desvio
                if (pts >= 0) {
                    somAte(pts)
                    buf.clear()
                    val n = v.readSampleData(buf, 0)
                    if (n < 0) break
                    info.set(0, n, pts, if ((v.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    m.writeSampleData(sv, buf, info)
                }
                v.advance()
            }
            m.stop()
            return desvio / 1000
        } finally {
            runCatching { m.release() }
            v.release()
            s.release()
        }
    }

    /* de onde sai o vídeo de um lance: 30 s antes e 3 s depois, emendando com a parte anterior se precisar */
    fun trechosDo(c: Context, j: Jogo, e: Evento, pre: Long = PRE): List<Trecho> {
        val p = j.partes.getOrNull(e.parte - 1) ?: return emptyList()
        if (p.uri.isEmpty()) return emptyList()
        val atual = Trecho(Uri.parse(p.uri), e.tVideo - pre, e.tVideo + POS)
        val falta = pre - e.tVideo
        val ant = j.partes.getOrNull(e.parte - 2)
        if (falta > 1000 && p.emenda && ant != null && ant.uri.isNotEmpty() && ant.dur > 0) {
            val uAnt = Uri.parse(ant.uri)
            if (compativeis(c, uAnt, atual.uri)) {
                return listOf(Trecho(uAnt, (ant.dur - falta).coerceAtLeast(0), ant.dur), atual)
            }
        }
        return listOf(atual)
    }

    private val ocupados = HashSet<String>()
    private val trava = Object()

    /*
     * Gera os vídeos dos lances que faltam, lendo o jogo do disco. Só um de cada vez por jogo,
     * mesmo que a tela seja aberta de novo (girar ou dobrar o celular). Devolve o jogo atualizado.
     */
    fun gerar(c: Context, id: String, progresso: (Int, Int) -> Unit): Jogo? {
        synchronized(trava) {
            while (id in ocupados) trava.wait()
            ocupados.add(id)
        }
        try {
            val j = Repo.carregar(c, id) ?: return null
            val lances = j.eventos.filter { it.tipo == "lance" }.sortedBy { it.hora }
            val total = faltando(j)
            var feitos = 0
            for (e in lances) {
                if (!temVideo(j, e)) continue
                val num = lances.indexOf(e) + 1
                val nome = j.nomeArquivo(e.parte).replace("_parte${e.parte}", "") + "_lance%02d".format(num)
                if (e.corte.isEmpty()) {
                    progresso(feitos++, total)
                    val u = cortar(c, trechosDo(c, j, e), nome)
                    if (u != null) Repo.mudar(c, id) { n -> n.eventos.find { it.id == e.id }?.corte = u.toString() }
                }
                if (e.lenta && e.corteLento.isEmpty()) {
                    progresso(feitos++, total)
                    val trechos = trechosDo(c, j, e, PRE_LENTA)
                    val fps = trechos.minOfOrNull { quadros(c, it.uri) ?: 0.0 } ?: 0.0
                    val r = if (fps > 0.0 && fps <= 45.0) SEM_LENTA else cortar(c, trechos, nome + "_lenta", 2)?.toString()
                    if (r != null) Repo.mudar(c, id) { n -> n.eventos.find { it.id == e.id }?.corteLento = r }
                }
            }
            progresso(total, total)
            return Repo.carregar(c, id)
        } finally {
            synchronized(trava) {
                ocupados.remove(id)
                trava.notifyAll()
            }
        }
    }

    private fun temVideo(j: Jogo, e: Evento) =
        e.tipo == "lance" && e.parte > 0 && j.partes.getOrNull(e.parte - 1)?.uri?.isNotEmpty() == true

    fun faltando(j: Jogo) = j.eventos.filter { temVideo(j, it) }
        .sumOf { (if (it.corte.isEmpty()) 1 else 0) + (if (it.lenta && it.corteLento.isEmpty()) 1 else 0).toInt() }
}

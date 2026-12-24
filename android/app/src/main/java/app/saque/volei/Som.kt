package app.saque.volei

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.nio.ByteOrder

/* Lê o som dos vídeos e acerta os outros ângulos com o jogo */
object Som {

    /* decodifica só o som do vídeo; null = o arquivo não tem som ou não abriu */
    fun ataques(c: Context, u: Uri): Ataques? {
        val ex = MediaExtractor()
        var dec: MediaCodec? = null
        try {
            ex.setDataSource(c, u, null)
            val i = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            ex.selectTrack(i)
            val f = ex.getTrackFormat(i)
            val d = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
            dec = d
            d.configure(f, null, null, 0)
            d.start()
            var canais = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var taxa = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var flut = false
            var med: Medidor? = null
            var inicio = 0L
            var inteiros = ShortArray(0)
            var reais = FloatArray(0)
            val info = MediaCodec.BufferInfo()
            var fimEntrada = false
            while (true) {
                if (!fimEntrada) {
                    val e = d.dequeueInputBuffer(5_000)
                    if (e >= 0) {
                        val n = ex.readSampleData(d.getInputBuffer(e)!!, 0)
                        if (n < 0) {
                            d.queueInputBuffer(e, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fimEntrada = true
                        } else {
                            d.queueInputBuffer(e, 0, n, ex.sampleTime.coerceAtLeast(0), 0)
                            ex.advance()
                        }
                    }
                }
                val s = d.dequeueOutputBuffer(info, 5_000)
                if (s == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val g = d.outputFormat
                    canais = g.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    taxa = g.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    flut = g.containsKey(MediaFormat.KEY_PCM_ENCODING) && g.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (s >= 0) {
                    if (info.size > 0) {
                        val m = med ?: Medidor(taxa).also { med = it; inicio = info.presentationTimeUs / 1000 }
                        val b = d.getOutputBuffer(s)!!
                        b.position(info.offset)
                        b.limit(info.offset + info.size)
                        b.order(ByteOrder.nativeOrder())
                        // copia o bloco de uma vez: ler número por número do buffer é muito mais lento
                        if (flut) {
                            val n = info.size / 4
                            if (reais.size < n) reais = FloatArray(n)
                            b.asFloatBuffer().get(reais, 0, n)
                            m.bloco(reais, n, canais)
                        } else {
                            val n = info.size / 2
                            if (inteiros.size < n) inteiros = ShortArray(n)
                            b.asShortBuffer().get(inteiros, 0, n)
                            m.bloco(inteiros, n, canais)
                        }
                    }
                    d.releaseOutputBuffer(s, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
            return med?.fim(inicio)
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { dec?.stop() }
            runCatching { dec?.release() }
            ex.release()
        }
    }

    fun nomeDe(c: Context, u: Uri): String = runCatching {
        c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: "Outro ângulo"

    /* vídeo inteiro da câmera sem som que ajude: um acerto a cada minuto, pela hora em que ele começou */
    fun pelaHora(j: Jogo, a: Angulo): List<Ancora> = j.partes.flatMapIndexed { i, p ->
        (0L..p.dur step 60_000L).mapNotNull { t ->
            val o = p.inicio + t - a.horaIni
            if (p.uri.isNotEmpty() && o in 0..a.dur) Ancora(i + 1, a.uri, t, o, true) else null
        }
    }

    private val trava = Object()

    /* acerta pelo som os ângulos que ainda não foram procurados; um jogo de cada vez, por causa da memória */
    fun acertar(c: Context, id: String, progresso: (String) -> Unit): Jogo? = synchronized(trava) {
        val j = Repo.carregar(c, id) ?: return null
        val novos = j.angulos.filter { !it.buscado }
        if (novos.isEmpty()) return j
        val outros = novos.mapIndexed { i, a ->
            progresso("Ouvindo o outro ângulo (${i + 1} de ${novos.size})…")
            a to ataques(c, Uri.parse(a.uri))
        }
        val achadas = ArrayList<Ancora>()
        j.partes.forEachIndexed { i, p ->
            if (p.uri.isEmpty()) return@forEachIndexed
            progresso("Acertando os dois vídeos: parte ${i + 1} de ${j.partes.size}…")
            val som = ataques(c, Uri.parse(p.uri)) ?: return@forEachIndexed
            for ((a, s) in outros) if (s != null)
                for (x in Sincronia.acertar(som, s)) achadas += Ancora(i + 1, a.uri, x.tMs, x.outroMs)
        }
        Repo.mudar(c, id) { n ->
            val uris = novos.map { it.uri }.toSet()
            n.ancoras.removeAll { it.angulo in uris }
            n.ancoras += achadas.filter { x -> n.angulos.any { it.uri == x.angulo } }
            n.angulos.forEach { a ->
                if (a.uri in uris) a.buscado = true
                // o som não ajudou: usa a hora em que as duas gravações começaram
                if (a.uri in uris && a.palpite != null && n.ancoras.none { it.angulo == a.uri }) n.ancoras += a.palpite
                if (a.uri in uris && a.dur > 0 && n.ancoras.none { it.angulo == a.uri }) n.ancoras += pelaHora(n, a)
            }
        }
    }
}

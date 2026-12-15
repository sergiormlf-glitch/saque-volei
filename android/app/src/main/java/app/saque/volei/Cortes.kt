package app.saque.volei

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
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
 * começar até 1 ou 2 segundos antes.
 */
object Cortes {

    fun cortar(c: Context, origem: Uri, iniMs: Long, fimMs: Long, nome: String): Uri? {
        val cr = c.contentResolver
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nome)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Saque/Lances")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val destino = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        var ok = false
        try {
            ex.setDataSource(c, origem, null)
            val rot = runCatching {
                MediaMetadataRetriever().run {
                    setDataSource(c, origem)
                    val r = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    release()
                    r
                }
            }.getOrDefault(0)
            cr.openFileDescriptor(destino, "rw")?.use { pfd ->
                val m = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                mux = m
                val mapa = HashMap<Int, Int>()
                var trilhaVideo = -1
                var maior = 1 shl 20
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                        mapa[i] = m.addTrack(f)
                        ex.selectTrack(i)
                        if (mime.startsWith("video/")) trilhaVideo = i
                        if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maior = maxOf(maior, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
                if (trilhaVideo < 0) return@use
                m.setOrientationHint(rot)
                m.start()
                val buf = ByteBuffer.allocate(maxOf(maior, 16 shl 20))
                val info = MediaCodec.BufferInfo()
                ex.seekTo(iniMs.coerceAtLeast(0) * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val fimUs = fimMs * 1000
                var base = -1L
                var escritos = 0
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
                    }
                    if (t < base) { ex.advance(); continue }
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) break
                    info.offset = 0
                    info.size = n
                    info.presentationTimeUs = t - base
                    info.flags = if ((ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    m.writeSampleData(mapa[trilha]!!, buf, info)
                    escritos++
                    ex.advance()
                }
                m.stop()
                ok = escritos > 0
            }
        } catch (e: Exception) {
            ok = false
        } finally {
            runCatching { mux?.release() }
            ex.release()
        }
        if (!ok) {
            runCatching { cr.delete(destino, null, null) }
            return null
        }
        cr.update(destino, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return destino
    }

    /* gera os cortes que faltam; avisa o progresso (feitos, total). Roda fora da tela principal. */
    fun gerarFaltando(c: Context, j: Jogo, progresso: (Int, Int) -> Unit): Int {
        val lista = j.eventos.filter { it.tipo == "lance" && it.corte.isEmpty() && it.parte > 0 }
            .filter { j.partes.getOrNull(it.parte - 1)?.uri?.isNotEmpty() == true }
            .sortedBy { it.hora }
        var feitos = 0
        lista.forEachIndexed { i, e ->
            progresso(i, lista.size)
            val p = j.partes[e.parte - 1]
            val num = j.eventos.filter { it.tipo == "lance" }.sortedBy { it.hora }.indexOf(e) + 1
            val nome = j.nomeArquivo(e.parte).replace("_parte${e.parte}", "") + "_lance%02d".format(num)
            val u = cortar(c, Uri.parse(p.uri), e.tVideo - PRE, e.tVideo + POS, nome)
            if (u != null) {
                e.corte = u.toString()
                feitos++
                Repo.salvar(c, j)
            }
        }
        progresso(lista.size, lista.size)
        return feitos
    }
}

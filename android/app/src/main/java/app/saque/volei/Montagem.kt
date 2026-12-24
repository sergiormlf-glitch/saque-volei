package app.saque.volei

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File

private const val ESPERA_MS = 60_000L

/*
 * Junta as duas imagens em um vídeo só, seguindo a edição: em cada pedaço aparece uma, a outra ou as duas,
 * em velocidade normal ou lenta. O som é sempre o do vídeo do jogo; na câmera lenta fica mudo.
 */
@OptIn(UnstableApi::class)
class Montagem(
    c: Context, private val plano: Plano, private val destino: File,
    private val progresso: (Int) -> Unit, private val fim: (String?) -> Unit
) {
    private val app = c.applicationContext
    private val relogio = Handler(Looper.getMainLooper())
    private val t = Transformer.Builder(c).setVideoMimeType(MimeTypes.VIDEO_H264)
        // celular simples com vídeo em 4K pode demorar a entregar os primeiros quadros
        .setMaxDelayBetweenMuxerSamplesMs(ESPERA_MS).addListener(object : Transformer.Listener {
        override fun onCompleted(x: Composition, r: ExportResult) { relogio.removeCallbacksAndMessages(null); limpar(); fim(null) }
        override fun onError(x: Composition, r: ExportResult, e: ExportException) { relogio.removeCallbacksAndMessages(null); limpar(); fim(e.errorCodeName) }
    }).build()

    /* cada câmera entra como um trecho contínuo; de = onde ele começa no arquivo */
    private fun fita(uri: Uri, de: Long, mudo: Boolean): EditedMediaItemSequence {
        val m = MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(de).setEndPositionMs(de + plano.dura).build()
        ).build()
        return EditedMediaItemSequence.Builder(
            EditedMediaItem.Builder(m).setRemoveAudio(mudo)
                .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT)))).build()
        ).build()
    }

    @Volatile private var cancelada = false
    private val provisorios = listOf(File(destino.path + ".a"), File(destino.path + ".b"))

    fun comecar() {
        val a = Uri.parse(plano.jogo)
        val b = Uri.parse(plano.outro)
        val de = plano.pedacos.first().de
        if (plano.pedacos.none { it.lento }) { juntar(a to de, b to de + plano.diferenca); return }
        // com câmera lenta: antes de juntar, deixa os dois trechos já na velocidade certa
        Thread {
            val r = runCatching {
                val x = Cortes.esticar(app, a, 0, plano.pedacos, true, provisorios[0]) { cancelada }
                val y = Cortes.esticar(app, b, plano.diferenca, plano.pedacos, false, provisorios[1]) { cancelada }
                (Uri.fromFile(provisorios[0]) to x) to (Uri.fromFile(provisorios[1]) to y)
            }
            if (cancelada) { limpar(); return@Thread }
            relogio.post {
                if (cancelada) { limpar(); return@post }
                r.onSuccess { juntar(it.first, it.second) }.onFailure { limpar(); fim("não consegui preparar a câmera lenta (confira o espaço livre)") }
            }
        }.start()
    }

    private fun limpar() { provisorios.forEach { it.delete() } }

    /* a imagem que aparece neste instante do vídeo pronto */
    private fun modoEm(us: Long): Int {
        var fimMs = 0L
        for (p in plano.pedacos) { fimMs += p.dura; if (us < fimMs * 1000) return p.modo }
        return plano.pedacos.last().modo
    }

    private fun juntar(a: Pair<Uri, Long>, b: Pair<Uri, Long>) {
        val jogo = fita(a.first, a.second, false)
        val outro = fita(b.first, b.second, true)
        // a primeira da lista fica por cima: no modo "no canto" é a imagem pequena
        val (cima, baixo) = if (plano.trocado) jogo to outro else outro to jogo
        val verCima = if (plano.trocado) VER_CELULAR else VER_OUTRO
        val arranjo = object : VideoCompositorSettings {
            override fun getOutputSize(s: List<Size>) = Size(1920, 1080)
            override fun getOverlaySettings(i: Int, us: Long): OverlaySettings {
                val o = StaticOverlaySettings.Builder()
                when (val m = modoEm(us)) {
                    VER_LADO -> o.setScale(0.5f, 0.5f).setBackgroundFrameAnchor(if (i == 0) 0.5f else -0.5f, 0f)
                    VER_CANTO -> if (i == 0) o.setScale(0.3f, 0.3f).setOverlayFrameAnchor(1f, 1f).setBackgroundFrameAnchor(0.97f, 0.95f)
                    else -> if (i == 0 && m != verCima) o.setAlphaScale(0f)
                }
                return o.build()
            }
        }
        t.start(Composition.Builder(cima, baixo).setVideoCompositorSettings(arranjo).build(), destino.path)
        val h = ProgressHolder()
        relogio.post(object : Runnable {
            override fun run() {
                if (t.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) progresso(h.progress)
                relogio.postDelayed(this, 400)
            }
        })
    }

    fun cancelar() { cancelada = true; relogio.removeCallbacksAndMessages(null); t.cancel(); limpar(); destino.delete() }

    companion object {
        fun paraGaleria(c: Context, f: File, nome: String): Uri? {
            val cr = c.contentResolver
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$nome.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Saque/Dois angulos")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val u = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
            try {
                cr.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            } catch (e: Exception) {
                cr.delete(u, null, null)
                throw e
            }
            cr.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return u
        }

        fun duracao(c: Context, uri: String): Long {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(c, Uri.parse(uri))
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } catch (e: Exception) { 0L } finally { runCatching { r.release() } }
        }
    }
}

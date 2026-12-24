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
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SpeedProvider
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
 * em velocidade normal ou lenta. O som é sempre o do vídeo do jogo.
 */
@OptIn(UnstableApi::class)
class Montagem(
    c: Context, private val plano: Plano, private val destino: File,
    private val progresso: (Int) -> Unit, private val fim: (String?) -> Unit
) {
    private val relogio = Handler(Looper.getMainLooper())
    private val t = Transformer.Builder(c).setVideoMimeType(MimeTypes.VIDEO_H264)
        // celular simples com vídeo em 4K pode demorar a entregar os primeiros quadros
        .setMaxDelayBetweenMuxerSamplesMs(ESPERA_MS).addListener(object : Transformer.Listener {
        override fun onCompleted(x: Composition, r: ExportResult) { relogio.removeCallbacksAndMessages(null); fim(null) }
        override fun onError(x: Composition, r: ExportResult, e: ExportException) { relogio.removeCallbacksAndMessages(null); fim(e.errorCodeName) }
    }).build()

    /* pedaços seguidos na mesma velocidade viram um só: quem troca a imagem é o arranjo, sem emenda no vídeo */
    private fun corridas(): List<Pedaco> {
        val l = ArrayList<Pedaco>()
        for (p in plano.pedacos) {
            val u = l.lastOrNull()
            if (u != null && u.lento == p.lento && u.ate == p.de) l[l.lastIndex] = Pedaco(u.de, p.ate, 0, p.lento) else l += p
        }
        return l
    }

    private fun fita(uri: String, dif: Long, mudo: Boolean): EditedMediaItemSequence {
        val itens = corridas().map { p ->
            val m = MediaItem.Builder().setUri(Uri.parse(uri)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(p.de + dif).setEndPositionMs(p.ate + dif).build()
            ).build()
            val som = ArrayList<AudioProcessor>()
            val imagem = ArrayList<Effect>()
            if (p.lento) Effects.createExperimentalSpeedChangingEffect(object : SpeedProvider {
                override fun getSpeed(timeUs: Long) = 0.5f
                override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
            }).let { som += it.first; imagem += it.second }
            imagem += Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT)
            EditedMediaItem.Builder(m).setRemoveAudio(mudo).setEffects(Effects(if (mudo) emptyList() else som, imagem)).build()
        }
        return EditedMediaItemSequence.Builder(itens).build()
    }

    /* a imagem que aparece neste instante do vídeo pronto */
    private fun modoEm(us: Long): Int {
        var fimMs = 0L
        for (p in plano.pedacos) { fimMs += p.dura; if (us < fimMs * 1000) return p.modo }
        return plano.pedacos.last().modo
    }

    fun comecar() {
        val jogo = fita(plano.jogo, 0, false)
        val outro = fita(plano.outro, plano.diferenca, true)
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

    fun cancelar() { relogio.removeCallbacksAndMessages(null); t.cancel(); destino.delete() }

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

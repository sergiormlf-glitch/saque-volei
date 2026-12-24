package app.saque.volei

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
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

/* Junta os dois ângulos em um vídeo só. O som é sempre o do vídeo do jogo. */
@OptIn(UnstableApi::class)
class Montagem(
    c: Context, private val jogo: Pair<Uri, Long>, private val outro: Pair<Uri, Long>, private val dur: Long,
    private val ladoALado: Boolean, private val trocado: Boolean, private val destino: File,
    private val progresso: (Int) -> Unit, private val fim: (String?) -> Unit
) {
    private val relogio = Handler(Looper.getMainLooper())
    private val t = Transformer.Builder(c).setVideoMimeType(MimeTypes.VIDEO_H264)
        // celular simples com vídeo em 4K pode demorar a entregar os primeiros quadros
        .setMaxDelayBetweenMuxerSamplesMs(ESPERA_MS).addListener(object : Transformer.Listener {
        override fun onCompleted(x: Composition, r: ExportResult) { relogio.removeCallbacksAndMessages(null); fim(null) }
        override fun onError(x: Composition, r: ExportResult, e: ExportException) { relogio.removeCallbacksAndMessages(null); fim(e.errorCodeName) }
    }).build()

    private fun item(v: Pair<Uri, Long>, mudo: Boolean): EditedMediaItemSequence {
        val m = MediaItem.Builder().setUri(v.first).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(v.second).setEndPositionMs(v.second + dur).build()
        ).build()
        val (w, h) = if (ladoALado) 960 to 540 else 1920 to 1080
        return EditedMediaItemSequence.Builder(
            EditedMediaItem.Builder(m).setRemoveAudio(mudo)
                .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT)))).build()
        ).build()
    }

    fun comecar() {
        // o primeiro da lista fica por cima: no modo "no canto" é o vídeo pequeno
        val cima = if (trocado) item(jogo, false) else item(outro, true)
        val baixo = if (trocado) item(outro, true) else item(jogo, false)
        val arranjo = object : VideoCompositorSettings {
            override fun getOutputSize(s: List<Size>) = if (ladoALado) Size(1920, 540) else Size(1920, 1080)
            override fun getOverlaySettings(i: Int, us: Long): OverlaySettings {
                val o = StaticOverlaySettings.Builder()
                if (ladoALado) o.setBackgroundFrameAnchor(if (i == 0) 0.5f else -0.5f, 0f)
                else if (i == 0) o.setScale(0.3f, 0.3f).setOverlayFrameAnchor(1f, 1f).setBackgroundFrameAnchor(0.97f, 0.95f)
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
}

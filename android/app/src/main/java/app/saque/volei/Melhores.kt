package app.saque.volei

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File

/* de cada lance entram só os últimos segundos: o ponto em si */
private const val TRECHO_MS = 13_000L

class Momento(val uri: String, val dur: Long, val placar: String, val set: Int)

fun Jogo.momentos(dur: (String) -> Long): List<Momento> =
    eventos.filter { it.tipo == "lance" && it.corte.isNotEmpty() }.sortedBy { it.hora }
        .map { Momento(it.corte, dur(it.corte), it.placar, it.set) }.filter { it.dur > 0 }

/* "MEU TIME  3 x 2  ADVERSÁRIO · 1º set", com a cor de cada time atrás do nome */
fun textoPlacar(times: Array<String>, cores: IntArray, placar: String, set: Int): SpannableStringBuilder {
    val s = SpannableStringBuilder()
    fun parte(t: String, fundo: Int) {
        val i = s.length
        s.append(t)
        s.setSpan(BackgroundColorSpan(fundo), i, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val pontos = placar.split("x").map { it.trim() }
    parte(" ${times[0]} ", cores[0])
    parte("  ${pontos.getOrElse(0) { "0" }} x ${pontos.getOrElse(1) { "0" }}  ", Color.rgb(12, 20, 48))
    parte(" ${times[1]} ", cores[1])
    parte("  ${set}º set ", Color.rgb(12, 20, 48))
    s.setSpan(ForegroundColorSpan(Color.WHITE), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    s.setSpan(AbsoluteSizeSpan(44), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return s
}

/* junta os lances em um vídeo só, com o placar de cada um no alto */
@OptIn(UnstableApi::class)
class Melhores(
    c: Context, private val jogo: Jogo, private val lances: List<Momento>, private val destino: File,
    private val progresso: (Int) -> Unit, private val fim: (String?) -> Unit
) {
    private val relogio = Handler(Looper.getMainLooper())
    private val t = Transformer.Builder(c).setVideoMimeType(MimeTypes.VIDEO_H264)
        .setMaxDelayBetweenMuxerSamplesMs(60_000L).addListener(object : Transformer.Listener {
            override fun onCompleted(x: Composition, r: ExportResult) { relogio.removeCallbacksAndMessages(null); fim(null) }
            override fun onError(x: Composition, r: ExportResult, e: ExportException) { relogio.removeCallbacksAndMessages(null); fim(e.errorCodeName) }
        }).build()

    fun comecar() {
        val itens = lances.map { m ->
            val item = MediaItem.Builder().setUri(Uri.parse(m.uri)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs((m.dur - TRECHO_MS).coerceAtLeast(0)).build()
            ).build()
            val lugar = StaticOverlaySettings.Builder()
                .setOverlayFrameAnchor(-1f, 1f).setBackgroundFrameAnchor(-0.96f, 0.93f).build()
            val placar: TextureOverlay = TextOverlay.createStaticTextOverlay(android.text.SpannableString(textoPlacar(jogo.times, jogo.cores, m.placar, m.set)), lugar)
            EditedMediaItem.Builder(item).setRemoveAudio(!jogo.som).setEffects(
                Effects(emptyList(), listOf(
                    Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT),
                    OverlayEffect(ImmutableList.of(placar))
                ))
            ).build()
        }
        t.start(Composition.Builder(EditedMediaItemSequence.Builder(itens).build()).build(), destino.path)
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
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Saque/Melhores")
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
    }
}

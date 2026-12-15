package app.saque.volei

import android.content.ContentValues
import android.provider.MediaStore
import android.util.Range
import android.view.View
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

/*
 * Uma fonte de vídeo que aparece na tela de gravação.
 * Hoje só existe a câmera do próprio celular. Uma segunda câmera ao vivo
 * (por exemplo uma câmera externa por Wi-Fi) entra como outra FonteVideo
 * e aparece no quadro pequeno da tela de gravação.
 */
interface FonteVideo {
    val titulo: String
    val vista: View
    fun desligar()
}

/* A câmera traseira do celular, pelo CameraX: lente principal, 1080p a 30 quadros, estabilização e foco contínuo */
@OptIn(ExperimentalCamera2Interop::class)
class CameraCelular(private val act: AppCompatActivity) : FonteVideo {
    override val titulo = "Câmera do celular"
    val previa = PreviewView(act).apply {
        scaleType = PreviewView.ScaleType.FIT_CENTER
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
    }
    override val vista: View get() = previa

    private var provider: ProcessCameraProvider? = null
    var lentes: List<CameraInfo> = emptyList()
        private set
    var idx = 0
    var camera: Camera? = null
        private set
    var captura: VideoCapture<Recorder>? = null
        private set

    fun idDe(i: CameraInfo): String = Camera2CameraInfo.from(i).cameraId
    fun idAtual(): String = lentes.getOrNull(idx)?.let { idDe(it) } ?: ""

    fun ligar(lenteSalva: String?, pronto: (String) -> Unit, erro: (String) -> Unit) {
        val futuro = ProcessCameraProvider.getInstance(act)
        futuro.addListener({
            try {
                val p = futuro.get()
                provider = p
                lentes = CameraSelector.DEFAULT_BACK_CAMERA.filter(p.availableCameraInfos)
                    .sortedBy { idDe(it).toIntOrNull() ?: 99 }
                if (lentes.isEmpty()) {
                    erro("Não achei a câmera traseira")
                } else {
                    idx = lentes.indexOfFirst { idDe(it) == lenteSalva }.takeIf { it >= 0 } ?: 0
                    pronto(montar())
                }
            } catch (e: Exception) {
                erro("Não consegui abrir a câmera: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(act))
    }

    /* liga a lente escolhida e devolve o texto da etiqueta (ex.: 1080p · 30 FPS · estável) */
    /* qualidade escolhida: "1080p30", "1080p60" ou "4k30" */
    var qualidade = "1080p30"
    var em4k = false
        private set

    fun montar(): String {
        val p = provider ?: return ""
        val info = lentes[idx]
        val id = idDe(info)
        p.unbindAll()
        val seletor = CameraSelector.Builder()
            .addCameraFilter { lista -> lista.filter { idDe(it) == id } }
            .build()
        val caps = Recorder.getVideoCapabilities(info)
        val qualidades = caps.getSupportedQualities(DynamicRange.SDR)
        val tem1080 = qualidades.contains(Quality.FHD)
        val usar4k = qualidade == "4k30" && qualidades.contains(Quality.UHD)
        val quer60 = qualidade == "1080p60" && tem1080
        em4k = usar4k
        fun gravador() = Recorder.Builder()
            .setQualitySelector(
                if (usar4k) QualitySelector.from(Quality.UHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
                else QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD))
            )
            .setTargetVideoEncodingBitRate(if (usar4k) 40_000_000 else if (quer60) 20_000_000 else if (tem1080) 12_000_000 else 8_000_000)
            .build()
        val podeEstavel = runCatching { caps.isStabilizationSupported }.getOrDefault(false)
        // tenta o melhor primeiro; se o celular recusar a combinação, tenta uma mais simples
        var estavel = false
        var quadros = 0
        var ultimoErro: Exception? = null
        // (estabilização, quadros por segundo); 0 = o celular escolhe
        val tentativas = (if (quer60) listOf(podeEstavel to 60, false to 60) else emptyList()) +
            listOf(podeEstavel to 30, false to 30, false to 0)
        for ((est, fps) in tentativas) {
            if (est && !podeEstavel) continue
            try {
                p.unbindAll()
                val construtor = VideoCapture.Builder(gravador())
                if (fps > 0) construtor.setTargetFrameRate(Range(fps, fps))
                if (est) construtor.setVideoStabilizationEnabled(true)
                val vc = construtor.build()
                val prev = Preview.Builder().build()
                prev.setSurfaceProvider(previa.surfaceProvider)
                val cam = p.bindToLifecycle(act, seletor, prev, vc)
                cam.cameraControl.setZoomRatio(1f)
                camera = cam
                captura = vc
                estavel = est
                quadros = fps
                ultimoErro = null
                break
            } catch (e: Exception) {
                ultimoErro = e
            }
        }
        ultimoErro?.let { throw it }
        return (if (usar4k) "4K" else if (tem1080) "1080p" else "720p") + (if (quadros > 0) " · $quadros FPS" else "") + if (estavel) " · estável" else ""
    }

    fun opcoesArquivo(nome: String): MediaStoreOutputOptions {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nome)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Saque")
        }
        return MediaStoreOutputOptions.Builder(act.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv)
            .build()
    }

    override fun desligar() {
        provider?.unbindAll()
        captura = null
        camera = null
    }
}

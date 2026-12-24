package app.saque.volei

import android.os.Build
import android.content.ContentValues
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.provider.MediaStore
import android.util.Range
import android.view.View
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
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
const val LIMITE_ARQUIVO = 3_800_000_000L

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
    /* qualidade escolhida: "1080p30", "1080p60", "4k30" ou "4k60" */
    var qualidade = "1080p60"
    var quadrosPedidos = 0
        private set
    var em4k = false
        private set

    /* bytes por segundo da qualidade em uso (para a conta de espaço) */
    fun taxa(): Long = when {
        em4k && quadrosPedidos >= 60 -> 7_550_000L
        em4k -> 5_050_000L
        qualidade == "1080p60" -> 2_550_000L
        else -> 1_550_000L
    }

    /* o celular oferece 60 quadros por segundo para apps nesta lente? */
    fun aceita60(info: CameraInfo): Boolean = runCatching {
        Camera2CameraInfo.from(info)
            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.any { it.upper >= 60 } ?: false
    }.getOrDefault(false)

    /* resumo do que o fabricante libera para apps em cada lente (para saber por que não saem 60 quadros) */
    fun relatorio(): String {
        val sb = StringBuilder("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n")
        for ((i, l) in lentes.withIndex()) runCatching {
            val c = Camera2CameraInfo.from(l)
            sb.append("\nCâmera ${i + 1}" + (if (i == idx) " (em uso)" else "") + "\n")
            val q = Recorder.getVideoCapabilities(l).getSupportedQualities(DynamicRange.SDR)
            sb.append("Qualidades: " + listOf(Quality.UHD to "4K", Quality.FHD to "1080p", Quality.HD to "720p").filter { it.first in q }.joinToString { it.second } + "\n")
            sb.append("60 quadros normal: " + (if (aceita60(l)) "sim" else "não") + "\n")
            val faixas = c.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            sb.append("Quadros: " + (faixas?.joinToString { "${it.lower}-${it.upper}" } ?: "?") + "\n")
            val m = c.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rapidas = m?.highSpeedVideoSizes?.map { t -> "${t.height}p até " + m.getHighSpeedVideoFpsRangesFor(t).maxOf { it.upper } }?.distinct()
            sb.append("Alta velocidade: " + (if (rapidas.isNullOrEmpty()) "não" else rapidas.joinToString()) + "\n")
        }
        return sb.toString()
    }

    /* ---------- zoom e controle da imagem ---------- */

    var zoomAtual = 1f
        private set

    fun limitesZoom(): Pair<Float, Float> {
        val z = camera?.cameraInfo?.zoomState?.value ?: return 1f to 1f
        return z.minZoomRatio to minOf(z.maxZoomRatio, 5f)
    }

    fun zoom(v: Float) {
        val (menor, maior) = limitesZoom()
        zoomAtual = v.coerceIn(menor, maxOf(menor, maior))
        camera?.cameraControl?.setZoomRatio(zoomAtual)
    }

    /* o que a câmera está usando agora no automático */
    @Volatile private var expNs = 0L
    @Volatile private var iso = 0
    @Volatile private var foco = -1f
    private val leitura = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, t: TotalCaptureResult) {
            if (modoImagem != "auto") return
            t.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { expNs = it }
            t.get(CaptureResult.SENSOR_SENSITIVITY)?.let { iso = it }
            t.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { foco = it }
        }
    }

    /* "auto", "travada" (luz e cor fixas) ou "ginasio" (obturador rápido, em múltiplo da rede de 60 Hz) */
    @Volatile var modoImagem = "auto"
        private set

    /* muda o controle da imagem; devolve um texto para mostrar, ou null se este celular não deixa */
    fun imagem(modo: String): String? {
        val cam = camera ?: return null
        val ctl = Camera2CameraControl.from(cam.cameraControl)
        if (modo == "auto") {
            modoImagem = "auto"
            ctl.clearCaptureRequestOptions()
            return "Imagem no automático"
        }
        val op = CaptureRequestOptions.Builder()
        var texto = "Luz e cor travadas"
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        if (modo == "ginasio") {
            val manual = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
            val faixa = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            if (!manual || faixa == null || expNs <= 0 || iso <= 0) return null
            val luz = expNs.toDouble() * iso
            // o mais rápido que ainda cabe na sensibilidade do sensor, sem passar de ISO 3200 (granulado)
            val teto = minOf(faixa.upper, 3200)
            val div = if (luz / (1e9 / 240) <= teto) 240 else 120
            // com muito sol, nem a menor sensibilidade basta: encurta mais, senão a imagem estoura
            val exp = minOf(1_000_000_000L / div, (luz / faixa.lower).toLong())
            val novoIso = (luz / exp).toInt().coerceIn(faixa.lower, faixa.upper)
            op.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, novoIso)
                .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / quadrosPedidos.coerceAtLeast(30))
            texto = "Modo ginásio: obturador 1/${Math.round(1e9 / exp)}, ISO $novoIso" +
                if (luz / exp > faixa.upper) ". Está escuro: a imagem pode ficar escura; se ficar, use Automática." else ""
        } else {
            op.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
        }
        op.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
        val fixa = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?.contains(CaptureRequest.CONTROL_AF_MODE_OFF) == true
        if (fixa && foco >= 0f) op.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, foco)
        modoImagem = modo
        ctl.setCaptureRequestOptions(op.build())
        return texto
    }

    fun montar(): String {
        // a leitura de luz vale para a lente e a qualidade antigas: recomeça no automático
        modoImagem = "auto"
        expNs = 0L
        val p = provider ?: return ""
        val info = lentes[idx]
        val id = idDe(info)
        // se a troca falhar, nada fica preso à câmera antiga
        captura = null
        camera = null
        p.unbindAll()
        val seletor = CameraSelector.Builder()
            .addCameraFilter { lista -> lista.filter { idDe(it) == id } }
            .build()
        // a lista oficial do aparelho às vezes vem incompleta: se faltar a qualidade pedida, pergunta ao codificador de vídeo
        var origem = Recorder.VIDEO_CAPABILITIES_SOURCE_CAMCORDER_PROFILE
        var caps = Recorder.getVideoCapabilities(info)
        var qualidades = caps.getSupportedQualities(DynamicRange.SDR)
        val desejada = if (qualidade.startsWith("4k")) Quality.UHD else Quality.FHD
        if (desejada !in qualidades) {
            val c2 = Recorder.getVideoCapabilities(info, Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES)
            val q2 = c2.getSupportedQualities(DynamicRange.SDR)
            if (desejada in q2 || qualidades.isEmpty()) {
                origem = Recorder.VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES
                caps = c2
                qualidades = q2
            }
        }
        val tem1080 = qualidades.contains(Quality.FHD)
        val usar4k = qualidade.startsWith("4k") && qualidades.contains(Quality.UHD)
        val quer60 = qualidade.endsWith("60") && tem1080 && aceita60(info)
        em4k = usar4k
        fun gravador() = Recorder.Builder()
            .setVideoCapabilitiesSource(origem)
            .setQualitySelector(
                if (usar4k) QualitySelector.from(Quality.UHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.UHD))
                else QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
            )
            .setTargetVideoEncodingBitRate(if (usar4k && quer60) 60_000_000 else if (usar4k) 40_000_000 else if (quer60) 20_000_000 else if (tem1080) 12_000_000 else 8_000_000)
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
                // a prévia no mesmo formato do vídeo (16:9): o que aparece na tela é o que fica gravado
                val cp = Preview.Builder().setResolutionSelector(
                    ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()
                )
                Camera2Interop.Extender(cp).setSessionCaptureCallback(leitura)
                val prev = cp.build()
                prev.setSurfaceProvider(previa.surfaceProvider)
                val cam = p.bindToLifecycle(act, seletor, prev, vc)
                camera = cam
                zoom(zoomAtual)
                imagem(modoImagem)
                captura = vc
                estavel = est
                quadros = fps
                quadrosPedidos = fps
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
            // trava de segurança: nenhum arquivo passa de ~3,8 GB; se chegar lá, o app fecha e abre outro sozinho
            .setFileSizeLimit(LIMITE_ARQUIVO)
            .build()
    }

    override fun desligar() {
        provider?.unbindAll()
        captura = null
        camera = null
    }
}

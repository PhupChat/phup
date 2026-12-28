@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package br.com.kobbo.phup.media

import br.com.kobbo.phup.data.FileDraft
import br.com.kobbo.phup.data.FileType
import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.MAX_AUTO_DOWNLOAD
import br.com.kobbo.phup.data.MAX_FILE
import br.com.kobbo.phup.data.MAX_LINK_PICTURE
import br.com.kobbo.phup.data.MAX_PORTRAIT
import br.com.kobbo.phup.data.SmallPicture
import br.com.kobbo.phup.data.diskDispatcher
import br.com.kobbo.phup.data.formatSize
import br.com.kobbo.phup.data.newId
import br.com.kobbo.phup.data.safeFileName
import br.com.kobbo.phup.data.toByteArray
import br.com.kobbo.phup.data.toNSData
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSize
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSItemProvider
import platform.Foundation.NSURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIColor
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIGraphicsImageRendererFormatRangeStandard
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerCameraDevice
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerMediaURL
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerQualityTypeHigh
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UIRectFill
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject

private const val QUALITY = 0.82
private const val PORTRAIT_SIDE = 320.0
private const val LINK_SIDE = 480.0

/** Menor que isto, é um ícone ou um ponto invisível de contagem de visitas. */
private const val LINK_MINIMUM = 64
private const val MAX_FILES = 10
private const val GIF = "com.compuserve.gif"
private const val IMAGE = "public.image"
private const val MOVIE = "public.movie"

/** O que saiu errado, pronto para mostrar. */
class FileProblem(override val message: String) : IOException(message)

/** O iPhone não segura quem recebe a resposta de uma folha: sem isto, ela sumiria antes da escolha. */
private val waiting = mutableSetOf<NSObject>()

/** Mostra uma folha do sistema e espera a resposta. Tudo na linha das telas. */
internal suspend fun <T> ask(show: (CancellableContinuation<T>) -> NSObject): T {
    var delegate: NSObject? = null
    try {
        return suspendCancellableCoroutine { reply -> delegate = show(reply).also { waiting += it } }
    } finally {
        delegate?.let { waiting -= it }
    }
}

internal fun <T> CancellableContinuation<T>.answer(value: T) {
    if (isActive) resume(value)
}

/** A cópia de uma imagem ou, se [isVideo], de um vídeo escolhido na galeria. Quem recebe apaga. */
internal class Chosen(val file: LocalFile, val isGif: Boolean, val isVideo: Boolean = false)

/**
 * Abre a galeria. O iPhone entrega só a imagem escolhida, então o app não precisa da permissão de
 * ver as fotos. `null` se a pessoa desistiu. Copiar um vídeo pode demorar, e [onVideo] avisa antes.
 */
internal suspend fun chooseFromGallery(videos: Boolean = false, onVideo: () -> Unit = {}): Chosen? {
    val provider = ask<NSItemProvider?> { reply ->
        val configuration = PHPickerConfiguration().apply {
            filter = if (videos) PHPickerFilter.anyFilterMatchingSubfilters(listOf(PHPickerFilter.imagesFilter, PHPickerFilter.videosFilter)) else PHPickerFilter.imagesFilter
        }
        val delegate = object : NSObject(), PHPickerViewControllerDelegateProtocol {
            override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
                picker.dismissViewControllerAnimated(true, null)
                reply.answer((didFinishPicking.firstOrNull() as? PHPickerResult)?.itemProvider)
            }
        }
        present(PHPickerViewController(configuration).also { it.delegate = delegate })
        delegate
    } ?: return null
    val isGif = provider.hasItemConformingToTypeIdentifier(GIF)
    // Uma Live Photo tem os dois, e segue como foto.
    val isVideo = videos && !provider.hasItemConformingToTypeIdentifier(IMAGE) && provider.hasItemConformingToTypeIdentifier(MOVIE)
    if (isVideo) onVideo()
    val type = if (isVideo) MOVIE else if (isGif) GIF else IMAGE
    val copy = suspendCancellableCoroutine<LocalFile?> { reply ->
        provider.loadFileRepresentationForTypeIdentifier(type) { url, _ ->
            // O original some assim que esta função termina.
            // O iPhone reconhece um vídeo pela extensão.
            val target = temporaryPlace(if (isVideo) "video-${newId()}.${url?.pathExtension ?: "mov"}" else "imagem-${newId()}")
            val done = try {
                url?.path?.let { LocalFile(it).copyTo(target) } != null
            } catch (_: IOException) {
                false
            }
            if (!done || !reply.isActive) target.delete()
            reply.answer(target.takeIf { done })
        }
    }
    return Chosen(copy ?: throw FileProblem(if (isVideo) "Não foi possível abrir o vídeo" else "Não foi possível abrir a imagem"), isGif, isVideo)
}

internal fun hasCamera() = UIImagePickerController.isSourceTypeAvailable(UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera)

internal suspend fun takePhoto(selfie: Boolean = false): UIImage? = openCamera({ it[UIImagePickerControllerOriginalImage] as? UIImage }) {
    val front = UIImagePickerControllerCameraDevice.UIImagePickerControllerCameraDeviceFront
    if (selfie && UIImagePickerController.isCameraDeviceAvailable(front)) it.cameraDevice = front
}

/** O vídeo gravado, em uma pasta temporária. O iPhone pede o microfone na primeira vez. */
internal suspend fun recordVideo(): LocalFile? = openCamera({ info -> (info[UIImagePickerControllerMediaURL] as? NSURL)?.path?.let(::LocalFile) }) {
    it.mediaTypes = listOf(MOVIE)
    it.videoQuality = UIImagePickerControllerQualityTypeHigh
    it.videoMaximumDuration = MAX_VIDEO_MS / 1_000.0
}

private suspend fun <T> openCamera(read: (Map<Any?, *>) -> T?, prepare: (UIImagePickerController) -> Unit = {}): T? = ask { reply ->
    val delegate = object : NSObject(), UIImagePickerControllerDelegateProtocol, UINavigationControllerDelegateProtocol {
        override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, *>) {
            picker.dismissViewControllerAnimated(true, null)
            reply.answer(read(didFinishPickingMediaWithInfo))
        }

        override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
            picker.dismissViewControllerAnimated(true, null)
            reply.answer(null)
        }
    }
    val camera = UIImagePickerController()
    camera.sourceType = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera
    prepare(camera)
    camera.delegate = delegate
    present(camera)
    delegate
}

/** Os arquivos escolhidos, já copiados, e o primeiro problema, se houve. */
internal suspend fun chooseFiles(): Pair<List<FileDraft>, String?> {
    val urls = ask<List<NSURL>> { reply ->
        val delegate = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) =
                reply.answer(didPickDocumentsAtURLs.filterIsInstance<NSURL>())

            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = reply.answer(emptyList())
        }
        present(
            UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true).also {
                it.allowsMultipleSelection = true
                it.delegate = delegate
            },
        )
        delegate
    }
    val results = withContext(diskDispatcher) { urls.take(MAX_FILES).map(::keepFile) }
    val problem = results.firstNotNullOfOrNull { it.exceptionOrNull()?.message }
        ?: if (urls.size > MAX_FILES) "Só cabem $MAX_FILES arquivos por vez" else null
    return results.mapNotNull { it.getOrNull() } to problem
}

/** O arquivo vai como ele é: diferente das fotos, nada é reduzido nem retirado. */
private fun keepFile(url: NSURL): Result<FileDraft> {
    val source = LocalFile(url.path ?: return Result.failure(FileProblem("Não foi possível abrir o arquivo")))
    val name = safeFileName(url.lastPathComponent.orEmpty())
    if (source.length() > MAX_FILE) {
        source.delete()
        return Result.failure(FileProblem("$name passa do limite de ${formatSize(100_000_000)}"))
    }
    val target = temporaryPlace("arquivo-${newId()}")
    return if (source.moveTo(target)) {
        Result.success(FileDraft(FileType.File, target.path, name = name))
    } else {
        Result.failure(FileProblem("Não foi possível abrir $name"))
    }
}

/** GIFs seguem como estão, para não perder o movimento; o resto vira foto. */
internal suspend fun toDraft(chosen: Chosen, side: Int, gifs: Boolean): FileDraft = withContext(diskDispatcher) {
    val image = UIImage.imageWithContentsOfFile(chosen.file.path)
    if (image == null) {
        chosen.file.delete()
        throw FileProblem("Não foi possível abrir a imagem")
    }
    if (chosen.isGif && gifs) {
        if (chosen.file.length() > MAX_AUTO_DOWNLOAD) {
            chosen.file.delete()
            throw FileProblem("O GIF passa do limite de ${formatSize(10_000_000)}")
        }
        val (width, height) = image.size.useContents { width.roundToInt() to height.roundToInt() }
        return@withContext FileDraft(FileType.Gif, chosen.file.path, width, height)
    }
    try {
        photoDraft(image, side)
    } finally {
        chosen.file.delete()
    }
}

internal suspend fun toDraft(photo: UIImage, side: Int): FileDraft = withContext(diskDispatcher) { photoDraft(photo, side) }

/**
 * Reduz e regrava como JPEG. Regravar também tira os dados escondidos no arquivo original, como o
 * lugar onde a foto foi feita.
 */
private fun photoDraft(image: UIImage, side: Int): FileDraft = autoreleasepool {
    val (width, height) = image.size.useContents { width to height }
    val scale = min(1.0, side / max(width, height))
    val newWidth = max(1, (width * scale).roundToInt())
    val newHeight = max(1, (height * scale).roundToInt())
    val size = CGSizeMake(newWidth.toDouble(), newHeight.toDouble())
    // Reduz sem abrir a foto inteira na memória, e depois desenha de novo já na posição certa.
    val small = if (scale < 1) image.imageByPreparingThumbnailOfSize(size) ?: image else image
    val drawn = draw(size) { small.drawInRect(CGRectMake(0.0, 0.0, newWidth.toDouble(), newHeight.toDouble())) }
    val bytes = UIImageJPEGRepresentation(drawn, QUALITY)?.toByteArray() ?: throw FileProblem("Não foi possível abrir a foto")
    val target = temporaryPlace("foto-${newId()}.jpg")
    try {
        target.writeBytes(bytes)
    } catch (_: IOException) {
        target.delete()
        throw FileProblem("Não há espaço para a foto")
    }
    FileDraft(FileType.Photo, target.path, newWidth, newHeight)
}

/** Um ponto é um pixel, sem transparência, que o JPEG não tem. */
private fun draw(size: CValue<CGSize>, content: () -> Unit): UIImage {
    val format = UIGraphicsImageRendererFormat().apply {
        setScale(1.0)
        setOpaque(true)
        setPreferredRange(UIGraphicsImageRendererFormatRangeStandard)
    }
    return UIGraphicsImageRenderer(size, format).imageWithActions { context ->
        UIColor.whiteColor.setFill()
        size.useContents { context?.fillRect(CGRectMake(0.0, 0.0, width, height)) }
        content()
    }
}

/** Recorta o centro da foto em um quadrado pequeno, que cabe dentro de uma mensagem. */
internal fun portrait(path: String): ByteArray? {
    val image = UIImage.imageWithContentsOfFile(path) ?: return null
    val (width, height) = image.size.useContents { width to height }
    val scale = PORTRAIT_SIDE / min(width, height)
    val square = draw(CGSizeMake(PORTRAIT_SIDE, PORTRAIT_SIDE)) {
        image.drawInRect(CGRectMake((PORTRAIT_SIDE - width * scale) / 2, (PORTRAIT_SIDE - height * scale) / 2, width * scale, height * scale))
    }
    return generateSequence(85) { it - 10 }.takeWhile { it > 0 }
        .mapNotNull { UIImageJPEGRepresentation(square, it / 100.0)?.toByteArray() }
        .firstOrNull { it.size <= MAX_PORTRAIT }
}

/** A foto de uma prévia de link, pequena o bastante para ir dentro da mensagem. */
internal fun linkPicture(bytes: ByteArray): SmallPicture? = autoreleasepool {
    val image = UIImage.imageWithData(bytes.toNSData()) ?: return@autoreleasepool null
    val (width, height) = image.size.useContents { width to height }
    if (min(width, height) < LINK_MINIMUM) return@autoreleasepool null
    val scale = min(1.0, LINK_SIDE / max(width, height))
    val newWidth = max(1, (width * scale).roundToInt())
    val newHeight = max(1, (height * scale).roundToInt())
    val picture = draw(CGSizeMake(newWidth.toDouble(), newHeight.toDouble())) {
        image.drawInRect(CGRectMake(0.0, 0.0, newWidth.toDouble(), newHeight.toDouble()))
    }
    generateSequence(80) { it - 10 }.takeWhile { it > 0 }
        .mapNotNull { UIImageJPEGRepresentation(picture, it / 100.0)?.toByteArray() }
        .firstOrNull { it.size <= MAX_LINK_PICTURE }
        ?.let { SmallPicture(it, newWidth, newHeight) }
}

/** Um QR code em preto e branco, com 24 pontos por quadrado. */
internal fun codePicture(squares: List<List<Boolean>>, margin: Int): UIImage {
    val square = 24.0
    val side = (squares.size + 2 * margin) * square
    return draw(CGSizeMake(side, side)) {
        UIColor.blackColor.setFill()
        squares.forEachIndexed { y, row ->
            row.forEachIndexed { x, dark -> if (dark) UIRectFill(CGRectMake((margin + x) * square, (margin + y) * square, square, square)) }
        }
    }
}

@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.media

import br.com.kobbo.phup.data.LocalFile
import br.com.kobbo.phup.data.diskDispatcher
import br.com.kobbo.phup.data.safeFileName
import br.com.kobbo.phup.ui.IosPlatform
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Photos.PHAssetChangeRequest
import platform.Photos.PHPhotoLibrary
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIImage
import platform.UIKit.UIViewController

private val main = CoroutineScope(Dispatchers.Main)

fun temporaryPlace(name: String) = LocalFile(NSTemporaryDirectory().trimEnd('/') + "/" + name)

/** Mostra uma tela do sistema por cima do que estiver aberto. */
internal fun present(screen: UIViewController) {
    var top = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return
    while (true) top = top.presentedViewController?.takeIf { !it.beingDismissed } ?: break
    top.presentViewController(screen, animated = true, completion = null)
}

/** A folha do sistema, com os apps que aceitam [item]. */
internal fun share(vararg items: Any) = present(UIActivityViewController(items.toList(), null))

/** Guardados, os arquivos não têm nome: quem recebe precisa de uma cópia com o nome certo. */
internal fun shareFile(path: String, name: String) {
    main.launch {
        val copy = try {
            withContext(diskDispatcher) {
                val folder = temporaryPlace("abrir").apply {
                    deleteAll()
                    makeFolders()
                }
                LocalFile(folder, safeFileName(name)).also { LocalFile(path).copyTo(it) }
            }
        } catch (_: IOException) {
            return@launch IosPlatform.toast("Não foi possível abrir o arquivo")
        }
        share(NSURL.fileURLWithPath(copy.path))
    }
}

/** O iPhone pede a permissão de guardar fotos na primeira vez. */
internal fun saveToGallery(path: String) {
    val image = UIImage.imageWithContentsOfFile(path) ?: return IosPlatform.toast("Não foi possível salvar a foto")
    addToGallery("Foto salva", "Não foi possível salvar a foto") { PHAssetChangeRequest.creationRequestForAssetFromImage(image) }
}

internal fun saveVideoToGallery(path: String) = addToGallery("Vídeo salvo", "Não foi possível salvar o vídeo") {
    PHAssetChangeRequest.creationRequestForAssetFromVideoAtFileURL(NSURL.fileURLWithPath(path))
}

private fun addToGallery(saved: String, problem: String, change: () -> Unit) =
    PHPhotoLibrary.sharedPhotoLibrary().performChanges({ change() }) { done, _ ->
        main.launch { IosPlatform.toast(if (done) saved else problem) }
    }

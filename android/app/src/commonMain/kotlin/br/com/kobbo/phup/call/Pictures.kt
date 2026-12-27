package br.com.kobbo.phup.call

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/** As imagens de uma câmera, que podem aparecer em mais de um lugar ao mesmo tempo. */
interface PictureFeed {
    /** Corta as sobras quando o formato é parecido com o da tela. [corner] arredonda os cantos. */
    @Composable
    fun Show(mirror: Boolean, corner: Dp, modifier: Modifier)
}

/** De onde vêm as imagens de uma chamada. */
interface CallPictures {
    val mine: PictureFeed
    val theirs: PictureFeed

    /** O vídeo de cada pessoa de uma chamada em grupo. */
    fun feedOf(person: String): PictureFeed
}

package br.com.kobbo.phup.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** O lado menor dos vídeos das conversas, em pontos. */
const val VIDEO_SIDE = 720

/** Mais longo que isto, o vídeo perderia qualidade demais para caber no maior arquivo que o app envia. */
const val MAX_VIDEO_MS = 10 * 60_000L

/** Quanto ocupa um segundo de vídeo com som, em bits. */
const val VIDEO_BITRATE = 2_000_000L

/** Dez minutos cabem com folga no maior arquivo. */
private const val VIDEO_SIZE = 90L * 1024 * 1024

/** Quantos bits cada segundo pode ter para o vídeo inteiro caber em uma mensagem. */
fun videoBitrate(durationMs: Long): Long = minOf(VIDEO_BITRATE, VIDEO_SIZE * 8 * 1_000 / durationMs.coerceAtLeast(1))

/** O instante da miniatura: o começo de um vídeo costuma ser escuro ou tremido. */
fun posterTime(durationMs: Long): Long = minOf(durationMs / 10, 1_000)

const val VIDEO_TOO_LONG = "O vídeo passa do limite de 10 minutos. Corte um pedaço e tente de novo."
const val VIDEO_BROKEN = "Não foi possível preparar o vídeo. Você ainda pode mandar como arquivo."

/** Toca um vídeo guardado no aparelho, com os botões de cada sistema. Começa sozinho e para ao sair da tela. */
@Composable
expect fun VideoPlayer(path: String, modifier: Modifier = Modifier)

/** Copia um vídeo para a galeria. */
@Composable
expect fun rememberSaveVideo(): (path: String) -> Unit

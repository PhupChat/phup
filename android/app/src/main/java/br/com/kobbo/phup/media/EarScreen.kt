package br.com.kobbo.phup.media

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager

/** Enquanto ligado, apaga a tela com o celular na orelha, para o rosto não tocar em nada. */
class EarScreen(context: Context, name: String) {
    private val lock = context.getSystemService(PowerManager::class.java).run {
        val level = PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK
        if (isWakeLockLevelSupported(level)) newWakeLock(level, name).apply { setReferenceCounted(false) } else null
    }

    @SuppressLint("WakelockTimeout") // quem liga também desliga
    fun set(on: Boolean) {
        val lock = lock ?: return
        // Ao desligar, a tela só volta quando o celular sai da orelha.
        if (on) lock.acquire() else if (lock.isHeld) lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }
}

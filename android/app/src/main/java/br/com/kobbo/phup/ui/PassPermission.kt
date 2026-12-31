package br.com.kobbo.phup.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import br.com.kobbo.phup.location.canNoticePasses

/** Uma resposta mais rápida que isto não veio da pessoa: o Android já não mostra a pergunta. */
private const val UNSEEN = 400L

private fun Context.openPermissions() =
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

private val Context.precise
    get() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** O Android só deixa pedir o tempo todo depois da localização precisa, e em outra pergunta. */
@Composable
actual fun rememberPassAccess(onAnswer: () -> Unit): PassAccess {
    val context = LocalContext.current
    val asked = remember { mutableLongStateOf(0) }
    fun answered() {
        onAnswer()
        if (!canNoticePasses(context) && SystemClock.elapsedRealtime() - asked.longValue < UNSEEN) context.openPermissions()
    }
    val always = rememberLauncherForActivityResult(RequestPermission()) { answered() }
    fun askAlways() {
        asked.longValue = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) always.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else onAnswer()
    }
    val first = rememberLauncherForActivityResult(RequestMultiplePermissions()) { if (context.precise) askAlways() else answered() }
    return remember(context) {
        object : PassAccess {
            override val ready get() = canNoticePasses(context)
            override val choice = "Permitir o tempo todo"

            override fun ask() {
                if (context.precise) return askAlways()
                asked.longValue = SystemClock.elapsedRealtime()
                first.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        }
    }
}

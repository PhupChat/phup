package br.com.kobbo.phup.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import br.com.kobbo.phup.BuildConfig
import br.com.kobbo.phup.PhupApp
import br.com.kobbo.phup.data.WatchedSpot
import br.com.kobbo.phup.push.Schedule
import br.com.kobbo.phup.ui.Preferences
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** Perceber uma chegada com o app fechado pede a localização precisa e o tempo todo. */
fun canNoticePasses(context: Context): Boolean {
    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    return granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
}

/**
 * Pede ao Google Play Services que vigie os lugares em que a pessoa avisa. Ele acorda o app em cada chegada ou
 * saída, e o Phup não lê a posição. Sem os serviços do Google no aparelho, nada é avisado.
 */
class SpotHost(private val app: PhupApp) {
    private val client by lazy { LocationServices.getGeofencingClient(app) }
    private val known = Preferences(app, STORE)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope) {
        val spots = app.repository.flatMapLatest { it?.watchedSpots ?: flowOf(emptyList()) }
        // Voltar ao app confere de novo a permissão.
        scope.launch { combine(spots, app.foreground) { all, _ -> all }.collectLatest(::watch) }
    }

    /** Ligar o aparelho apaga os lugares do sistema. Uma vez por dia, com o app em uso, eles são refeitos por garantia. */
    private fun signature(spots: List<WatchedSpot>): String {
        if (spots.isEmpty()) return ""
        val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)
        val day = System.currentTimeMillis() / (24 * 60 * 60 * 1_000L)
        return "$boot/${BuildConfig.VERSION_CODE}/$day/" + spots.map { it.toString() }.sorted().joinToString("|")
    }

    @SuppressLint("MissingPermission")
    private fun watch(all: List<WatchedSpot>) {
        val spots = if (canNoticePasses(app)) all else emptyList()
        val wanted = signature(spots)
        if (wanted == known.get(WATCHING).orEmpty()) return
        val notice = notice()
        client.removeGeofences(notice)
        known.put(WATCHING, "")
        if (spots.isEmpty()) return
        val fences = spots.map {
            Geofence.Builder()
                .setRequestId(it.id)
                .setCircularRegion(it.place.latitude, it.place.longitude, it.radius.toFloat())
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                // Só passar em frente não é chegar.
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_DWELL or Geofence.GEOFENCE_TRANSITION_EXIT)
                .setLoiteringDelay(STAY)
                .build()
        }
        // O sistema conta logo onde o aparelho está: é assim que uma saída com o celular desligado não se perde.
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_DWELL or GeofencingRequest.INITIAL_TRIGGER_EXIT)
            .addGeofences(fences)
            .build()
        try {
            // Com a localização do celular desligada isto falha, e a próxima abertura do app tenta de novo.
            client.addGeofences(request, notice).addOnSuccessListener { known.put(WATCHING, wanted) }
        } catch (_: SecurityException) {
            // a permissão foi retirada agora
        }
    }

    /** O sistema preenche o aviso com o que aconteceu, por isso ele precisa ser mutável. Só o Phup o recebe. */
    private fun notice(): PendingIntent {
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(app, 0, Intent(app, PassReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }

    companion object {
        private const val STORE = "lugares"
        private const val WATCHING = "vigiando"
        private const val STAY = 60_000

        /** O sistema deixou de vigiar: a próxima abertura do app refaz tudo. */
        fun forget(context: Context) = Preferences(context, STORE).put(WATCHING, "")
    }
}

/** Chegou a um lugar ou saiu dele. */
class PassReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return SpotHost.forget(context)
        val inside = event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_EXIT
        val spots = event.triggeringGeofences.orEmpty().map { it.requestId }
        val app = context.applicationContext as PhupApp
        val pending = goAsync()
        app.scope.launch {
            try {
                val repository = app.currentRepository ?: return@launch
                val news = spots.count { repository.passSpot(it, inside) }
                if (news > 0 && !Schedule.deliver(app)) Schedule.retryWithNetwork(app)
            } catch (_: IOException) {
                Schedule.retryWithNetwork(app)
            } finally {
                pending.finish()
            }
        }
    }
}

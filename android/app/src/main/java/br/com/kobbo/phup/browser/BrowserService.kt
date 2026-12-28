package br.com.kobbo.phup.browser

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import br.com.kobbo.phup.MainActivity
import br.com.kobbo.phup.PhupApp
import br.com.kobbo.phup.R
import br.com.kobbo.phup.push.Notifier
import br.com.kobbo.phup.ui.BROWSERS_NOTICE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private const val CHANNEL = "navegador"
private const val NOTIFICATION = 4

/** Quanto esperar por uma página: ela some por instantes quando a rede troca ou a pessoa a recarrega. */
private const val PATIENCE = 60_000L

/** `null` sem uma conta em uso. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun PhupApp.serving(): Flow<Boolean?> =
    repository.flatMapLatest { it?.browsers?.active ?: flowOf(null) }.distinctUntilChanged()

/** Mantém o app conectado enquanto há uma página do Phup aberta em um navegador, mesmo fora da tela. */
class BrowserHost(private val app: PhupApp) {
    fun start(scope: CoroutineScope) {
        NotificationManagerCompat.from(app).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName("Phup no navegador").build(),
        )
        scope.launch {
            combine(app.serving(), app.foreground) { active, shown -> active == true && shown }
                .distinctUntilChanged()
                .collect { if (it) serve(app) }
        }
    }

    companion object {
        /** Chamado com o app na tela ou logo depois de um aviso do Firebase, quando o Android deixa abrir o serviço. */
        fun serve(app: PhupApp) {
            try {
                ContextCompat.startForegroundService(app, Intent(app, BrowserService::class.java))
            } catch (_: IllegalStateException) {
                // o Android não deixou: a página pede de novo, ou a pessoa abre o app
            }
        }
    }
}

class BrowserService : Service() {
    private val scope = MainScope()
    private val app get() = application as PhupApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app.servingBrowser.value = true
        scope.launch {
            app.serving().collectLatest { active ->
                if (active == true) return@collectLatest
                if (active == false) delay(PATIENCE)
                ServiceCompat.stopForeground(this@BrowserService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification(this), type)
        } catch (_: SecurityException) {
            stopSelf()
        } catch (_: IllegalStateException) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        app.servingBrowser.value = false
        scope.cancel()
        super.onDestroy()
    }
}

private fun notification(context: Context): Notification {
    val open = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(Notifier.CHAT_ID, BROWSERS_NOTICE)
    return NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(ContextCompat.getColor(context, R.color.brand))
        .setContentTitle("Phup aberto no navegador")
        .setContentText("Se não é você, toque para desconectar")
        .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true)
        .build()
}

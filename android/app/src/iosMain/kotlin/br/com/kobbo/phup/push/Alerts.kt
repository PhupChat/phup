package br.com.kobbo.phup.push

import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.approvalsText
import br.com.kobbo.phup.data.newMessages
import br.com.kobbo.phup.data.news
import br.com.kobbo.phup.data.summary
import br.com.kobbo.phup.ui.GUARDIAN_NOTICE
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationInterruptionLevel
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNPushNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter

/** Os avisos na tela do iPhone, um por conversa. */
internal object Alerts {
    private const val CHAT = "conversa:"
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    /** O lugar do app que um aviso abre. */
    fun placeOf(notice: String) = if (notice == GUARDIAN_NOTICE) notice else notice.takeIf { it.startsWith(CHAT) }?.removePrefix(CHAT)

    /** Sem [sound], ele só troca o texto de um aviso que já tocou. */
    fun show(chat: Chat, sound: Boolean) = post(CHAT + chat.contact.id, sound && chat.alerts.sound?.uri != "") {
        setTitle(chat.contact.name)
        setThreadIdentifier(chat.contact.id)
        setBody(
            if (chat.alerts.hideText) {
                newMessages(chat.unread)
            } else {
                chat.news.joinToString("\n") { message -> message.author?.let { "$it: " }.orEmpty() + message.content.summary() }
            },
        )
    }

    fun showApprovals(pending: Int, sound: Boolean) = post(GUARDIAN_NOTICE, sound) {
        setTitle("Guardião")
        setBody(approvalsText(pending))
    }

    private fun post(id: String, sound: Boolean, fill: UNMutableNotificationContent.() -> Unit) {
        val content = UNMutableNotificationContent().apply(fill)
        if (sound) {
            content.setSound(UNNotificationSound.defaultSound)
        } else {
            content.setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelPassive)
        }
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, null), null)
    }

    fun clear(chatId: String) {
        center.removeDeliveredNotificationsWithIdentifiers(listOf(CHAT + chatId))
        clearGeneric()
    }

    fun clearApprovals() = center.removeDeliveredNotificationsWithIdentifiers(listOf(GUARDIAN_NOTICE))

    /** Os que vieram do servidor, que dizem só que chegou algo. */
    fun clearGeneric() = center.getDeliveredNotificationsWithCompletionHandler { all ->
        val generic = all.orEmpty().filterIsInstance<UNNotification>().map { it.request }.filter { it.trigger is UNPushNotificationTrigger }
        if (generic.isNotEmpty()) center.removeDeliveredNotificationsWithIdentifiers(generic.map { it.identifier })
    }

    fun clearAll() = center.removeAllDeliveredNotifications()

    /** O número no ícone do app. */
    fun count(unread: Int) = center.setBadgeCount(unread.toLong(), null)
}

package br.com.kobbo.phup

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.ContentProviderOperation
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.RawContacts
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.call.OngoingCall
import br.com.kobbo.phup.data.Chat
import br.com.kobbo.phup.data.ChatRepository
import br.com.kobbo.phup.data.FakeChatRepository
import br.com.kobbo.phup.data.LocalStore
import br.com.kobbo.phup.data.PhoneContact
import br.com.kobbo.phup.ui.PhupNavigation
import br.com.kobbo.phup.ui.PhupTheme
import br.com.kobbo.phup.ui.ThemeSettings
import br.com.kobbo.phup.ui.readLinked
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val NUMBER = "+55 11 91234-5678"

/** As conversas fictícias, com a Bia vinculada a um contato da agenda e o Caio não. */
private class Linked(fake: FakeChatRepository) : ChatRepository by fake {
    override val demo = false
    override val chats: StateFlow<List<Chat>> = MutableStateFlow(
        fake.chats.value.map {
            if (it.contact.id == "bia") it.copy(contact = it.contact.copy(phone = PhoneContact("content://contatos/1", "Bia", listOf(NUMBER)))) else it
        },
    )
}

@RunWith(AndroidJUnit4::class)
class CallChoiceTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val calls = mutableListOf<Pair<String, Boolean>>()
    private val requested = MutableStateFlow<String?>(null)

    /** O telefone, que não chega a abrir. */
    private val dialer = Instrumentation.ActivityMonitor(
        IntentFilter(Intent.ACTION_DIAL).apply { addDataScheme("tel") },
        Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null),
        true,
    )

    @Before
    fun abreOApp() {
        instrumentation.addMonitor(dialer)
        val store = object : LocalStore {
            override fun get(key: String): String? = null
            override fun put(key: String, value: String) = Unit
        }
        val settings = ThemeSettings(store)
        val repository = Linked(FakeChatRepository(CoroutineScope(SupervisorJob() + Dispatchers.Main)))
        screen.setContent {
            PhupTheme(settings) {
                PhupNavigation(
                    repository, settings, requested, MutableStateFlow(null), MutableStateFlow(null),
                    ongoing = MutableStateFlow(emptyMap<String, OngoingCall>()),
                    onCall = { id, video -> calls += id to video },
                    demoCall = { _, _ -> },
                    onLogout = null,
                    onDeleteAccount = null,
                )
            }
        }
    }

    @After
    fun soltaOTelefone() = instrumentation.removeMonitor(dialer)

    private fun callFrom(chat: String, button: String = "Chamada de voz") {
        requested.value = chat
        screen.waitForIdle()
        screen.onNodeWithContentDescription(button).performClick()
        screen.waitForIdle()
    }

    @Test
    fun vinculadoEscolhePeloPhup() {
        callFrom("bia")
        assertEquals(emptyList<Pair<String, Boolean>>(), calls)
        Thread.sleep(700)
        val shot = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir(null), "ligar.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        screen.onNodeWithText("Ligar pelo Phup").performClick()
        screen.waitForIdle()
        assertEquals(listOf("bia" to false), calls)
        assertEquals(0, dialer.hits)
    }

    @Test
    fun vinculadoEscolhePeloCelular() {
        callFrom("bia")
        screen.onNodeWithText(NUMBER).assertExists()
        screen.onNodeWithText("Ligar pelo celular").performClick()
        screen.waitForIdle()
        assertEquals(1, dialer.hits)
        assertEquals(emptyList<Pair<String, Boolean>>(), calls)
        screen.onNodeWithText("Ligar pelo celular").assertDoesNotExist()
    }

    @Test
    fun semVinculoOuComVideoLigaDireto() {
        callFrom("caio")
        callFrom("bia", "Chamada de vídeo")
        assertEquals(listOf("caio" to false, "bia" to true), calls)
    }

    /** A agenda entrega o endereço de um número, e dele saem o nome, o número e o endereço do contato. */
    @Test
    fun leONumeroDoContatoEscolhido() {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        val resolver = instrumentation.targetContext.contentResolver
        var raw: Uri? = null
        try {
            fun data(type: String) = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, type)
            val created = resolver.applyBatch(
                ContactsContract.AUTHORITY,
                arrayListOf(
                    ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                        .withValue(RawContacts.ACCOUNT_TYPE, null).withValue(RawContacts.ACCOUNT_NAME, null).build(),
                    data(StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, "Bia da Praia").build(),
                    data(Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER, NUMBER).build(),
                ),
            )
            raw = created[0].uri
            val contact = readLinked(instrumentation.targetContext, created[2].uri!!)!!
            assertEquals("Bia da Praia", contact.name)
            assertEquals(listOf(NUMBER), contact.phones)
            assertEquals(ContactsContract.Contacts.CONTENT_ITEM_TYPE, resolver.getType(Uri.parse(contact.uri)))
        } finally {
            raw?.let { resolver.delete(it, null, null) }
            automation.dropShellPermissionIdentity()
        }
    }
}

@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.media

import br.com.kobbo.phup.data.PhoneContact
import br.com.kobbo.phup.data.SharedContact
import br.com.kobbo.phup.ui.IosPlatform
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import platform.Contacts.CNContact
import platform.Contacts.CNContactFormatter
import platform.Contacts.CNContactFormatterStyle
import platform.Contacts.CNContactPhoneNumbersKey
import platform.Contacts.CNContactProperty
import platform.Contacts.CNContactStore
import platform.Contacts.CNEntityType
import platform.Contacts.CNLabelPhoneNumberMobile
import platform.Contacts.CNLabeledValue
import platform.Contacts.CNMutableContact
import platform.Contacts.CNPhoneNumber
import platform.ContactsUI.CNContactPickerDelegateProtocol
import platform.ContactsUI.CNContactPickerViewController
import platform.ContactsUI.CNContactViewController
import platform.ContactsUI.CNContactViewControllerDelegateProtocol
import platform.Foundation.NSPredicate
import platform.UIKit.UIAction
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIBarButtonSystemItem
import platform.UIKit.UINavigationController
import platform.UIKit.navigationItem
import platform.darwin.NSObject

private val main = CoroutineScope(Dispatchers.Main)

private fun CNContact.fullName(): String = CNContactFormatter.stringFromContact(this, CNContactFormatterStyle.CNContactFormatterStyleFullName).orEmpty()

/**
 * Abre a agenda para a pessoa escolher um contato. O iPhone entrega só o escolhido, então o app não
 * precisa da permissão de ler a agenda.
 */
internal suspend fun chooseContact(): PhoneContact? {
    val contact = ask<CNContact?> { reply ->
        val delegate = object : NSObject(), CNContactPickerDelegateProtocol {
            override fun contactPicker(picker: CNContactPickerViewController, didSelectContact: CNContact) = reply.answer(didSelectContact)
            override fun contactPickerDidCancel(picker: CNContactPickerViewController) = reply.answer(null)
        }
        present(CNContactPickerViewController().also { it.delegate = delegate })
        delegate
    } ?: return null
    val numbers = contact.phoneNumbers.mapNotNull { ((it as? CNLabeledValue)?.value as? CNPhoneNumber)?.stringValue }
    val phones = SharedContact("", numbers).cleaned()?.phones.orEmpty()
    return contact.fullName().takeIf { it.isNotBlank() }?.let { PhoneContact(contact.identifier, it, phones) }
        ?: null.also { IosPlatform.toast("Não foi possível ler esse contato") }
}

/** A pessoa escolhe um número, e não o contato inteiro. */
internal suspend fun choosePhone(): SharedContact? {
    val chosen = ask<CNContactProperty?> { reply ->
        val delegate = object : NSObject(), CNContactPickerDelegateProtocol {
            override fun contactPicker(picker: CNContactPickerViewController, didSelectContactProperty: CNContactProperty) =
                reply.answer(didSelectContactProperty)

            override fun contactPickerDidCancel(picker: CNContactPickerViewController) = reply.answer(null)
        }
        val picker = CNContactPickerViewController()
        picker.displayedPropertyKeys = listOf(CNContactPhoneNumbersKey)
        picker.predicateForEnablingContact = NSPredicate.predicateWithFormat("phoneNumbers.@count > 0")
        picker.delegate = delegate
        present(picker)
        delegate
    } ?: return null
    val number = (chosen.value as? CNPhoneNumber)?.stringValue.orEmpty()
    return SharedContact(chosen.contact.fullName(), listOf(number)).cleaned()
        ?: null.also { IosPlatform.toast("Não foi possível ler esse contato") }
}

/** A tela do iPhone para um contato novo, já preenchida. Quem guarda é a pessoa. */
internal fun saveToPhoneBook(contact: SharedContact) = withPhoneBook { store ->
    val new = CNMutableContact()
    new.setGivenName(contact.name)
    new.setPhoneNumbers(contact.phones.map { CNLabeledValue(CNLabelPhoneNumberMobile, CNPhoneNumber(it)) })
    show(CNContactViewController.viewControllerForNewContact(new), store)
}

internal fun openInPhoneBook(phone: PhoneContact) = withPhoneBook { store ->
    val contact = store.unifiedContactWithIdentifier(phone.uri, listOf(CNContactViewController.descriptorForRequiredKeys()), null)
        ?: return@withPhoneBook IosPlatform.toast("Não foi possível abrir esse contato")
    val screen = CNContactViewController.viewControllerForContact(contact)
    // Esta tela, ao contrário da de contato novo, não traz um botão para sair.
    screen.navigationItem.leftBarButtonItem = UIBarButtonItem(
        UIBarButtonSystemItem.UIBarButtonSystemItemClose,
        UIAction.actionWithHandler { screen.dismissViewControllerAnimated(true, null) },
    )
    show(screen, store)
}

/** Mostrar ou guardar um contato, diferente de escolher um, pede a permissão da agenda. */
private fun withPhoneBook(block: (CNContactStore) -> Unit) {
    val store = CNContactStore()
    store.requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { granted, _ ->
        main.launch {
            if (granted) block(store) else IosPlatform.toast("Libere os contatos para o Phup nos Ajustes do iPhone", long = true)
        }
    }
}

/** O iPhone não segura quem recebe a resposta da tela. */
private var closer: NSObject? = null

private fun show(screen: CNContactViewController, store: CNContactStore) {
    val delegate = object : NSObject(), CNContactViewControllerDelegateProtocol {
        override fun contactViewController(viewController: CNContactViewController, didCompleteWithContact: CNContact?) =
            viewController.dismissViewControllerAnimated(true, null)
    }
    closer = delegate
    screen.contactStore = store
    screen.delegate = delegate
    present(UINavigationController(screen))
}

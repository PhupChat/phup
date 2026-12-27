import PhupApp
import XCTest

@testable import Phup

/// Duas contas de verdade em um servidor de teste: código do e-mail, cadastro, mensagem cifrada e resposta.
/// Precisa do servidor no ar, com PHUP_DEV_LOG_CODES; o workflow "iPhone" cuida disso.
@MainActor
final class ContaTests: XCTestCase {
    private let environment = ProcessInfo.processInfo.environment

    func testDuasPessoasConversam() async throws {
        guard let server = environment["PHUP_SERVIDOR"], let log = environment["PHUP_REGISTRO"] else {
            throw XCTSkip("sem servidor de teste")
        }
        let folder = NSTemporaryDirectory() + UUID().uuidString
        let anaPhone = PhupPhone(server: server, folder: nil)
        // Ana fica no lugar da conta do app, para ele abrir já com a conversa.
        let ana = try await enter(anaPhone, "ana", "Ana Souza", log)
        let betoPhone = PhupPhone(server: server, folder: folder)
        let beto = try await enter(betoPhone, "beto", "Beto Lima", log)

        let chat = try await ana.startChat(username: "beto")
        ana.send(chatId: chat, text: "Oi, Beto! Chegou aí? 👋", replyTo: nil, preview: false)
        try await wait("a mensagem não chegou") { self.texts(beto).contains("Oi, Beto! Chegou aí? 👋") }
        beto.send(chatId: chat, text: "Chegou! Estou no iPhone.", replyTo: nil, preview: false)
        try await wait("a resposta não chegou") { self.texts(ana).contains("Chegou! Estou no iPhone.") }

        try await call(ana: anaPhone, beto: betoPhone, chat: chat)

        // Fechar e abrir o app não pode perder a conversa nem as chaves.
        let again = PhupPhone(server: server, folder: folder)
        let reopened = try XCTUnwrap(repository(again))
        XCTAssertEqual(texts(reopened), ["Oi, Beto! Chegou aí? 👋", "Chegou! Estou no iPhone."])
    }

    /// Uma chamada de vídeo inteira, com som e imagem de verdade entre os dois. O simulador não tem câmera.
    private func call(ana: PhupPhone, beto: PhupPhone, chat: String) async throws {
        ana.calls.call(chatId: chat, video: true, camera: false)
        try await wait("a chamada não tocou") { self.phase(beto) == .incoming }
        beto.calls.answer(camera: false)
        try await wait("a chamada não conectou") { self.phase(ana) == .active && self.phase(beto) == .active }
        // O recado sobre a câmera só chega pela conexão direta entre os aparelhos.
        try await wait("os aparelhos não se falam") { self.state(ana)?.canVideo == true && self.state(beto)?.canVideo == true }
        beto.calls.hangUp()
        try await wait("a chamada não acabou") { self.phase(ana) != .active && self.phase(beto) != .active }
    }

    private func state(_ phone: PhupPhone) -> CallState? { phone.calls.state.value as? CallState }
    private func phase(_ phone: PhupPhone) -> Phase? { state(phone)?.phase }

    private func enter(_ phone: PhupPhone, _ username: String, _ name: String, _ log: String) async throws -> ChatRepository {
        let accounts = try XCTUnwrap(phone.accounts)
        let email = "\(username)@exemplo.com"
        try await accounts.requestCode(email: email)
        try await accounts.verify(email: email, code: try code(email, log))
        try await accounts.saveProfile(name: name, username: username)
        return try XCTUnwrap(repository(phone))
    }

    /// O servidor de teste escreve o código no registro em vez de mandar o e-mail.
    private func code(_ email: String, _ log: String) throws -> String {
        let text = try String(contentsOfFile: log, encoding: .utf8)
        let found = try XCTUnwrap(text.components(separatedBy: "código de login de \(email): ").last)
        return String(found.prefix(6))
    }

    private func repository(_ phone: PhupPhone) -> ChatRepository? {
        (phone.accounts?.state.value as? AccountStateReady)?.repository
    }

    /// As duas contas são novas: só existe esta conversa.
    private func texts(_ repository: ChatRepository) -> [String] {
        let chats = repository.chats.value as? [Chat] ?? []
        return chats.flatMap(\.messages).compactMap { ($0.content as? ContentText)?.text }
    }

    private func wait(_ problem: String, until done: () -> Bool) async throws {
        for _ in 0..<150 {
            if done() { return }
            try await Task.sleep(nanoseconds: 200_000_000)
        }
        XCTFail(problem)
    }
}

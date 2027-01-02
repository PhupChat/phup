import XCTest

/// A busca usada como uma pessoa usaria, no app com dados fictícios.
@MainActor
final class BuscaTests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() async throws {
        continueAfterFailure = false
        app.launchEnvironment["PHUP_SERVIDOR"] = ""
        app.launch()
    }

    func testEncontraUmaMensagemEmQualquerConversa() {
        write("agua", in: "Buscar pessoas e mensagens")
        XCTAssert(element("A água já voltou").waitForExistence(timeout: 10))
        XCTAssert(element("Faltou água aí também?").exists)
        photo("busca")
        element("A água já voltou").tap()

        element("Buscar nesta conversa").tap()
        write("agua", in: "Buscar nesta conversa")
        XCTAssert(element("1 de 2").waitForExistence(timeout: 10))
        element("Mensagem anterior").tap()
        XCTAssert(element("2 de 2").waitForExistence(timeout: 10))
        photo("busca-na-conversa")
        element("Fechar busca").tap()
        XCTAssert(element("Vizinhos do 402").waitForExistence(timeout: 10))
    }

    func testAbreUmaMensagemAntigaLongeDoFim() {
        write("vizinhos", in: "Buscar pessoas e mensagens")
        tapWhenVisible("Vizinhos do 402")
        let field = app.textViews.firstMatch
        XCTAssert(field.waitForExistence(timeout: 10))
        for number in 1...12 {
            field.tap()
            field.typeText("Recado \(number)")
            element("Enviar").tap()
        }
        XCTAssertFalse(element("Faltou água aí também?").exists)
        element("Voltar").tap()
        // Durante a troca de telas, o toque em limpar se perde e a busca nova se junta à antiga.
        waitUntilGone("Voltar")
        element("Limpar busca").tap()
        waitUntilGone("Limpar busca")
        write("faltou", in: "Buscar pessoas e mensagens")
        let found = element("Faltou água aí também?")
        XCTAssert(found.waitForExistence(timeout: 10), app.debugDescription)
        found.tap()
        // As respostas de faz de conta continuam chegando, e não podem levar a conversa de volta ao fim.
        XCTAssert(element("Buscar nesta conversa").waitForExistence(timeout: 10))
        sleep(3)
        XCTAssert(element("Faltou água aí também?").isHittable)
        photo("busca-mensagem-antiga")
    }

    private func element(_ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", label)).firstMatch
    }

    /// Enquanto a lista se filtra, a conversa ainda está no lugar antigo, atrás do teclado.
    private func tapWhenVisible(_ label: String) {
        let target = element(label)
        let visible = expectation(for: NSPredicate(format: "isHittable == true"), evaluatedWith: target)
        wait(for: [visible], timeout: 60)
        target.tap()
    }

    private func waitUntilGone(_ label: String) {
        let gone = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: element(label))
        wait(for: [gone], timeout: 20)
    }

    private func write(_ text: String, in label: String) {
        let kinds = [XCUIElement.ElementType.textField, .textView, .searchField].map(\.rawValue)
        let field = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@ AND elementType IN %@", label, kinds)).firstMatch
        XCTAssert(field.waitForExistence(timeout: 20), app.debugDescription)
        field.tap()
        field.typeText(text)
    }

    private func photo(_ name: String) {
        guard let folder = ProcessInfo.processInfo.environment["PHUP_FOTOS"] else { return }
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(folder)/iphone-\(name).png"))
    }
}

import XCTest

/// Um grupo criado pela tela, na conta que o teste das duas pessoas deixou no aparelho.
@MainActor
final class GrupoTests: XCTestCase {
    private let app = XCUIApplication()

    func testCriaUmGrupo() throws {
        guard let server = ProcessInfo.processInfo.environment["PHUP_SERVIDOR"] else { throw XCTSkip("sem servidor de teste") }
        continueAfterFailure = false
        app.launchEnvironment["PHUP_SERVIDOR"] = server
        app.launch()
        XCTAssert(element("Beto Lima").waitForExistence(timeout: 20), app.debugDescription)
        tapWhenVisible("Nova conversa")
        tapWhenVisible("Novo grupo")

        let name = field("Nome do grupo")
        XCTAssert(name.waitForExistence(timeout: 10), app.debugDescription)
        photo("novo-grupo")
        name.tap()
        name.typeText("Churrasco")
        tapWhenVisible("Beto Lima")
        tapWhenVisible("Criar grupo")

        // Criado o grupo, a conversa dele abre sozinha.
        XCTAssert(element("Chamada de voz").waitForExistence(timeout: 30), app.debugDescription)
        XCTAssert(element("Churrasco").waitForExistence(timeout: 10), app.debugDescription)
        photo("grupo-criado")
    }

    /// Fica aqui porque usa a mesma conta, a que o teste das duas pessoas deixou no aparelho.
    func testVeSobreOApp() throws {
        guard let server = ProcessInfo.processInfo.environment["PHUP_SERVIDOR"] else { throw XCTSkip("sem servidor de teste") }
        continueAfterFailure = false
        app.launchEnvironment["PHUP_SERVIDOR"] = server
        app.launch()
        XCTAssert(element("Nova conversa").waitForExistence(timeout: 20), app.debugDescription)
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Você")).firstMatch.tap()
        tapWhenVisible("Sobre o Phup")
        XCTAssert(element("Compilação").waitForExistence(timeout: 10), app.debugDescription)
        photo("sobre")
        app.swipeUp()
        tapWhenVisible("Códigos abertos")
        XCTAssert(element("Abseil").waitForExistence(timeout: 10), app.debugDescription)
        photo("codigos-abertos")
        tapWhenVisible("Abseil")
        XCTAssert(element("Página do projeto").waitForExistence(timeout: 10), app.debugDescription)
        XCTAssert(element("Apache License").waitForExistence(timeout: 10), app.debugDescription)
        photo("licenca")
    }

    private func element(_ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", label)).firstMatch
    }

    /// O nome do campo é um texto dentro dele, e não o rótulo do próprio campo.
    private func field(_ label: String) -> XCUIElement {
        app.textViews.containing(NSPredicate(format: "label == %@", label)).firstMatch
    }

    /// Durante a troca de telas o elemento já existe, mas o toque se perde.
    /// O simulador ocupado já levou 19 s em uma só leitura da tela: a espera precisa caber mais de uma.
    private func tapWhenVisible(_ label: String) {
        let target = element(label)
        let visible = expectation(for: NSPredicate(format: "exists == true AND isEnabled == true AND isHittable == true"), evaluatedWith: target)
        wait(for: [visible], timeout: 60)
        target.tap()
    }

    private func photo(_ name: String) {
        guard let folder = ProcessInfo.processInfo.environment["PHUP_FOTOS"] else { return }
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(folder)/iphone-\(name).png"))
    }
}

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
        XCTAssert(element("Churrasco").exists, app.debugDescription)
        photo("grupo-criado")
    }

    private func element(_ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", label)).firstMatch
    }

    private func field(_ label: String) -> XCUIElement {
        let kinds = [XCUIElement.ElementType.textField, .textView].map(\.rawValue)
        return app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@ AND elementType IN %@", label, kinds)).firstMatch
    }

    /// Durante a troca de telas o elemento já existe, mas o toque se perde.
    private func tapWhenVisible(_ label: String) {
        let target = element(label)
        let visible = expectation(for: NSPredicate(format: "exists == true AND isHittable == true"), evaluatedWith: target)
        wait(for: [visible], timeout: 20)
        target.tap()
    }

    private func photo(_ name: String) {
        guard let folder = ProcessInfo.processInfo.environment["PHUP_FOTOS"] else { return }
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(folder)/iphone-\(name).png"))
    }
}

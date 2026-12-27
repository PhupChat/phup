import XCTest

/// A tela da chamada, no app com dados fictícios. O som e a conexão de verdade ficam no teste das duas contas.
@MainActor
final class ChamadaTests: XCTestCase {
    private let app = XCUIApplication()

    func testAbreEEncerraUmaChamada() {
        continueAfterFailure = false
        app.launchEnvironment["PHUP_SERVIDOR"] = ""
        app.launch()
        let chat = element("Bia Nogueira")
        XCTAssert(chat.waitForExistence(timeout: 20), app.debugDescription)
        chat.tap()
        let call = element("Chamada de voz")
        XCTAssert(call.waitForExistence(timeout: 10), app.debugDescription)
        call.tap()
        XCTAssert(element("Viva-voz").waitForExistence(timeout: 10), app.debugDescription)
        if let folder = ProcessInfo.processInfo.environment["PHUP_FOTOS"] {
            try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(folder)/iphone-chamada.png"))
        }
        element("Encerrar").tap()
        XCTAssert(element("Chamada de voz").waitForExistence(timeout: 10))
    }

    private func element(_ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", label)).firstMatch
    }
}

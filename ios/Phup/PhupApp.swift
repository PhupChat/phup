import PhupApp
import SwiftUI

@main
struct PhupMain: App {
    @UIApplicationDelegateAdaptor(Entrada.self) private var entry

    var body: some Scene {
        WindowGroup {
            // As telas cuidam sozinhas do espaço do teclado e das barras.
            Screens(phone: entry.phone).ignoresSafeArea()
                .onOpenURL { entry.phone.follow(address: $0.absoluteString) }
        }
    }
}

/// Existe mesmo quando o iPhone abre o app sem tela, para buscar uma mensagem ou tocar uma chamada.
final class Entrada: NSObject, UIApplicationDelegate {
    let phone: PhupPhone

    override init() {
        IosCryptoKt.useCrypto(crypto: Criptografia())
        MotorKt.useCalls(calls: Chamadas())
        // Nos testes, outro servidor pode ser pedido ao abrir o app. Vazio, ele mostra dados fictícios.
        let server = ProcessInfo.processInfo.environment["PHUP_SERVIDOR"] ?? Bundle.main.object(forInfoDictionaryKey: "PhupServidor") as? String
        phone = PhupPhone(server: server, folder: nil)
        super.init()
    }

    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        application.registerForRemoteNotifications()
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        phone.push.registerDevice(token: token.map { String(format: "%02x", $0) }.joined())
    }

    func application(
        _ application: UIApplication, didReceiveRemoteNotification notice: [AnyHashable: Any],
        fetchCompletionHandler done: @escaping (UIBackgroundFetchResult) -> Void
    ) {
        phone.push.wake { done(.newData) }
    }
}

private struct Screens: UIViewControllerRepresentable {
    let phone: PhupPhone

    func makeUIViewController(context: Context) -> UIViewController {
        phone.screen()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

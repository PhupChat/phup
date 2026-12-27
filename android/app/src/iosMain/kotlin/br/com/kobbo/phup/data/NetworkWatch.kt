@file:OptIn(ExperimentalForeignApi::class)

package br.com.kobbo.phup.data

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableStateFlow
import platform.Network.nw_interface_type_cellular
import platform.Network.nw_interface_type_wifi
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_uses_interface_type
import platform.darwin.dispatch_get_main_queue

/**
 * Um número que muda quando o iPhone troca de rede ou volta a ter uma, para a conexão com o servidor
 * ser refeita na hora. Os outros detalhes que o sistema avisa não importam.
 */
internal fun watchNetwork(): MutableStateFlow<Long> {
    val network = MutableStateFlow(0L)
    var last: String? = null
    val monitor = nw_path_monitor_create()
    nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
    nw_path_monitor_set_update_handler(monitor) { path ->
        val now = when {
            nw_path_get_status(path) != nw_path_status_satisfied -> null
            nw_path_uses_interface_type(path, nw_interface_type_wifi) -> "wifi"
            nw_path_uses_interface_type(path, nw_interface_type_cellular) -> "celular"
            else -> "outra"
        }
        if (now != null && last != null && now != last) network.value++
        // Sem rede, fica marcado: a próxima que aparecer conta como nova.
        last = now ?: "nenhuma"
    }
    nw_path_monitor_start(monitor)
    return network
}

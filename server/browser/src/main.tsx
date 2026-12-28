import "@/lib/theme"
import "./index.css"

import { StrictMode } from "react"
import { createRoot } from "react-dom/client"

import { App } from "@/app"
import { onPhone } from "@/lib/device"
import { start } from "@/lib/store"

// O código lido pela câmera do celular, em vez do app, traria o segredo para o histórico daqui.
if (location.hash) history.replaceState(null, "", location.pathname)

if (!onPhone) start()

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>
)

/** "Chrome no Windows": o nome que aparece no celular, na lista de navegadores. */
export function browserName(): string {
  const agent = navigator.userAgent
  const browser = [
    ["Edg/", "Edge"],
    ["OPR/", "Opera"],
    ["Firefox/", "Firefox"],
    ["Chrome/", "Chrome"],
    ["Safari/", "Safari"],
  ].find(([mark]) => agent.includes(mark))?.[1]
  const system = [
    ["Windows", "Windows"],
    ["CrOS", "Chromebook"],
    ["Android", "Android"],
    ["iPhone", "iPhone"],
    ["iPad", "iPad"],
    ["Mac OS", "Mac"],
    ["Linux", "Linux"],
  ].find(([mark]) => agent.includes(mark))?.[1]
  return [browser ?? "Navegador", system && `no ${system}`].filter(Boolean).join(" ")
}

/** Esta página é para uma tela maior: em um celular, o lugar das conversas é o app. */
export const onPhone = /Android|iPhone/.test(navigator.userAgent)

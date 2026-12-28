const system = window.matchMedia("(prefers-color-scheme: dark)")
const apply = () => document.documentElement.classList.toggle("dark", system.matches)

system.addEventListener("change", apply)
apply()

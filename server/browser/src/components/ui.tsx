import type { ComponentProps } from "react"
import { useEffect, useState } from "react"

import type { Fields } from "@/lib/protocol"
import { files, useStore } from "@/lib/store"
import { cn } from "@/lib/utils"

export function Button({ className, quiet, ...props }: ComponentProps<"button"> & { quiet?: boolean }) {
  return (
    <button
      type="button"
      className={cn(
        "inline-flex h-10 shrink-0 items-center justify-center gap-2 rounded-full px-5 font-medium outline-none focus-visible:ring-3 focus-visible:ring-ring/50 disabled:opacity-50",
        quiet ? "text-primary hover:bg-accent" : "bg-primary text-primary-foreground hover:bg-primary/90",
        className
      )}
      {...props}
    />
  )
}

export function IconButton({ label, className, ...props }: ComponentProps<"button"> & { label: string }) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      className={cn(
        "inline-flex size-10 shrink-0 items-center justify-center rounded-full text-muted-foreground outline-none hover:bg-accent hover:text-accent-foreground focus-visible:ring-3 focus-visible:ring-ring/50 disabled:opacity-50 [&_svg]:size-5",
        className
      )}
      {...props}
    />
  )
}

/** O endereço de um arquivo do celular, ou `null` enquanto ele não chega. */
export function useFile(action: "photo" | "file", fields: Fields | null): string | null {
  const [url, setUrl] = useState<string | null>(null)
  const ready = useStore((state) => state.ready)
  const name = fields && JSON.stringify(fields)
  useEffect(() => {
    setUrl(null)
    if (!name) return
    let current = true
    files.url(action, JSON.parse(name)).then(
      (url) => current && setUrl(url),
      () => undefined
    )
    return () => {
      current = false
    }
    // Quando o celular volta, o que faltou é pedido de novo.
  }, [action, name, ready])
  return url
}

const TINTS = ["#1550c8", "#0f8a7e", "#a8420f", "#8a3ab0", "#b3245f", "#4b6b12"]
const sum = (text: string) => [...text].reduce((all, char) => all + char.codePointAt(0)!, 0)
const tintOf = (name: string) => TINTS[sum(name) % TINTS.length]

export function Avatar({ name, photo, tint, className }: { name: string; photo: string | null; tint?: string; className?: string }) {
  const url = useFile("photo", photo ? { text: photo } : null)
  return (
    <span
      aria-hidden
      className={cn("inline-flex size-12 shrink-0 items-center justify-center overflow-hidden rounded-full text-lg font-semibold text-white", className)}
      style={{ backgroundColor: tint ?? tintOf(name) }}
    >
      {url ? <img src={url} alt="" className="size-full object-cover" /> : [...name][0]?.toUpperCase()}
    </span>
  )
}

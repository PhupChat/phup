// O que fica guardado neste navegador: só a ligação com o celular. Nenhuma mensagem é guardada.

export type Saved = {
  id: string
  token: string
  /** Não pode ser lida, só usada. */
  key: CryptoKey
}

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open("phup", 1)
    request.onupgradeneeded = () => request.result.createObjectStore("ligacao")
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
  })
}

async function run<T>(mode: IDBTransactionMode, act: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await open()
  try {
    return await new Promise((resolve, reject) => {
      const change = db.transaction("ligacao", mode)
      const request = act(change.objectStore("ligacao"))
      change.oncomplete = () => resolve(request.result)
      change.onabort = () => reject(change.error)
    })
  } finally {
    db.close()
  }
}

export const load = () => run<Saved | undefined>("readonly", (store) => store.get("atual"))
export const save = (link: Saved) => run("readwrite", (store) => store.put(link, "atual"))
export const forget = () => run("readwrite", (store) => store.clear())

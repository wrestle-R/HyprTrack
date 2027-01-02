import type { ReportResult, Source } from "../../../connect/web/data.js"

type Saved = { id: string; data: ReportResult; at: number; connection: number }
export type Cache = Map<string, Saved>
const ttl = 7 * 86_400_000
const name = "paired-reports-v1"
type RecordFile = { key: CryptoKey; iv: Uint8Array<ArrayBuffer>; ciphertext: ArrayBuffer }

// Keep the key non-exportable and scoped to this webview. No interval pages,
// timeline entries, invitations or tokens are serialized.
export function serialize(cache: Cache) {
  function summary(source: Source) {
    return { days:source.days, labels:Array.from(source.labels) }
  }
  return JSON.stringify(Array.from(cache, ([key,{id,at,data}]) => [key, {id,at,
    phone:summary(data.phone), desktop:data.desktop && summary(data.desktop),
    comparison:data.comparison, reason:data.reason,
  }]))
}

export function restore(raw: string, now: number): Cache {
  const cache: Cache = new Map()
  for (const [key, item] of JSON.parse(raw)) {
    if (!Number.isSafeInteger(item.at) || now < item.at || now - item.at > ttl) continue
    const {id,at,phone,desktop,comparison,reason} = item
    const source = (s: Source) => ({days:s.days, labels:new Map(s.labels)})
    cache.set(key, {id,at,connection:-1,data:{phone:source(phone), desktop:desktop && source(desktop),
      comparison,reason,changed:true,next:new Map()}})
  }
  return cache
}

async function access(write?: RecordFile | null): Promise<RecordFile | undefined> {
  const db = await new Promise<IDBDatabase>((resolve,reject) => {
    const request = indexedDB.open(name, 1)
    request.onupgradeneeded = () => request.result.createObjectStore("reports")
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
  })
  try {
    return await new Promise<RecordFile | undefined>((resolve,reject) => {
      const tx = db.transaction("reports", write === undefined ? "readonly" : "readwrite")
      const store = tx.objectStore("reports")
      const request = write === undefined ? store.get(1) : write ? store.put(write, 1) : store.clear()
      tx.oncomplete = () => resolve(write === undefined ? request.result : undefined)
      tx.onabort = () => reject(tx.error)
    })
  } finally { db.close() }
}

let queue = Promise.resolve()
const supported = () => "isTauri" in window && window.isTauri === true && !!window.indexedDB && !!crypto.subtle
export async function readSnapshots(): Promise<Cache> {
  try {
    if (!supported()) return new Map()
    await queue
    const file = await access()
    if (file) {
      const bytes = await crypto.subtle.decrypt({name:"AES-GCM",iv:file.iv},file.key,file.ciphertext)
      return restore(new TextDecoder().decode(bytes), Date.now())
    }
  } catch { /* Storage can be blocked. Live reports still work. */ }
  return new Map()
}

export function saveSnapshots(cache: Cache) {
  queue = queue.then(async () => {
    if (!supported()) return
    if (!cache.size) { await access(null); return }
    const key = await crypto.subtle.generateKey({name:"AES-GCM",length:256}, false, ["encrypt","decrypt"])
    const iv = crypto.getRandomValues(new Uint8Array(12))
    const bytes = new TextEncoder().encode(serialize(cache))
    const ciphertext = await crypto.subtle.encrypt({name:"AES-GCM",iv}, key, bytes)
    await access({key,iv,ciphertext})
  }).catch(async () => {
    try { await access(null) } catch { /* The webview may disable IndexedDB. */ }
  })
}

export function keepPaired(cache: Cache, ids: Set<string>, now: number) {
  for (const [key,entry] of cache) {
    if (!ids.has(entry.id) || now < entry.at || now - entry.at > ttl) cache.delete(key)
  }
}

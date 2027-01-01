import { invoke } from "@tauri-apps/api/core"

// The ID only correlates cancellations. Some WebKit contexts expose
// getRandomValues but not randomUUID. Authentication stays in Rust.
export async function connectRequest<T>(
  command: "connect_read" | "connect_manage", payload: object, signal?: AbortSignal,
): Promise<T> {
  signal?.throwIfAborted()
  const requestId = Array.from(crypto.getRandomValues(new Uint8Array(16)),
    value => value.toString(16).padStart(2, "0")).join("")
  const cancel = () => { void invoke("connect_cancel", { requestId }).catch(() => {}) }
  signal?.addEventListener("abort", cancel, { once: true })
  try {
    const response = await invoke<T>(command, { payload, requestId })
    signal?.throwIfAborted()
    return response
  } finally {
    signal?.removeEventListener("abort", cancel)
  }
}

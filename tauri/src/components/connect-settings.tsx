import { useEffect, useRef, useState } from "react"
import { HugeiconsIcon } from "@hugeicons/react"
import {
  CheckmarkCircle02Icon, Delete02Icon, Edit02Icon, InternetIcon, Key01Icon, QrCodeScanIcon,
  Shield01Icon, SmartPhone01Icon, Unlink02Icon, Wifi01Icon, WifiOff01Icon,
} from "@hugeicons/core-free-icons"
import { useDevices, type Invite, type Mode, type Phone } from "./use-devices"
import "./connect-settings.css"

const methods = {
  local: ["Local network", Wifi01Icon, "Shared Wi-Fi, hotspot or system Tailscale."],
  direct: ["Direct internet", InternetIcon, "Use Wi-Fi first, then an encrypted online connection. Cloudflare can see IP addresses and connection times."],
  tailscale: ["Tailscale", Key01Icon, "Use Wi-Fi first, then your private Tailscale network. Sign in on both devices."],
  off: ["Off", WifiOff01Icon, "Stop sharing with every phone. Keep saved pairings."],
} as const

type Edit = { kind: "rename" | "revoke"; id: string; name: string }
type Change = ReturnType<typeof useDevices>["change"]

function DeviceDialog({ edit, dismiss, change }: { edit: Edit; dismiss: () => void; change: Change }) {
  const dialog = useRef<HTMLDialogElement>(null)
  const input = useRef<HTMLInputElement>(null)
  const rename = edit.kind === "rename"
  const [name, setName] = useState(edit.name)
  const valid = name.trim() && new TextEncoder().encode(name.trim()).length <= 96 && !name.includes("://")
  useEffect(() => {
    const node = dialog.current!
    node.showModal()
    input.current?.select()
    return () => node.close()
  }, [])
  return <dialog className="device-dialog" ref={dialog} aria-labelledby="manage-title"
    onCancel={e => { e.preventDefault(); dismiss() }}>
    <form onSubmit={e => {
      e.preventDefault()
      if (rename && !valid) return
      dismiss()
      void change(rename ? { op: "rename", id: edit.id, name: name.trim() } : { op: "revoke", id: edit.id })
    }}>
      <h2 id="manage-title">{rename ? "Rename phone" : edit.id === "*" ? "Revoke all phones?" : "Revoke access?"}</h2>
      {rename ? <label>Phone name
        <input ref={input} className="input" required autoComplete="off" maxLength={96}
          value={name} onChange={e => setName(e.currentTarget.value)} />
        {!valid && <small>Enter a short name without links.</small>}
      </label> : <p><bdi>{edit.name}</bdi> will need a new code to pair again. Offline reports stay in memory until you quit or revoke access.</p>}
      <div className="device-actions">
        <button className="button secondary" type="button" onClick={dismiss}>Cancel</button>
        <button className={"button " + (rename ? "primary" : "device-danger")} type="submit"
          disabled={rename && !valid}>{rename ? "Save name" : "Revoke access"}</button>
      </div>
    </form>
  </dialog>
}

function PairCode({ invite, mode, name, expired, cancel, busy }: {
  invite: Invite; mode: Mode; name: string; expired: () => void; cancel: () => void; busy: boolean
}) {
  const [copy, setCopy] = useState<"ready" | "done" | "manual">("ready")
  const timeLeft = () => Math.max(0, Math.ceil(invite.expires - Date.now() / 1000))
  const [remaining, setRemaining] = useState(timeLeft)
  const title = useRef<HTMLHeadingElement>(null)
  useEffect(() => {
    title.current?.focus()
    const tick = () => {
      const seconds = Math.max(0, Math.ceil(invite.expires - Date.now() / 1000))
      if (!seconds) expired()
      else setRemaining(seconds)
    }
    tick()
    const timer = window.setInterval(tick, 1000)
    return () => window.clearInterval(timer)
  }, [invite, expired])

  return <div className="pair-code">
    <img src={invite.image} alt="One-time pairing code for HyprTrack on Android" />
    <div>
      <h3 tabIndex={-1} ref={title}>Pair with HyprTrack on Android</h3>
      <p>Open <strong>Settings → Connected devices</strong> on your phone and scan the QR or paste a one-time code.</p>
      <p>Check that the computer is <strong><bdi>{name}</bdi></strong>, then approve your phone here.</p>
      <div className="pair-expiry">
        <span>{methods[mode][0]}</span>
        <span role="timer">Expires in {Math.floor(remaining / 60)}:{String(remaining % 60).padStart(2, "0")}</span>
      </div>
      {invite.code && <button type="button" className="button primary" disabled={busy} onClick={async () => {
        try {
          await navigator.clipboard.writeText(invite.code!)
          setCopy("done")
        } catch { setCopy("manual") }
      }}>{copy === "done" ? "Code copied" : "Copy pairing code"}</button>}{" "}
      <button type="button" className="button secondary" disabled={busy} onClick={cancel}>Cancel pairing</button>
      {copy === "manual" && <input aria-label="One-time pairing code" readOnly value={invite.code}
        onFocus={event => event.target.select()} autoFocus />}
      {copy !== "ready" && <p role="status">Transfer privately. Anyone with this code can request pairing.</p>}
    </div>
  </div>
}

function PhoneRow({ phone, off, change, edit, view, busy }: {
  phone: Phone; off: boolean; change: Change; edit: (value: Edit) => void; view: () => void; busy: boolean
}) {
  const { id, name, route, paused } = phone
  const online = !off && phone.online && !paused
  const status = off ? "Sharing off" : paused ? "Disconnected" : online
    ? ["Online", route && methods[route]?.[0], phone.latency > 0 && phone.latency + " ms"].filter(Boolean).join(" · ")
    : "Offline. Open HyprTrack on this phone to reconnect."
  return <article className="paired-phone" aria-label={name}>
    <div className="phone-identity">
      <HugeiconsIcon icon={SmartPhone01Icon} size={24} aria-hidden />
      <div>
        <h3><bdi>{name}</bdi></h3>
        <p className={online ? "phone-online" : ""}>{status}</p>
        {!online && phone.lastConnected > 0 && <p>Last connected {new Date(phone.lastConnected).toLocaleString()}</p>}
      </div>
    </div>
    <div className="device-actions">
      {online && <button type="button" disabled={busy} className="button primary" onClick={view}>View report</button>}
      {!off && <button type="button" className="button secondary" disabled={busy}
        onClick={() => void change({ op: paused ? "reconnect" : "disconnect", id })}>
        {paused ? "Reconnect" : "Disconnect"}
      </button>}
      <button type="button" className="button icon-button" aria-label={"Rename " + name} title="Rename" disabled={busy}
        onClick={() => edit({ kind: "rename", id, name })}><HugeiconsIcon icon={Edit02Icon} size={17} aria-hidden /></button>
      <button type="button" className="button icon-button" aria-label={"Revoke access for " + name} title="Revoke access" disabled={busy}
        onClick={() => edit({ kind: "revoke", id, name })}><HugeiconsIcon icon={Delete02Icon} size={17} aria-hidden /></button>
    </div>
  </article>
}

export function ConnectSettings({ onViewPhone }: { onViewPhone: (id: string) => void }) {
  const { state, invite, busy, error, notice, expired, change, retry } = useDevices()
  const [edit, setEdit] = useState<Edit>()
  const pair = useRef<HTMLButtonElement>(null)
  const confirm = useRef<HTMLHeadingElement>(null)
  const pending = state?.pending[0]
  const identities = state?.devices.map(p => p.id).join(",")
  const restore = useRef(false)
  useEffect(() => { setEdit(undefined) }, [identities])
  useEffect(() => {
    if (pending) {
      setEdit(undefined)
      confirm.current?.focus()
      restore.current = true
    } else if (invite) restore.current = true
    else if (!busy && restore.current && pair.current) {
      restore.current = false
      pair.current.focus({ preventScroll: true })
    }
  }, [pending?.id, invite, busy])

  if (!state) return <section className="settings-section">
    <h2>Connected devices</h2>
    {error ? <><p role="alert">{error}</p><button type="button" className="button secondary" onClick={retry}>Retry</button></>
      : <p role="status">Checking devices…</p>}
  </section>

  const { devices, mode, login, loginError, needsSignIn } = state
  const off = mode === "off"
  const first = off && !devices.length
  const canUse = (key: Mode) => (key !== "direct" || state.direct) && (key !== "tailscale" || state.mesh)
  const canIssue = first || (!off && canUse(mode) && !needsSignIn && devices.length < 16)
  const instructions = first ? "Pairing turns on local sharing. Use Wi-Fi, a hotspot or your existing Tailscale network."
    : off ? "Choose a connection below to resume sharing with your paired phones."
    : needsSignIn ? "Switch to Local network to use your system connection."
    : devices.length >= 16 ? "Remove a phone to pair another."
    : "Choose the same network mode on both devices."

  return <div className="phone-settings">
    <section className="settings-section" aria-label="Connected devices">
      <div className="pair-heading">
        <div><h2>Connected devices</h2>{!invite && !pending && <p>{instructions}</p>}</div>
        {!invite && !pending && canIssue && <button type="button" className="button primary" ref={pair} disabled={busy}
          onClick={() => void change({ op: "invite" })}>
          <HugeiconsIcon icon={QrCodeScanIcon} size={18} aria-hidden />{busy && first ? "Starting…" : "Pair a phone"}
        </button>}
      </div>
      {error && <p role="alert" className="connection-error">{error}</p>}
      {notice && <p role="status">{notice}</p>}
      {pending ? <div className="confirm-phone">
        <HugeiconsIcon icon={SmartPhone01Icon} size={32} aria-hidden />
        <div>
          <h3 tabIndex={-1} ref={confirm}>Pair <bdi>{pending.name}</bdi>?</h3>
          <p>Confirm only if you just paired this phone. Both devices will be able to read each other’s reports.</p>
          <p>Device ID {pending.id.slice(0, 12)}</p>
          <div className="device-actions">
            <button type="button" className="button primary" disabled={busy}
              onClick={() => void change({ op: "accept", id: pending.id })}>
              <HugeiconsIcon icon={CheckmarkCircle02Icon} size={18} aria-hidden />Confirm phone</button>
            <button type="button" className="button secondary" disabled={busy}
              onClick={() => void change({ op: "reject", id: pending.id })}>Reject</button>
          </div>
        </div>
      </div> : invite && <PairCode invite={invite} mode={mode} name={state.name} busy={busy}
        cancel={() => void change({ op: "cancelPair" })} expired={expired} />}
      {devices.map(phone => <PhoneRow key={phone.id} phone={phone} off={off} change={change} edit={setEdit}
        busy={busy} view={() => onViewPhone(phone.id)} />)}
      {devices.length > 1 && <div className="device-actions">
        {!off && <button type="button" className="button secondary" disabled={busy || devices.every(d => d.paused)}
          onClick={() => void change({ op: "disconnect", id: "*" })}>
          <HugeiconsIcon icon={Unlink02Icon} size={16} aria-hidden />Disconnect all</button>}
        <button type="button" className="button secondary" disabled={busy}
          onClick={() => setEdit({ kind: "revoke", id: "*", name: "All paired phones" })}>Revoke all</button>
      </div>}
      <div className="phone-privacy">
        <HugeiconsIcon icon={Shield01Icon} size={18} aria-hidden />
        <p>Offline reports stay in memory until you quit or revoke access. Paired phones can read reports while this computer is awake, even when locked or the window is closed.</p>
      </div>
    </section>
    <section className="settings-section">
      <h2 id="connection-heading">Connection</h2>
      <fieldset className="connection-modes" aria-labelledby="connection-heading" disabled={busy}>
        {(["local", "direct", "off"] as const).map(key => {
          const [title, icon, description] = methods[key]
          return <label key={key} className={mode === key ? "chosen" : ""}>
            <HugeiconsIcon icon={icon} size={21} aria-hidden />
            <span><strong>{title}</strong>
              <span>{canUse(key) ? description : "Unavailable in this build."}</span>
            </span>
            <input name="connection" type="radio" value={key} disabled={!canUse(key)} checked={mode === key}
              onChange={() => void change({ op: "mode", mode: key })} />
          </label>
        })}
      </fieldset>
      <label className="toggle-row settings-toggle-row">
        <span><strong id="sharing-login">Start sharing at login</strong>
          <span className="setting-detail">{loginError ? "Check your system’s startup settings."
            : "Reconnect without opening the dashboard. Sharing stays off when you select Off."}</span>
        </span>
        <span className="switch">
          <input type="checkbox" aria-labelledby="sharing-login" checked={login}
            disabled={busy || loginError || (off && !login)} onChange={event => void change({ op: "login", enabled: event.currentTarget.checked })} />
          <span />
        </span>
      </label>
    </section>
    {edit && <DeviceDialog edit={edit} change={change} dismiss={() => setEdit(undefined)} />}
  </div>
}

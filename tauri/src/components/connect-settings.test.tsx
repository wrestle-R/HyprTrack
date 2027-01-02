import { act, fireEvent, render, screen, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { ConnectSettings } from "./connect-settings"
import type { Mode, Phone } from "./use-devices"

const invoke = vi.hoisted(() => vi.fn())
vi.mock("@tauri-apps/api/core", () => ({ invoke }))

const button = (name: string) => screen.getByRole("button", { name })
const pixel = { id: "handset", name: "Pixel", online: true, paused: false, route: "local",
  latency: 8, lastConnected: Date.now() } satisfies Phone

function setup(mode: Mode = "off", devices: Phone[] = []) {
  const view = vi.fn()
  const change = vi.fn()
  const state = { mode, devices, revision: mode === "off" ? 0 : 1, name: "Workstation", mesh: true,
    direct: true, login: false, loginError: false, needsSignIn: false, pending: [] as Phone[] }
  let watch: undefined | ((s: typeof state) => void)
  const event = (update: Partial<typeof state>) => {
    Object.assign(state, update)
    state.revision++
    watch?.({ ...state })
    watch = undefined
  }
  invoke.mockReset().mockImplementation(async (command, args) => {
    if (command === "connect_cancel") { watch = undefined; return }
    if (command !== "connect_manage") throw Error("Unexpected native action")
    const cmd = args.payload
    if (cmd.op === "status") {
      if (cmd.revision && cmd.revision === state.revision) return new Promise(resolve => { watch = resolve })
      return { ...state }
    }
    change(cmd)
    if (cmd.op === "mode") event({mode:cmd.mode})
    if (cmd.op === "invite") return { code:"HT1.Zml4dHVyZQ", image:"data:image/png;base64,iVBORw0KGgo=", expires:Date.now()/1000+110 }
    if (cmd.op === "accept") event({pending:[], devices:[pixel]})
    if (cmd.op === "rename") event({devices:[{ ...pixel, name:cmd.name }]})
    if (cmd.op === "revoke") event({devices:[]})
    if (cmd.op === "login") event({login:cmd.enabled})
    return {}
  })
  const { unmount } = render(<ConnectSettings onViewPhone={view} />)
  return { view, change, event, state, unmount }
}

afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })

it("opens Devices on webviews without randomUUID and assigns a fresh ID to each request", async () => {
  vi.stubGlobal("crypto", { getRandomValues: crypto.getRandomValues.bind(crypto) })
  setup()
  fireEvent.click(await screen.findByRole("button", {name:"Pair a phone"}))
  await screen.findByRole("img")
  const ids = invoke.mock.calls.filter(([name]) => name === "connect_manage")
    .map(([, args]) => args.requestId)
  expect(ids.length).toBeGreaterThanOrEqual(3)
  expect(new Set(ids).size).toEqual(ids.length)
  expect(ids.every(id => id.length > 0 && id.length <= 128)).toBe(true)
})

it("uses local sharing on the first explicit click, confirms the incoming phone and opens its report", async () => {
  const user = userEvent.setup()
  const { change, view, event } = setup()
  await screen.findByText("Local network")
  expect(change).not.toHaveBeenCalled()
  await user.click(button("Pair a phone"))
  expect(change.mock.calls.map(([cmd]) => cmd)).toEqual([{op:"mode",mode:"local"},{op:"invite"}])
  expect(await screen.findByRole("img")).toHaveAttribute("src",expect.stringMatching(/^data:image\/png/))
  expect(screen.getByRole("timer")).toHaveTextContent("Expires in")
  await act(async () => event({ pending:[pixel] }))
  expect(screen.queryByRole("img")).toBeNull()
  expect(screen.getByRole("heading",{name:/Pair Pixel/})).toHaveFocus()
  expect(screen.queryByText("View report")).toBeNull()
  await user.click(button("Confirm phone"))
  expect(change).toHaveBeenLastCalledWith({ op:"accept",id:"handset" })
  expect(await screen.findByText(/Online .*8 ms/)).toBeVisible()
  await user.click(button("View report"))
  expect(view).toHaveBeenCalledWith("handset")
  await user.click(screen.getByRole("checkbox",{ name:"Start sharing at login" }))
  expect(change).toHaveBeenLastCalledWith({op:"login",enabled:true})
})

it("cancels a visible QR on leaving the page and aborts the status listener", async () => {
  const {change,unmount} = setup("local")
  await screen.findByText("Pair a phone")
  fireEvent.click(button("Pair a phone"))
  await screen.findByRole("img")
  unmount()
  expect(change).toHaveBeenLastCalledWith({op:"cancelPair"})
  expect(invoke.mock.calls.some(([cmd]) => cmd === "connect_cancel")).toBe(true)
})

it("restores keyboard focus to pairing after an explicit cancellation", async () => {
  const user = userEvent.setup()
  const {change} = setup("local")
  await user.click(await screen.findByRole("button",{name:"Pair a phone"}))
  await user.click(button("Cancel pairing"))
  expect(change).toHaveBeenLastCalledWith({ op:"cancelPair" })
  expect(screen.queryByRole("img")).toBeNull()
  expect(button("Pair a phone")).toHaveFocus()
})

it("never re-enables a disabled list of existing phones while adding a device", async () => {
  const {change} = setup("off",[pixel])
  await screen.findByText("Sharing off")
  expect(screen.queryByText("Pair a phone")).toBeNull()
  expect(screen.queryByText("View report")).toBeNull()
  expect(change).not.toHaveBeenCalled()
})

it("allows renaming and requires a separate confirmation before revoking", async ({ onTestFinished }) => {
  const proto = HTMLDialogElement.prototype
  for (const method of ["showModal", "close"] as const) {
    if (typeof proto[method] === "function") continue
    Object.defineProperty(proto, method, { configurable: true, value(this: HTMLDialogElement) {
      this.open = method === "showModal"
    } })
    onTestFinished(() => { Reflect.deleteProperty(proto, method) })
  }
  const user = userEvent.setup()
  const {change} = setup("local",[pixel])
  await user.click(await screen.findByRole("button", {name:"Rename Pixel"}))
  const input = screen.getByRole("textbox")
  await user.clear(input)
  await user.type(input, "  Work  ")
  await user.click(button("Save name"))
  expect(change).toHaveBeenLastCalledWith({op:"rename",id:"handset",name:"Work"})
  await user.click(button("Revoke access for Work"))
  await user.click(button("Cancel"))
  expect(change).toHaveBeenCalledTimes(1)
  await user.click(button("Revoke access for Work"))
  await user.click(within(screen.getByRole("dialog")).getByRole("button",{name:"Revoke access"}))
  expect(change).toHaveBeenLastCalledWith({op:"revoke",id:"handset"})
  expect(screen.queryByRole("article")).toBeNull()
})

it("offers only system LAN and Direct, and copies the one-time code on request", async () => {
  const user = userEvent.setup()
  setup("local")
  await user.click(await screen.findByText("Pair a phone"))
  expect(screen.getAllByRole("radio")).toHaveLength(3)
  expect(screen.queryByRole("radio", {name:/^Tailscale/})).toBeNull()
  await user.click(button("Copy pairing code"))
  expect(await navigator.clipboard.readText()).toBe("HT1.Zml4dHVyZQ")
  await user.click(button("Cancel pairing"))
  expect(screen.queryByText("Code copied")).toBeNull()
})

it("shows a useful failure without silently choosing another route", async () => {
  const { change } = setup("local")
  await screen.findByText("Pair a phone")
  change.mockImplementationOnce(() => { throw "Unlock your system keyring." })
  fireEvent.click(screen.getByRole("radio",{name:/Direct internet/}))
  expect(await screen.findByRole("alert")).toHaveTextContent("Unlock your system keyring.")
  expect(change).toHaveBeenCalledTimes(1)
  expect(screen.getByRole("radio",{name:/Local network/})).toBeChecked()
})

import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { expect, it, vi } from "vitest"
import { cloneDefaultKeybindings } from "../lib/keybindings"
import { KeybindingsPage } from "./keybindings-page"

const button = (name: string) => screen.getByRole("button", { name })
const recorder = () => screen.getByRole("button", { name: /^Open Overview, / })

it("cancels capture on bare Escape or Tab and allows a modified Escape", async () => {
  const user = userEvent.setup()
  const save = vi.fn()
  const bindings = cloneDefaultKeybindings()
  bindings[1].shortcut = ""
  render(<KeybindingsPage bindings={bindings} onSave={save} />)
  await user.click(recorder())
  expect(button("Save keybindings")).toBeDisabled()
  await user.keyboard("{Control>}")
  expect(screen.queryByRole("alert")).toBeNull()
  await user.keyboard("{/Control}x")
  expect(recorder()).toHaveAccessibleDescription(/Ctrl or Alt/)
  await user.keyboard("{Escape}")
  expect(recorder()).toHaveFocus()
  expect(recorder()).toHaveTextContent("Ctrl+Alt+1")
  expect(screen.queryByRole("alert")).toBeNull()
  await user.keyboard("{Enter}{Tab}")
  expect(button("Clear Open Overview")).toHaveFocus()
  expect(button("Save keybindings")).toBeEnabled()
  await user.click(recorder())
  await user.keyboard("{Control>}{Escape}{/Control}")
  await user.click(button("Save keybindings"))
  expect(save).toHaveBeenCalledWith([{ ...bindings[0], shortcut: "Ctrl+Escape" }, ...bindings.slice(1)])
})

it("identifies both sides of a conflict without stealing the other shortcut", async () => {
  const user = userEvent.setup()
  const save = vi.fn()
  const bindings = cloneDefaultKeybindings()
  render(<KeybindingsPage bindings={bindings} onSave={save} />)
  await user.click(recorder())
  await user.keyboard("{Control>}{Alt>}2{/Alt}{/Control}")
  expect(recorder()).toHaveAccessibleDescription(/Open Applications/)
  expect(screen.getByRole("button", { name: /Open Applications.*Ctrl/ })).toHaveAccessibleDescription(/Open Overview/)
  await user.click(button("Save keybindings"))
  expect(save).not.toHaveBeenCalled()
  await user.click(button("Clear Open Overview"))
  expect(recorder()).toHaveTextContent("Unassigned")
  await user.click(button("Save keybindings"))
  expect(save).toHaveBeenCalledWith([{ ...bindings[0], shortcut: "" }, ...bindings.slice(1)])
  await user.click(recorder())
  await user.keyboard("z")
  await user.click(button("Restore defaults"))
  expect(screen.queryByRole("alert")).toBeNull()
  expect(save).toHaveBeenCalledTimes(1)
  await user.click(button("Save keybindings"))
  expect(save).toHaveBeenLastCalledWith(bindings)
})

it("stops listening when a binding is cleared during capture", async () => {
  const user = userEvent.setup()
  const save = vi.fn()
  render(<KeybindingsPage bindings={cloneDefaultKeybindings()} onSave={save} />)
  await user.click(recorder())
  await user.click(button("Clear Open Overview"))
  await user.keyboard("{Alt>}4{/Alt}")
  expect(recorder()).toHaveTextContent("Unassigned")
  expect(button("Save keybindings")).toBeEnabled()
})

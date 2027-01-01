import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { expect, it, vi } from "vitest"
import { cloneDefaultMappingRules } from "../lib/mappings"
import { MappingsPage } from "./mappings-page"

const button = (name: string) => screen.getByRole("button", { name })
const first = (name: string) => screen.getAllByRole("textbox", { name })[0]

it("focuses a neutral mapping on keyboard add and validates only edited fields on blur", async () => {
  const user = userEvent.setup()
  const save = vi.fn()
  render(<MappingsPage rules={[]} onSave={save} />)
  button("Add mapping").focus()
  await user.keyboard("{Enter}")
  const match = first("Match text")
  const label = first("Display label")
  expect(match).toHaveFocus()
  expect(match).toHaveAccessibleDescription("Text in the original title")
  expect(label).toHaveAccessibleDescription("Name shown in reports")
  await user.tab()
  expect(label).toHaveFocus()
  expect(screen.queryByText(/required/)).toBeNull()
  await user.keyboard(" ")
  expect(screen.queryByText(/required/)).toBeNull()
  await user.tab()
  expect(label).toHaveAccessibleDescription("Display label is required.")
  expect(match).not.toHaveAttribute("aria-invalid", "true")
  await user.click(button("Save mappings"))
  expect(save).not.toHaveBeenCalled()
  expect(match).toHaveFocus()
  expect(match).toHaveAccessibleDescription("Match text is required.")
  await user.keyboard("editor")
  expect(match).not.toHaveAccessibleDescription()
  await user.click(button("Save mappings"))
  expect(label).toHaveFocus()
  expect(save).not.toHaveBeenCalled()
  await user.clear(label)
  await user.type(label, "Work")
  expect(screen.queryByText(/required/)).toBeNull()
  await user.click(button("Save mappings"))
  expect(save).toHaveBeenCalledWith([expect.objectContaining({ matchText: "editor", displayLabel: "Work" })])
})

it("points to the new duplicate before a built-in rule, then saves custom rules first", async () => {
  const user = userEvent.setup()
  const save = vi.fn()
  const builtin = cloneDefaultMappingRules()[0]
  const custom = { ...builtin, id: "notes", matchText: "notes", displayLabel: "Notes", isDefault: false }
  render(<MappingsPage rules={[builtin, custom]} onSave={save} />)
  await user.click(button("Add mapping"))
  const match = first("Match text")
  await user.type(match, " GitHub ")
  await user.tab()
  expect(match).toHaveAccessibleDescription(/unique/)
  await user.type(first("Display label"), "Code")
  await user.click(button("Save mappings"))
  expect(match).toHaveFocus()
  expect(save).not.toHaveBeenCalled()
  await user.clear(match)
  await user.type(match, "project")
  expect(screen.queryByText(/unique/)).toBeNull()
  await user.click(screen.getByRole("checkbox", { name: "Enable Code" }))
  await user.click(button("Save mappings"))
  expect(save).toHaveBeenCalledWith([
    expect.objectContaining({ matchText: "project", enabled: false }), custom, builtin,
  ])
})

it("resets prior errors on another add or restore and only persists defaults on save", async () => {
  const user = userEvent.setup()
  const save = vi.fn()
  render(<MappingsPage rules={[]} onSave={save} />)
  await user.click(button("Add mapping"))
  await user.click(button("Save mappings"))
  await user.click(button("Add mapping"))
  expect(first("Match text")).toHaveFocus()
  expect(first("Match text")).not.toHaveAttribute("aria-invalid", "true")
  await user.click(button("Restore defaults"))
  expect(save).not.toHaveBeenCalled()
  expect(screen.queryByText(/required/)).toBeNull()
  await user.click(button("Save mappings"))
  expect(save).toHaveBeenCalledWith(cloneDefaultMappingRules())
})

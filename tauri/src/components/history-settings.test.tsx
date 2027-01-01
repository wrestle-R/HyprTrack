import { render, screen, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { invoke } from "@tauri-apps/api/core"
import { HistorySettings } from "./history-settings"

vi.mock("@tauri-apps/api/core", () => ({ invoke: vi.fn() }))

const mockedInvoke = vi.mocked(invoke)

beforeEach(() => {
  mockedInvoke.mockReset()
})

function radioFor(label: RegExp) {
  return screen.getByRole("radio", { name: label })
}

describe("HistorySettings", () => {
  it("retries loading after a failed read or invalid policy and renders the radio controls", async () => {
    const user = userEvent.setup()
    mockedInvoke
      .mockRejectedValueOnce(new Error("read failed"))
      .mockResolvedValueOnce("unexpected" as never)
      .mockResolvedValueOnce("summarize")

    render(<HistorySettings />)

    expect(screen.getByText("Loading history settings…")).toBeInTheDocument()
    await screen.findByText("Could not read your storage setting.")
    expect(screen.queryByRole("group", { name: "History storage" })).not.toBeInTheDocument()

    await user.click(screen.getByRole("button", { name: "Retry" }))
    await screen.findByText("Could not read your storage setting.")
    expect(screen.queryByRole("group", { name: "History storage" })).not.toBeInTheDocument()

    await user.click(screen.getByRole("button", { name: "Retry" }))

    const smart = await screen.findByRole("radio", { name: /smart storage/i })
    const forever = radioFor(/keep everything/i)
    const privacy = radioFor(/privacy mode/i)

    expect(smart).toBeChecked()
    expect(smart).toHaveAccessibleName(/next cleanup.*permanently/i)
    expect(forever).toHaveAccessibleName(/cannot restore/i)
    expect(forever).not.toBeChecked()
    expect(privacy).not.toBeChecked()
    expect(within(smart.closest("label")!).getByText("Current")).toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Save changes" })).not.toBeInTheDocument()
    expect(screen.getByRole("status")).toHaveTextContent("")
    expect(mockedInvoke).toHaveBeenCalledTimes(3)
    expect(mockedInvoke).toHaveBeenNthCalledWith(1, "history_policy")
    expect(mockedInvoke).toHaveBeenNthCalledWith(2, "history_policy")
    expect(mockedInvoke).toHaveBeenNthCalledWith(3, "history_policy")
  })

  it("preserves Keep everything when switching options and cancelling", async () => {
    const user = userEvent.setup()
    mockedInvoke.mockResolvedValueOnce("forever")

    render(<HistorySettings />)

    const forever = await screen.findByRole("radio", { name: /keep everything/i })
    const smart = radioFor(/smart storage/i)
    const privacy = radioFor(/privacy mode/i)

    expect(forever).toBeChecked()
    expect(within(forever.closest("label")!).getByText("Current")).toBeInTheDocument()

    await user.click(smart)
    expect(smart).toBeChecked()
    expect(forever).not.toBeChecked()
    expect(screen.getByRole("button", { name: "Save changes" })).toBeInTheDocument()
    expect(screen.queryByRole("alert")).not.toBeInTheDocument()

    await user.click(screen.getByRole("button", { name: "Cancel" }))
    expect(forever).toBeChecked()
    expect(forever).toHaveFocus()
    expect(smart).not.toBeChecked()
    expect(screen.queryByRole("button", { name: "Save changes" })).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Cancel" })).not.toBeInTheDocument()

    await user.click(privacy)
    expect(privacy).toBeChecked()
    expect(screen.getByRole("alert")).toHaveTextContent(
      "The next cleanup permanently deletes older history. You cannot undo it.",
    )
    expect(screen.getByRole("button", { name: "Confirm permanent deletion" })).toBeInTheDocument()

    await user.click(screen.getByRole("button", { name: "Cancel" }))
    expect(forever).toBeChecked()
    expect(privacy).not.toBeChecked()
    expect(within(forever.closest("label")!).getByText("Current")).toBeInTheDocument()
    expect(screen.queryByRole("alert")).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Confirm permanent deletion" })).not.toBeInTheDocument()
    expect(mockedInvoke).toHaveBeenCalledTimes(1)
  })

  it("requires explicit confirmation before saving Privacy mode", async () => {
    const user = userEvent.setup()
    mockedInvoke
      .mockResolvedValueOnce("summarize")
      .mockResolvedValueOnce("delete")

    render(<HistorySettings />)

    const smart = await screen.findByRole("radio", { name: /smart storage/i })
    const privacy = radioFor(/privacy mode/i)

    await user.click(privacy)

    expect(privacy).toBeChecked()
    expect(within(smart.closest("label")!).getByText("Current")).toBeInTheDocument()
    expect(within(privacy.closest("label")!).queryByText("Current")).not.toBeInTheDocument()
    expect(screen.getByRole("alert")).toHaveTextContent(
      "The next cleanup permanently deletes older history. You cannot undo it.",
    )
    expect(screen.queryByRole("button", { name: "Save changes" })).not.toBeInTheDocument()
    expect(mockedInvoke).toHaveBeenCalledTimes(1)

    const confirm = screen.getByRole("button", { name: "Confirm permanent deletion" })
    expect(confirm).toHaveAccessibleDescription(/next cleanup.*cannot undo/i)
    await user.click(confirm)

    await screen.findByText("Saved. The new policy applies at the next cleanup.")
    expect(mockedInvoke).toHaveBeenNthCalledWith(2, "history_policy", { mode: "delete" })
    expect(privacy).toBeChecked()
    expect(within(privacy.closest("label")!).getByText("Current")).toBeInTheDocument()
    expect(screen.queryByRole("alert")).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Confirm permanent deletion" })).not.toBeInTheDocument()
  })

  it("keeps the pending choice and lets the user retry after a failed save", async () => {
    const user = userEvent.setup()
    let rejectSave!: (reason?: unknown) => void
    let resolveRetry!: (value: string) => void
    mockedInvoke
      .mockResolvedValueOnce("summarize")
      .mockImplementationOnce(() => new Promise((_, reject) => { rejectSave = reject }))
      .mockImplementationOnce(() => new Promise((resolve) => { resolveRetry = resolve }))

    render(<HistorySettings />)

    const smart = await screen.findByRole("radio", { name: /smart storage/i })
    const forever = radioFor(/keep everything/i)

    await user.click(forever)
    await user.click(screen.getByRole("button", { name: "Save changes" }))

    expect(screen.getByRole("group", { name: "History storage" })).toBeDisabled()
    expect(screen.getByRole("button", { name: "Saving…" })).toBeDisabled()

    rejectSave(new Error("write failed"))

    await screen.findByText("Could not save. Try again.")
    expect(forever).toBeChecked()
    expect(within(smart.closest("label")!).getByText("Current")).toBeInTheDocument()
    expect(screen.getByRole("group", { name: "History storage" })).not.toBeDisabled()
    expect(screen.getByRole("button", { name: "Save changes" })).toBeEnabled()

    await user.click(screen.getByRole("button", { name: "Save changes" }))
    resolveRetry("forever")

    await screen.findByText("Saved. The new policy applies at the next cleanup.")
    expect(mockedInvoke).toHaveBeenCalledTimes(3)
    expect(mockedInvoke).toHaveBeenNthCalledWith(2, "history_policy", { mode: "forever" })
    expect(mockedInvoke).toHaveBeenNthCalledWith(3, "history_policy", { mode: "forever" })
    expect(forever).toBeChecked()
    expect(within(forever.closest("label")!).getByText("Current")).toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Save changes" })).not.toBeInTheDocument()
  })
})

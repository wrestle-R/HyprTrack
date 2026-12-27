import { Profiler } from "react"
import { act, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, expect, it, vi } from "vitest"
import { freshPomodoro, POMODORO_KEY } from "../lib/pomodoro"
import { PomodoroTimer } from "./pomodoro-timer"

beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(new Date(2026, 11, 27, 12))
  localStorage.clear()
})
afterEach(() => { vi.useRealTimers() })

it("stays idle until started and stops ticking on pause", () => {
  const commit = vi.fn()
  render(<Profiler id="timer" onRender={commit}><PomodoroTimer /></Profiler>)
  const idle = commit.mock.calls.length
  for (let i = 0; i < 60; i++) act(() => vi.advanceTimersByTime(1000))
  expect(commit.mock.calls.length - idle).toBe(0)
  fireEvent.click(screen.getByRole("button", { name: /Pomodoro timer/ }))
  fireEvent.click(screen.getByRole("button", { name: "Start focus" }))
  act(() => vi.advanceTimersByTime(3000))
  expect(screen.getByRole("timer")).toHaveTextContent("24:57")
  fireEvent.click(screen.getByRole("button", { name: "Pause focus" }))
  const paused = commit.mock.calls.length
  act(() => vi.advanceTimersByTime(60000))
  expect(commit.mock.calls.length).toBe(paused)
  expect(screen.getByRole("timer")).toHaveTextContent("24:57")
})

it("resets the daily count at local midnight even while paused", () => {
  vi.setSystemTime(new Date(2026, 11, 27, 23, 59, 59))
  localStorage.setItem(POMODORO_KEY, JSON.stringify({ ...freshPomodoro(), completedToday: 2 }))
  render(<PomodoroTimer />)
  fireEvent.click(screen.getByRole("button", { name: /Pomodoro timer/ }))
  expect(screen.getByText("2 sessions completed today")).toBeVisible()
  act(() => vi.advanceTimersByTime(1000))
  expect(screen.getByText("0 sessions completed today")).toBeVisible()
})

it("finishes an overdue session once when focus returns", () => {
  localStorage.setItem(POMODORO_KEY, JSON.stringify({ ...freshPomodoro(), deadline: Date.now() + 10000 }))
  render(<PomodoroTimer />)
  vi.setSystemTime(Date.now() + 20000)
  fireEvent.focus(window)
  fireEvent.focus(window)
  expect(screen.getByRole("button", { name: /Short break, 05:00/ })).toBeVisible()
  expect(JSON.parse(localStorage.getItem(POMODORO_KEY)!).completedToday).toBe(1)
})

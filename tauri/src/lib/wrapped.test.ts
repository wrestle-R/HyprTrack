import { expect, it } from "vitest"
import { wrappedLive, yearStats } from "./wrapped"

it("shows Wrapped on December 30 and 31 in India only", () => {
  expect(["2026-12-29T18:29:59Z","2026-12-29T18:30:00Z","2026-12-31T18:29:59Z","2026-12-31T18:30:00Z"].map(d=>wrappedLive(new Date(d)))).toEqual([false,true,true,false])
})

it("combines aliases, preserves missing days and ranks hours", () => {
  const stats = yearStats({year:2026,days:{"2026-06-01":40,"2026-06-03":10,"2026-06-04":20},
    apps:{"com.microsoft.VSCode":10,code:30,zen:30},hours:[1,2,0],detailDays:1,rx:0,tx:0})
  expect(stats).toMatchObject({total:70,longest:2,typical:20,bestHour:1,apps:[["VS Code",40],["Zen",30]]})
})

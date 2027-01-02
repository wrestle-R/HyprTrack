import { expect, it } from "vitest"
import { keepPaired, restore, serialize, type Cache } from "./report-snapshots"

it("restores labels offline without session pages and removes expired or unpaired devices", () => {
  const source = {days:[],labels:new Map([["sample","Reader"]])}
  const data = {phone:source,desktop:source,reason:"",changed:true,next:new Map([["private-timeline",[[1,2]]]])}
  const cache: Cache = new Map([["selection",{id:"paired",connection:11,at:100,data}]])
  const raw = serialize(cache)
  expect(raw).not.toContain("private-timeline")
  const current = restore(raw, 200)
  expect(current.get("selection")?.connection).toBe(-1)
  expect(current.get("selection")?.data.phone.labels.get("sample")).toBe("Reader")
  expect(current.get("selection")?.data.next.size).toBe(0)
  expect(restore(raw, 99).size).toBe(0)
  expect(restore(raw, 101 + 7 * 86400000).size).toBe(0)
  keepPaired(current, new Set(["another"]), 250)
  expect(current.size).toBe(0)
})

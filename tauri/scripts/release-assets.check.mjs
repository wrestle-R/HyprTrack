import { test } from "node:test"
import { createHash } from "node:crypto"
import assert from "node:assert/strict"
import { mkdtempSync, rmSync, writeFileSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { missingAssets, publish } from "./release-assets.mjs"

const tag = "v2.5.0"
const id = 31
const name = "HyprTrack Desktop " + tag
const draft = { id, name, draft: true, prerelease: false, tag_name: tag }
const asset = { name: "first", size: 5, digest: "sha256:abc", state: "uploaded" }
const files = new Map([["first", { ...asset, path: "build/first" }]])

test("only a verified matching draft can be resumed", () => {
  const inspect = patch => missingAssets({ ...draft, assets: [asset], ...patch }, tag, id, files)
  assert.deepEqual(inspect({}), [])
  assert.deepEqual(inspect({ assets: [] }), ["build/first"])
  for (const patch of [{ draft: false }, { tag_name: "v2.5.1" }, { id: 12 }, { prerelease: true },
    { assets: [asset, asset] }, { assets: [{ ...asset, name: "unknown" }] },
    { assets: [{ ...asset, size: 12 }] }, { assets: [{ ...asset, state: "starter" }] },
    { assets: [{ ...asset, digest: "sha256:different" }] }]) {
    assert.throws(() => inspect(patch))
  }
})

test("an upload that reached GitHub before a timeout is never replaced", async t => {
  const dir = mkdtempSync(join(tmpdir(), "release files "))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const paths = Array.from({ length: 8 }, (_, i) => join(dir, "file" + i))
  paths.forEach(path => writeFileSync(path, "x"))
  const digest = "sha256:" + createHash("sha256").update("x").digest("hex")
  const remote = paths.map((_, i) => ({ name: "file" + i, size: 1, digest, state: "uploaded" }))
  const uploaded = [remote[0]]
  let created = true
  let published = false
  function gh(...args) {
    if (args[0] === "api" && args.includes("--paginate")) return JSON.stringify([[], created ? [draft] : []])
    if (args[1] === "create") {
      assert.equal(created, false)
      assert.deepEqual(args, ["release", "create", tag, "--verify-tag", "--draft", "--title", name, "--notes-file", "notes"])
      created = true
      return ""
    }
    if (args[1] === "view") {
      assert.equal(created, true)
      return JSON.stringify({ databaseId: id, name, isDraft: true, tagName: tag })
    }
    if (args[1] === "upload") {
      assert.deepEqual(args, ["release", "upload", tag, paths[uploaded.length]])
      uploaded.push(remote[uploaded.length])
      if (uploaded.length === 3) throw Error("timeout after upload")
      return ""
    }
    if (args[0] === "api" && args[1] === "repos/{owner}/{repo}/releases/31") {
      return JSON.stringify({ ...draft, assets: uploaded })
    }
    assert.deepEqual(args, ["api", "--method", "PATCH", "repos/{owner}/{repo}/releases/31", "-F", "draft=false", "--silent"])
    assert.deepEqual(uploaded, remote)
    published = true
  }
  await publish(tag, "notes", paths, gh)
  assert.equal(published, true)
  published = false
  uploaded[1] = { ...remote[1], digest: "different" }
  await assert.rejects(publish(tag, "notes", paths, gh), /mismatched/)
  assert.equal(published, false)
  created = false
  uploaded.length = 0
  await publish(tag, "notes", paths, gh)
  assert.equal(published, true)
})

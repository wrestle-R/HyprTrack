import { createHash } from "node:crypto"
import { execFileSync } from "node:child_process"
import { readFileSync } from "node:fs"
import { basename, resolve } from "node:path"
import { fileURLToPath } from "node:url"

// An interrupted upload can succeed on GitHub before the client sees a
// response. Check the server's bytes before retrying or publishing anything.
export function missingAssets(release, tag, id, expected) {
  if (!release.draft || release.prerelease || release.id !== id || release.tag_name !== tag) {
    throw Error("Release changed or is no longer a draft")
  }
  const missing = new Map(expected)
  for (const asset of release.assets) {
    const file = missing.get(asset.name)
    if (!file || asset.state !== "uploaded" || asset.size !== file.size || asset.digest !== file.digest) {
      throw Error("Unexpected, incomplete or mismatched release asset: " + asset.name)
    }
    missing.delete(asset.name)
  }
  return [...missing.values()].map(file => file.path)
}

function github(...args) {
  return execFileSync("gh", args, { encoding: "utf8", stdio: ["ignore", "pipe", "inherit"], maxBuffer: 32 * 1024 * 1024 })
}

export async function publish(tag, notes, paths, gh = github) {
  const expected = new Map()
  for (const path of paths) {
    const name = basename(path)
    const data = readFileSync(path)
    if (expected.has(name) || data.length === 0) throw Error("Duplicate or empty asset: " + name)
    expected.set(name, { path, size: data.length, digest: "sha256:" + createHash("sha256").update(data).digest("hex") })
  }
  if (expected.size !== 8) throw Error("Expected eight Linux assets")
  const releases = "repos/{owner}/{repo}/releases"
  const matches = JSON.parse(gh("api", releases + "?per_page=100", "--paginate", "--slurp"))
    .flat().filter(release => release.tag_name === tag)
  if (matches.length > 1) throw Error("More than one release has this tag")
  const title = "HyprTrack Desktop " + tag
  if (!matches.length) gh("release", "create", tag, "--verify-tag", "--draft", "--title", title, "--notes-file", notes)
  const draft = JSON.parse(gh("release", "view", tag, "--json", "databaseId,isDraft,tagName,name"))
  const id = draft.databaseId
  if (!Number.isSafeInteger(id) || !draft.isDraft || draft.tagName !== tag || draft.name !== title ||
      (matches.length && matches[0].id !== id)) throw Error("Refusing to replace a different release")
  const inspect = () => missingAssets(JSON.parse(gh("api", releases + "/" + id)), tag, id, expected)
  for (const path of inspect()) {
    for (let attempt = 1; ; attempt++) {
      try {
        gh("release", "upload", tag, path)
        break
      } catch (error) {
        if (!inspect().includes(path)) break
        if (attempt === 3) throw error
        await new Promise(resolve => setTimeout(resolve, 3000 * attempt))
      }
    }
  }
  if (inspect().length !== 0) throw Error("Some release assets are missing")
  gh("api", "--method", "PATCH", releases + "/" + id, "-F", "draft=false", "--silent")
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [tag, notes, ...paths] = process.argv.slice(2)
  await publish(tag, notes, paths)
}

# HyprTrack website

The public feature showcase and handbook for HyprTrack Desktop. Built with
Next.js 16, React, TypeScript, and plain CSS. Deployed on Vercel as the
`hyprtrack` project at [gethyprtrack.vercel.app](https://gethyprtrack.vercel.app).
This site is independent of the desktop collector and
never reads a user's activity database.

## Development

Use Node.js 24 (Node.js 20.9 or later is supported):

```sh
cd next
npm ci
npm run dev
```

## Check and build

```sh
npm run typecheck
npm run build
npx playwright install chromium
npm test
```

The browser suite starts its own production server on port 3817. It checks
the handbook, mobile navigation, keyboard controls, nine viewport widths,
copy buttons, appearance persistence,
restricted storage, 404s, metadata routes, and WCAG accessibility rules.
`PLAYWRIGHT_CHROMIUM_PATH` can select a system browser. Set
`PLAYWRIGHT_BASE_URL` to check a deployed version instead of starting a local
server.

## Deployment

From the repository root, link the `hyprtrack` Vercel project and deploy.
The project's root-directory setting is `next`:

```sh
cd ..
npx vercel link --project hyprtrack
npx vercel deploy --prod
```

The Git-connected Vercel project uses repository root directory `next` and
the Next.js framework preset. The root `.vercelignore` limits CLI uploads to
website source, excluding desktop files, local environments, and build output.
Node.js 24 is recommended. No
secrets are needed by the website. The canonical URL is https://gethyprtrack.vercel.app.

`lib/site.ts` is the source of truth for the desktop version, release links,
install command, handbook chapters, and palette colors. Update it with a
new desktop release. For Linux, update the asset URL and verified SHA-256 in
`public/install.sh` together. For Mac, keep `MAC_VERSION`, the installer and
the Mac runner’s download fixture in sync. Publish both tested DMGs and
`SHA256SUMS` under the separate `macos-vX.Y.Z` tag with `--latest=false`.
For Windows, publish the tested x64 setup EXE and `SHA256SUMS` under
`windows-vX.Y.Z` with `--latest=false`. Check the downloaded EXE against
the Windows runner artifact, then update `WINDOWS_VERSION` and
`WINDOWS_SHA256` together. The PowerShell command verifies this exact file.
The Linux updater uses GitHub’s latest release. Verify that it still serves
`latest.json` before deploying the site. Run `python3 tests/installer.py` in a normal user
session, then review the release page and corresponding docs.

## Design and assets

The site uses an editorial time-journal design: warm paper, carbon ink,
orange accents, an interactive day dial, and real desktop screenshots.
Design references and the original generation
prompts are in `design/`. See [design notes](design/DESIGN.md).

Fonts are served locally with their OFL licenses in `public/fonts`. The
desktop screenshots are the repository's sample-data screenshots, not
personal activity. The day dial uses illustrative data, and the website
appearance choice is stored only in the current browser.

Official references: [Next.js App Router](https://nextjs.org/docs/app),
[Vercel CLI deployments](https://vercel.com/docs/cli/deploy).

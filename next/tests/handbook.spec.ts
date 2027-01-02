import { expect, test, type Locator, type Page } from "@playwright/test";
import { DEFAULT_KEYBINDINGS } from "../../tauri/src/lib/keybindings";
import { INSTALL, MAC_INSTALL, VERSION, WINDOWS_INSTALL } from "../lib/site";

test.beforeEach(async ({ page, isMobile }) => {
  await page.setViewportSize({ width: isMobile ? 320 : 1024, height: 780 });
  await page.emulateMedia({ reducedMotion: "reduce" });
});

async function checkColumn(page: Page) {
  await page.evaluate(() => document.fonts.ready);
  const spills = await page.getByRole("article").evaluate(article => {
    const { left, right } = article.getBoundingClientRect();
    return [...article.querySelectorAll("section, nav, h2 > span, dd, table, pre, button, kbd")].filter(node => {
      const rect = node.getBoundingClientRect();
      return rect.left < left - 1 || rect.right > right + 1 ||
        (node.matches("h2 > span, kbd") && rect.height > parseFloat(getComputedStyle(node).lineHeight) * 1.5);
    }).map(node => node.textContent?.slice(0, 50));
  });
  expect(spills).toEqual([]);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true);
}

async function followAnchor(page: Page, link: Locator, id: string) {
  await link.press("Enter");
  await expect(page).toHaveURL(new RegExp("#" + id + "$"));
  const target = page.locator("#" + id);
  await expect(target).toBeFocused();
  await expect(target.getByRole("heading", { level: 2 })).toBeInViewport({ ratio: 1 });
}

test("handbook installers and database paths fit without horizontal scrolling", async ({page}) => {
  for (const [slug, command] of [
    ["start", INSTALL],
    ["updating", `${INSTALL} --replace`],
    ["mac", MAC_INSTALL],
    ["windows", WINDOWS_INSTALL],
  ]) {
    await page.goto("/docs/" + slug);
    const block = page.locator("pre").filter({hasText:command});
    expect(await block.textContent()).toBe(command);
    expect.soft(await block.evaluate(el => el.scrollWidth <= el.clientWidth), slug).toBe(true);
  }
  await page.goto("/docs/privacy");
  const paths = page.locator("#storage pre, #storage dd");
  await expect(paths).toHaveCount(4);
  for (const path of await paths.all()) {
    expect.soft(await path.evaluate(el => el.scrollWidth <= el.clientWidth), await path.textContent() ?? "").toBe(true);
  }
});

test("Linux setup links to each platform, manual launch and the first session check", async ({ page }) => {
  await page.goto("/docs/start");
  const platforms = page.getByRole("navigation", { name: "Setup by platform" });
  await expect(platforms.getByRole("link", { name: "Linux" })).toHaveAttribute("href", "#requirements");
  await expect(platforms.getByRole("link", { name: "Mac" })).toHaveAttribute("href", "/docs/mac");
  await expect(platforms.getByRole("link", { name: "Windows" })).toHaveAttribute("href", "/docs/windows");
  await expect(page.locator("#download pre")).toHaveText(INSTALL);
  await expect(page.locator("#download")).toContainText(`Verified HyprTrack v${VERSION}`);
  await expect(page.locator("#launch pre")).toContainText("hyprtrack-monitor.py");
  await expect(page.locator("#preferences").getByRole("link", { name: /Enable Focus/ })).toHaveAttribute("href", "/docs/appearance#focus");
  await followAnchor(page, page.getByRole("link", { name: "Check your first session" }), "recording");
  await expect(page.locator("#recording")).toContainText("Activity");
  await checkColumn(page);
});

test("collector commands identify the desktop and distinguish setup from status checks", async ({ page }) => {
  await page.goto("/docs/collector");
  const buttons = page.getByRole("article").getByRole("button", { name: /^Copy/ });
  const names = await buttons.evaluateAll(nodes => nodes.map(node => node.getAttribute("aria-label")));
  expect(names.every(name => /^Copy (Linux|Hyprland) \/ .+/.test(name ?? ""))).toBe(true);
  expect(new Set(names).size).toBe(names.length);
  await expect(page.getByRole("button", { name: /Copy Hyprland.*hyprland.conf/ })).toBeVisible();
  await expect(page.getByRole("button", { name: /Copy Hyprland.*Lua/ })).toBeVisible();
  await expect(page.locator("#autostart")).toContainText("--disable-autostart");
  await expect(page.locator("#verify")).toContainText(/--diagnose[\s\S]*Focus available\./);
  const path = page.getByLabel("Linux / Test window focus code");
  await path.focus();
  if (await path.evaluate(el => el.scrollWidth > el.clientWidth)) {
    await page.keyboard.press("ArrowRight");
    await expect.poll(() => path.evaluate(el => el.scrollLeft)).toBeGreaterThan(0);
  }
  await checkColumn(page);
});

test("desktop paths distinguish the reporting threshold, timer and title mapping", async ({ page }) => {
  await page.goto("/docs/appearance");
  await expect(page.locator("#palettes")).toContainText(/Display mode[\s\S]*System, Light or Dark/);
  await expect(page.locator("#palettes")).toContainText(/reduced motion/i);
  await expect(page.locator("#focus")).toContainText("Focus is off by default");
  await expect(page.locator("#focus")).toContainText("resets the timer and keeps your history");
  await expect(page.locator("#focus a[href='/demo']")).toBeVisible();
  await expect(page.locator("#focus")).toContainText(/Focus threshold[\s\S]*15, 20, 25, 30, 45 or 60/);
  await expect(page.locator("#pomodoro")).toContainText(/Focus length[\s\S]*15, 25, 45 or 60[\s\S]*Short break/);
  await checkColumn(page);

  await page.goto("/docs/mappings");
  const example = page.locator("#labels");
  await expect(example.getByRole("term")).toHaveText(["Match text", "Display label", "Raw title (unchanged)"]);
  await expect(example.getByRole("definition")).toHaveText(["github", "GitHub", /Pull request.*GitHub.*Firefox/]);
  await expect(page.locator("#history")).toContainText("original window title stays in SQLite");
  await checkColumn(page);
});

test("every default desktop shortcut has one unbroken chord, including at 200% text", async ({ page }) => {
  await page.goto("/docs/shortcuts");
  const rows = page.locator("#defaults");
  await expect(rows.getByRole("term")).toHaveText(DEFAULT_KEYBINDINGS.map(binding => binding.label));
  await expect(rows.getByRole("definition")).toHaveText(DEFAULT_KEYBINDINGS.map(binding => binding.shortcut));
  await checkColumn(page);
  const chord = rows.getByText("Ctrl+Alt+Shift+3", { exact: true });
  const size = () => chord.evaluate(el => parseFloat(getComputedStyle(el).fontSize));
  const original = await size();
  await page.addStyleTag({ content: "html { font-size: 200% }" });
  await expect.poll(size).toBeCloseTo(original * 2);
  await checkColumn(page);
});

test("the backup checkpoint comes before replacement and the history check follows launch", async ({ page }) => {
  await page.goto("/docs/updating");
  const platforms = page.getByRole("navigation", { name: "Update by platform" });
  for (const os of ["mac", "windows"]) {
    await expect(platforms.locator(`a[href="/docs/${os}#update"]`)).toBeVisible();
  }
  await expect(page.getByRole("article").getByRole("heading", { level: 2 })).toHaveText([
    /Back up/, /Update after the backup passes/, /Verify/, /future updates/,
  ]);
  await expect(page.locator("#backup p").last()).toContainText(/ok[\s\S]*Backup complete[\s\S]*activity.db[\s\S]*desktop-preferences/);
  await expect(page.locator("#replace pre")).toHaveText(`${INSTALL} --replace`);
  await expect(page.locator("#verify pre")).toContainText("PRAGMA integrity_check");
  await checkColumn(page);
});

test("retention separates archived totals from permanent removal", async ({ page }) => {
  await page.goto("/docs/privacy#retention");
  const policies = page.locator("#retention");
  await expect(policies.getByRole("heading", { level: 2 })).toBeInViewport();
  await expect(policies.getByRole("heading", { level: 3 })).toHaveText(["Smart storage", "Keep everything", "Privacy mode"]);
  await expect(policies.locator("dl")).toHaveText([
    /Three calendar months[\s\S]*30 days[\s\S]*indefinitely/,
    /Nothing expires[\s\S]*summarized/,
    /three calendar months[\s\S]*daily summaries[\s\S]*permanently deletes[\s\S]*Back up first/,
  ]);
  await expect(page.locator("#exports")).toContainText(/PNG[\s\S]*leaves out window titles/);
  await expect(page.locator("#website")).toContainText("fictional data");
  await checkColumn(page);
});

test("measurements keep workloads, units and Linux test duration together", async ({ page }) => {
  await page.goto("/docs/performance");
  const table = page.getByRole("table", { name: /Arch Linux.*60 seconds/ });
  await expect(table.getByRole("columnheader")).toHaveText(["Workload", "RAM", "CPU time", "One core"]);
  await expect(table.getByRole("rowheader")).toHaveText(["One window", "60 switches"]);
  await expect(table.getByRole("cell")).toHaveText(["24.9 MiB", "6.3 ms", "0.011%", "24.9 MiB", "37.7 ms", "0.063%"], { useInnerText: true });
  expect(await table.getByRole("cell").evaluateAll(cells => cells.every(cell => getComputedStyle(cell).textAlign === "right"))).toBe(true);
  const paired = page.getByRole("table", { name: /Desktop 2\.6\.0 on Linux and Android 1\.3\.0.*66 seconds/ });
  await expect(paired.getByRole("columnheader")).toHaveText(["Workload", "PSS", "CPU time", "One core"]);
  await expect(paired.getByRole("rowheader")).toHaveText([
    "Devices before pairing", "Combined dashboard", "Sharing with Combined open",
    "Sharing after login", "Android with Today open", "Android in background",
  ]);
  for (const row of await paired.locator("tbody tr").all()) {
    await expect(row.getByRole("cell")).toHaveText([/\d+\.\d MiB$/, /\d+ ms$/, /\d+\.\d{3}%$/], { useInnerText: true });
  }
  await expect(page.locator("#sharing")).toContainText(/pairing was off[\s\S]*battery life/);
  await expect(page.locator("#mac")).toContainText(/13 seconds[\s\S]*58\.1 MiB[\s\S]*0\.21 seconds/);
  await checkColumn(page);
});

test("Mac signing notice and architecture selection precede the install command", async ({ page }) => {
  await page.goto("/docs/mac");
  const setup = page.locator("#availability");
  const downloads = setup.getByRole("navigation", { name: /Mac disk images/ });
  await expect(downloads.getByRole("link")).toHaveText(["Apple Silicon", "Intel", "Mac checksums"]);
  await expect(setup).toContainText(/no Apple Developer ID[\s\S]*Apple Silicon[\s\S]*Intel[\s\S]*Mac checksums[\s\S]*HYPRTRACK_ALLOW_UNSIGNED_MAC/);
  await expect(setup.locator("pre")).toHaveText(MAC_INSTALL);
  await followAnchor(page, setup.getByRole("link", { name: "First launch" }), "first");
  await checkColumn(page);
});

test("both Windows methods lead directly to the same recording step", async ({ page }) => {
  await page.goto("/docs/windows");
  const setup = page.locator("#download");
  await expect(setup).toContainText(/Setup is unsigned[\s\S]*Windows installer[\s\S]*Or use PowerShell/);
  await expect(setup.getByLabel("Install / Windows x64 code")).toHaveText(WINDOWS_INSTALL);
  const next = setup.getByRole("link", { name: "Start recording" });
  await expect(next).toHaveCount(2);
  for (const link of await next.all()) {
    await followAnchor(page, link, "login");
    await page.goBack();
  }
  await expect(page.locator("#traffic")).toContainText("Enable per-app usage");
  await expect(page.locator("#update")).toContainText(/Uninstalling[\s\S]*%LOCALAPPDATA%/);
  await checkColumn(page);
});

test("symptom links work by keyboard, return with Back and keep support advice together", async ({ page }) => {
  await page.goto("/docs/troubleshooting");
  const symptoms = page.getByRole("navigation", { name: "Troubleshooting by symptom" });
  for (const id of ["recording", "duplicate", "tray", "report"]) {
    await followAnchor(page, symptoms.locator(`a[href="#${id}"]`), id);
    await page.goBack();
    await expect(page).toHaveURL(/\/docs\/troubleshooting$/);
  }
  const support = page.locator("#report p").filter({ has: page.getByRole("link", { name: "GitHub issue" }) });
  await expect(support).toContainText(/private history[\s\S]*Never attach[\s\S]*database/);
  await checkColumn(page);
});

test("Android Activity and local pairing use the installed apps", async ({ page }) => {
  await page.goto("/docs/android");
  await expect(page.locator("#track")).toContainText(/Today, Insights, Dataflow and Settings[\s\S]*Today → All apps[\s\S]*Activity/);
  await checkColumn(page);
  await expect(page.locator("#track")).toContainText("Settings → Appearance → Hide screen previews");
  await page.getByRole("link", { name: "pair your desktop" }).click();
  await expect(page).toHaveURL(/\/docs\/connect$/);
  await expect(page.locator("#download")).toContainText("without internet access or a browser");
  await expect(page.locator("#download")).toContainText(/Already paired in Connect 2\.5\.0.*quit the old app.*Settings → Devices.*skip the scan.*Start sharing at login/);
  await expect(page.locator("#pair li")).toHaveText([
    /Settings → Devices → Pair a phone.*first click turns on local sharing.*General → Connect phone/,
    /Settings → Connected devices → Scan desktop QR code/,
    /Enable local sharing and pair/,
    /Confirm phone/,
  ]);
  await expect(page.locator("#combined")).toContainText(/Overview.*This desktop.*phone’s name.*Combined/);
  const methods = page.locator("#method");
  await expect(methods).toContainText(/opt-in.*Local network.*system Tailscale.*Direct internet/);
  await expect(methods).not.toContainText("Embedded Tailscale");
  await expect(methods).toContainText("514, 518 and 781 bytes");
  await expect(methods).toContainText(/41 KB.*204 KB.*exclude IP, VPN, relay/);
  await expect(methods).toContainText(/TCP 47821.*fresh code/);
  await expect(page.locator("#pair")).toContainText(/Copy pairing code.*Paste pairing code/);
  await expect(page.locator("#combined")).toContainText(/Offline.*last successful refresh.*in memory/);
  await expect(methods).toContainText(/Start sharing at login.*awake.*desktop app closed.*screen locked/);
  await expect(methods).toContainText(/Off to stop sharing and keep your pairings.*Revoke to permanently remove/);
  await checkColumn(page);
});

test("Next, Previous and sidebar links focus the chapter before its first control", async ({page, isMobile}) => {
  await page.goto("/docs/start");
  const pagination = page.getByRole("navigation", {name:"Adjacent documentation chapters"});
  for (const [action, slug] of [["Next", "collector"], ["Previous", "start"], ["Your data", "privacy"]]) {
    const sidebar = action === "Your data";
    if (sidebar && isMobile) await page.getByRole("button", {name:/Chapters/}).press("Enter");
    const nav = sidebar ? page.getByRole("navigation", {name:"Documentation chapters", exact:true}) : pagination;
    await nav.getByRole("link", {name:new RegExp(action)}).press("Enter");
    await expect(page).toHaveURL(new RegExp("/docs/" + slug + "$"));
    const title = page.getByRole("heading", {level:1});
    await expect(title).toBeFocused();
    await expect(title).toBeInViewport({ratio:1});
    await expect(title).toHaveCSS("outline-style", "solid");
    await page.keyboard.press("Tab");
    await expect(page.getByRole("article").getByRole("link").first()).toBeFocused();
  }
});

test("failed checksums lead to the matching downloads and a report link", async ({page}) => {
  for (const [slug, paths] of [
    ["mac", ["/mac", "/intel", "/macsums"]],
    ["windows", ["/windows", "/windowsums"]],
  ] as const) {
    await page.goto("/docs/" + slug);
    const retry = page.getByRole("note", {name:"If the checksums differ"});
    await expect(retry).toContainText(/Stop.*[Dd]o not open.*Delete.*again.*report the mismatch/);
    const links = retry.getByRole("link");
    await links.first().focus();
    for (const href of [...paths, "https://github.com/wrestle-R/HyprTrack/issues/new"]) {
      const link = retry.locator(`a[href="${href}"]`);
      await expect(link).toBeFocused();
      await page.keyboard.press("Tab");
    }
  }
});

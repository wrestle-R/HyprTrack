import { expect, test, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";

test.use({ timezoneId: "Asia/Kolkata" });
test.beforeEach(async ({ page }) => {
  await page.clock.install({ time: new Date("2026-12-31T16:18:00+05:30") });
});

async function screenshot(page: Page, name: string) {
  if (process.env.HYPRTRACK_RENDER_DIR) {
    await page.screenshot({ path: process.env.HYPRTRACK_RENDER_DIR + "/" + name + page.viewportSize()?.width + ".png", scale: "css", animations: "disabled" });
  }
}

test("the demo stays on sample data even inside a desktop webview", async ({page}) => {
  await page.addInitScript(() => Object.defineProperty(window, "isTauri", {value:true}));
  await page.goto("/demo");
  await expect(page.locator(".overview-metrics")).toContainText("6h 21m");
  await expect(page.getByRole("button", {name:/^(This desktop|Phone|Combined)$/})).toHaveCount(3);
  await page.getByRole("button", {name:"Settings", exact:true}).click();
  const sections = page.getByRole("navigation", {name:"Settings sections"});
  await expect(sections).toBeVisible();
  await expect(sections.getByRole("button", {name:"Devices", exact:true})).toHaveCount(0);
  await expect(page.getByRole("button", {name:/Connect phone|Pair a phone|Confirm phone/})).toHaveCount(0);
});

test("the homepage opens the interactive app with isolated sample reports", async ({ page }) => {
  const errors: string[] = [];
  page.on("pageerror", error => errors.push(error.message));
  await page.goto("/");
  await page.getByRole("link", {name:"Try the interactive demo"}).click();
  await expect(page).toHaveURL(/\/demo$/);
  const calls: string[] = [];
  page.on("request", req => {
    if (["fetch", "xhr", "websocket", "beacon"].includes(req.resourceType())) calls.push(req.url());
  });
  const button = (name: string) => page.getByRole("button", {name, exact:true});
  await expect(page.locator(".demo-strip")).toContainText("Sample data");
  await expect(page.locator(".overview-metrics")).toBeVisible();
  await expect(page.locator(".overview-metrics")).toContainText("6h 21m");
  await page.evaluate(() => document.fonts.ready);
  await screenshot(page,"overview");
  await button("Insights").click();
  await expect(page.getByText("Hourly rhythm")).toBeVisible();
  await screenshot(page,"today");
  await button("7 days").click();
  await expect(page.getByText("Weekly rhythm")).toBeVisible();
  await button("Applications").click();
  await page.getByLabel("Search applications").fill("Figma");
  await expect(page.locator("tbody tr")).toHaveCount(1);
  await expect(page.locator("tbody")).toContainText("Figma");
  await button("Activity").click();
  await page.getByLabel("Search activity").fill("Inventory icons");
  await expect(page.locator("tbody")).toContainText("Inventory icons");
  await button("Dataflow").click();
  await expect(page.getByRole("table")).toBeVisible();
  await button("30 days").click();
  await expect(page.getByRole("table")).toHaveAccessibleName(/30 days/);
  await screenshot(page,"dataflow");
  await button("Settings").click();
  await expect(page.getByRole("navigation",{name:"Settings sections"})).toBeVisible();
  await screenshot(page,"settings");
  await button("HyprTrack Wrapped").click();
  await expect(page.getByRole("dialog")).toContainText("2026");
  await button("Close Wrapped").click();
  await expect(page.getByRole("alert")).toHaveCount(0);
  expect(calls).toEqual([]);
  expect(errors).toEqual([]);
  expect(await page.evaluate(() => Object.keys(localStorage).filter(k => k.startsWith("hyprtrack.desktop.")))).toEqual([]);
  await page.getByRole("link",{name:"Reset demo"}).click();
  await expect(button("Today")).toHaveAttribute("aria-pressed","true");
  await page.getByRole("link",{name:"Install", exact:true}).click();
  await expect(page).toHaveURL(/\/#download$/);
});

test("the demo works with browser storage blocked and narrow navigation", async ({page}) => {
  await page.addInitScript(() => { Object.defineProperty(window, "localStorage", {get(){throw Error("blocked");}}); });
  await page.goto("/demo");
  await expect(page.locator(".overview-metrics")).toBeVisible();
  for (const width of [320, 390, 768, 1024, 1440]) {
    await page.setViewportSize({width, height: 780});
    for (const label of ["Overview", "Insights", "Dataflow", "Applications", "Mappings", "Keybindings", "Settings"]) {
      await page.getByRole("button", {name:label, exact:true}).click();
      await expect(page.locator(".page-heading h1")).toHaveText(label);
      await expect(page.locator(".content-area [aria-busy=true]")).toHaveCount(0);
      const overflow = await page.locator(".content-area").evaluate(el => el.scrollWidth - el.clientWidth);
      expect(overflow, label + " at " + width).toBeLessThanOrEqual(1);
    }
  }
});

test("sample mappings, timer and theme work in memory and reset on reload", async ({page}) => {
  await page.goto("/demo");
  const button = (name: string | RegExp) => page.getByRole("button", {name, exact: typeof name === "string"});
  await button("Settings").click();
  await button("Dark").click();
  await expect(button("Dark")).toHaveAttribute("aria-pressed", "true");
  await expect(page.locator("html")).toHaveClass(/\bdark\b/);
  await button("Mappings").click();
  await button("Add mapping").click();
  await page.getByLabel("Match text").first().fill("Mosslight");
  await page.getByLabel("Display label").first().fill("Studio day");
  await button("Save mappings").click();
  await button("Applications").click();
  await expect(page.locator("tbody")).toContainText("Studio day");
  await button(/^Pomodoro timer/).click();
  await button(/^Start focus/).click();
  await expect(button(/^Pause focus/)).toBeVisible();
  await page.reload();
  await button("Settings").click();
  await expect(button("System")).toHaveAttribute("aria-pressed", "true");
  await button("Applications").click();
  await expect(page.locator("tbody")).not.toContainText("Studio day");
  await button(/^Pomodoro timer/).click();
  await expect(button(/^Start focus/)).toBeVisible();
});

test("the optional timer can be turned off without losing screen time", async ({page}) => {
  await page.goto("/demo");
  const button = (name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" });
  await page.getByRole("button", { name: "Pause simulation" }).click();
  await expect(button(/^Pomodoro timer/)).toBeVisible();
  await button("Settings").click();
  await button("Focus").click();
  const toggle = page.getByRole("checkbox", { name: "Enable Focus" });
  await toggle.focus();
  await toggle.press("Space");
  await expect(toggle).not.toBeChecked();
  await expect(button(/^Pomodoro timer/)).toHaveCount(0);
  await button("Insights").click();
  await expect(page.getByText("Hourly rhythm")).toBeVisible();
  await expect(page.getByText("Focus quality")).toHaveCount(0);
  await expect(page.locator(".comparison-grid")).toContainText("6h 21m");
  await page.reload();
  await expect(button(/^Pomodoro timer/)).toBeVisible();
  await expect(page.getByRole("dialog")).toHaveCount(0);
});

test("dashboard pages have accessible names, roles and contrast",async({page})=>{
  test.setTimeout(120000);
  await page.emulateMedia({ reducedMotion:"reduce" });
  await page.goto("/demo");
  for (const name of ["Overview","Insights","Applications","Dataflow","Activity","Mappings","Settings","Keybindings"]) {
    await page.getByRole("button",{name, exact:true}).click();
    await page.evaluate(()=>document.fonts.ready);
    await expect(page.locator(".content-area [aria-busy=true]")).toHaveCount(0);
    const report = await new AxeBuilder({ page }).withTags(["wcag2a","wcag2aa","wcag21a","wcag21aa"]).analyze();
    for(const issue of report.violations) console.log(name,issue.id,issue.nodes.length,issue.nodes[0].target,issue.nodes[0].failureSummary);
    expect.soft(report.violations.map(issue=>issue.id),name).toEqual([]);
  }
});

test("Wrapped can export both sample layouts without a desktop app", async ({ page }) => {

  await page.emulateMedia({ reducedMotion: "reduce" });
  await page.goto("/demo");
  await page.getByRole("button", { name:"HyprTrack Wrapped" }).click();
  const dialog = page.getByRole("dialog", {name:"HyprTrack Wrapped"});
  const next = dialog.getByRole("button", { name:/^Next/ });
  await expect(next).toBeVisible();
  for (let n = 0; n < 16 && await next.isVisible(); n++) {
    await next.click();
    if (n === 2) {
      const labels = dialog.getByRole("listitem");
      await expect(labels).toHaveCount(5);
      expect(await labels.evaluateAll(rows => rows.every(row => {
        const bar = row.querySelector("i")!.getBoundingClientRect();
        return bar.width > 0 && bar.height > 0 &&
          [...row.querySelectorAll("b, small")].every(label => label.getBoundingClientRect().bottom < bar.top);
      }))).toBe(true);
    }
  }
  await dialog.getByRole("button", { name:/^Snapshot/ }).click();
  for (const [name, width, height] of [["Landscape",1920,1080],["Portrait",1080,1600]] as const) {
    await dialog.getByRole("button", { name }).click();
    await expect.poll(() => dialog.locator("canvas").evaluate(canvas => canvas instanceof HTMLCanvasElement ? [canvas.width, canvas.height] : [0,0])).toEqual([width,height]);
    await dialog.getByRole("button", {name:name === "Portrait" ? "Light" : "Dark", exact:true}).click();
    await page.evaluate(() => document.fonts.ready);
    const png = await dialog.locator("canvas").evaluate(canvas => (canvas as HTMLCanvasElement).toDataURL("image/png"));
    const enlarge = dialog.getByRole("button", {name:"Enlarge preview"});
    await enlarge.click();
    await expect(dialog.getByRole("region",{name:"Enlarged snapshot"})).toBeFocused();
    await page.keyboard.press("ArrowRight");
    await page.keyboard.press("Escape");
    await expect(enlarge).toBeFocused();
    await expect(dialog.getByRole("button", {name,exact:true})).toHaveAttribute("aria-pressed","true");
    const file = page.waitForEvent("download");
    await dialog.getByRole("button", { name:"Save PNG" }).click();
    const download = await file;
    expect(download.suggestedFilename()).toBe("HyprTrack-Wrapped-sample.png");
    const { readFile } = await import("node:fs/promises");
    const bytes = await readFile(await download.path());
    expect(bytes.toString("base64")).toBe(png.split(",")[1]);
    expect(bytes.toString("ascii",1,4)).toBe("PNG");
    expect([bytes.readUInt32BE(16),bytes.readUInt32BE(20)]).toEqual([width,height]);
    expect(bytes.length).toBeGreaterThan(10000);
    await download.delete();
  }
});

test("the studio runs offline, pauses, advances to another app and resets", async ({page}) => {
  await page.goto("/demo");
  const time = page.locator(".simulation time");
  const metrics = page.locator(".overview-metrics");
  await expect(metrics).toContainText("6h 21m");
  await expect(page.locator(".current-app")).toHaveText("Godot");
  await expect(page.locator('meta[http-equiv="Content-Security-Policy"]')).toHaveAttribute("content", /connect-src 'none'/);
  await page.context().setOffline(true);
  await page.clock.fastForward(60000);
  await expect(time).toHaveText(/^16:19:/);
  await expect(metrics).toContainText("6h 22m");
  await page.getByRole("button", {name:"Pause simulation"}).click();
  await page.clock.fastForward(12000);
  await expect(time).toHaveText("16:19");
  await page.getByRole("button", {name:"Next app"}).click();
  await expect(time).toHaveText("16:23");
  await expect(page.locator(".current-app")).toHaveText("Discord");
  await expect(metrics).toContainText("6h 26m");
  await page.getByRole("button", {name:"Go live simulation"}).click();
  await page.clock.fastForward(60000);
  await expect(metrics).toContainText("6h 23m");
  await page.context().setOffline(false);
  await page.getByRole("link", {name:"Reset demo"}).click();
  await expect(time).toHaveText(/^16:20:/);
  await expect(metrics).toContainText("6h 23m");
});

test.describe("local time outside India", () => {
  test.use({ timezoneId: "America/Los_Angeles" });
  test("Latest activity rolls over at local midnight and catches up after pause", async ({page}) => {
    await page.clock.setSystemTime(new Date("2028-03-01T07:59:20Z"));
    await page.goto("/demo");
    const latest = page.locator(".hero-meta strong");
    await expect(latest).toHaveText(/29 Feb 2028, 11:59 pm/i);
    await page.clock.fastForward(45000);
    // No completed minutes yet. Yesterday's total must disappear.
    await expect(page.getByRole("heading", { name: "No activity yet" })).toBeVisible();
    await page.clock.fastForward(60000);
    await expect(latest).toHaveText(/1 Mar 2028, 12:01 am/i);
    await page.getByRole("button", {name:"Pause simulation"}).click();
    await page.clock.fastForward(120000);
    await expect(latest).toHaveText(/12:01 am/i);
    await page.getByRole("button", {name:"Go live simulation"}).click();
    await expect(latest).toHaveText(/1 Mar 2028, 12:03 am/i);
    await expect(page.locator(".overview-metrics")).toContainText("3m");
  });
});

test("skip comes before the studio controls and every route has one main heading", async ({page}) => {
  await page.goto("/demo");
  await expect(page.locator(".overview-metrics")).toBeVisible();
  await page.keyboard.press("Tab");
  await expect(page.getByRole("link", {name:"Skip to content"})).toBeFocused();
  await page.keyboard.press("Enter");
  await expect(page.locator("#main-content")).toBeFocused();
  for (const label of ["Overview", "Insights", "Applications", "Dataflow", "Activity", "Mappings", "Settings", "Keybindings"]) {
    await page.getByRole("button", { name: label, exact: true }).click();
    await expect(page.locator(".content-area [aria-busy=true]")).toHaveCount(0);
    await expect(page.locator("h1")).toHaveText([label]);
    await expect(page.getByRole("heading").first()).toHaveText(label);
  }
});

test("Wrapped cycles focus in the story and snapshot and restores the launcher", async ({page}) => {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await page.goto("/demo");
  const launch = page.getByRole("button", {name:"HyprTrack Wrapped"});
  const dialog = page.getByRole("dialog", {name:"HyprTrack Wrapped"});
  const close = dialog.getByRole("button", {name:"Close Wrapped"});
  const next = dialog.getByRole("button", {name:/^Next/});
  await launch.press("Enter");
  await next.press("Tab");
  await expect(close).toBeFocused();
  await page.keyboard.press("Shift+Tab");
  await expect(next).toBeFocused();
  for (let i = 0; i < 16 && await next.isVisible(); i++) await next.click();
  await dialog.getByRole("button", {name:/^Snapshot/}).click();
  const back = dialog.getByRole("button", {name:/Back/});
  const zoom = dialog.getByRole("button", {name:"Enlarge preview"});
  await back.press("Shift+Tab");
  await expect(dialog.getByRole("button", {name:"Copy image"})).toBeFocused();
  await page.keyboard.press("Tab");
  await expect(back).toBeFocused();
  await zoom.press("Enter");
  const preview = dialog.getByRole("region", {name:"Enlarged snapshot"});
  await expect(preview).toBeFocused();
  await page.keyboard.press("Tab");
  await expect(back).toBeFocused();
  await page.keyboard.press("Shift+Tab");
  await expect(preview).toBeFocused();
  await page.keyboard.press("Escape");
  await expect(zoom).toBeFocused();
  await page.keyboard.press("Escape");
  await expect(launch).toBeFocused();
  await launch.press("Enter");
  await close.click();
  await expect(launch).toBeFocused();
});

test("outside year-end the demo shows two sample devices without Wrapped", async ({ page }) => {
  await page.clock.setFixedTime(new Date("2027-02-14T12:00:00Z"));
  await page.goto("/demo");
  const choose = (name: string) => page.getByRole("button", {name, exact:true}).click();
  await expect(page.getByRole("button", {name:"HyprTrack Wrapped"})).toHaveCount(0);
  await choose("Phone");
  await expect(page.getByRole("region", { name:"Phone report" })).toContainText("Pickups");
  await choose("Combined");
  const shared = page.getByRole("region", { name:"Combined report" });
  await expect(shared).toContainText("Combined screen time");
  await choose("30 days");
  await expect(shared.locator(".bucket")).toHaveCount(30);
  await screenshot(page, "combined");
  for (const name of ["Insights", "Applications", "Dataflow", "Activity", "Overview"]) {
    await choose(name);
    await expect(page.getByRole("button", {name:"Combined", exact:true})).toHaveAttribute("aria-pressed", "true");
    await expect(shared).not.toContainText("Refresh failed");
    await screenshot(page, "shared-" + name);
  }
  await choose("This desktop");
  await expect(shared).toHaveCount(0);
});

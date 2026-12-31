import { expect, test } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { INSTALL, MAC_INSTALL, WINDOWS_INSTALL } from "../lib/site";

const chapters = ["start","collector","appearance","mappings","shortcuts","updating","privacy","performance","mac","windows","troubleshooting"];

test("home and every handbook chapter render without browser errors", async ({page}) => {
  const errors:string[] = [];
  page.on("pageerror",error => errors.push(error.message));
  for (const path of ["/",...chapters.map(slug => `/docs/${slug}`),"/releases"]) {
    const response = await page.goto(path);
    expect(response?.status(),path).toBe(200);
    await expect(page.locator("h1")).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),path).toBe(true);
    await expect(page.locator('a[href$=".AppImage"]')).toHaveCount(0);
    await expect(page.locator("a svg.arrow, .text-link svg")).toHaveCount(0);
    await expect(page.getByRole("link").filter({hasText:"↗"})).toHaveCount(0);
    await expect(page.locator('a.header-download')).toHaveAttribute("href","/#download");
    if (path.startsWith("/docs/")) {
      const sections = await page.locator(".doc-section h2 > span").allTextContents();
      expect(sections.length,path).toBeGreaterThan(0);
      expect(sections,path).toEqual(sections.map((_,i) => String(i+1).padStart(2,"0")));
    }
  }
  expect(errors).toEqual([]);
});

test("responsive layouts keep the page and major text inside the viewport",async({page}) => {
  for (const width of [320,360,480,640,768,1024,1280,1440,1920]) {
    await page.setViewportSize({width,height:900});
    for (const path of ["/","/docs/updating","/docs/collector","/docs/mac","/docs/windows","/releases"]) {
      await page.goto(path);
      await page.evaluate(() => document.fonts.ready);
      expect(await page.evaluate(() => document.documentElement.scrollWidth),`${path} at ${width}px`).toBeLessThanOrEqual(width + 1);
      const clipped = await page.locator("h1,h2,.hero-description,.section-heading > p").evaluateAll(nodes => nodes.filter(node => {const r=node.getBoundingClientRect(); return r.left < -1 || r.right > innerWidth+1;}).map(node => node.textContent));
      expect(clipped,`${path} text at ${width}px`).toEqual([]);
    }
  }
});

test("the day instrument responds to keyboard input",async({page}) => {
  await page.clock.install({time:new Date("2026-10-08T03:12:00Z")});
  await page.goto("/");
  const slider=page.getByRole("slider",{name:/Drag through a day/});
  await expect(page.locator(".dial-time")).toHaveText("08:42");
  await expect(page.locator(".dial-app")).toHaveText("Sleep");
  await slider.fill("90");
  await expect(page.locator(".dial-app")).toHaveText("Sleep");
  await slider.fill("599");
  await expect(page.locator(".dial-app")).toHaveText("Sleep");
  await slider.fill("600");
  await expect(page.locator(".dial-app")).toHaveText("Terminal");
  await slider.fill("1335");
  await expect(page.locator(".dial-app")).toHaveText("Minecraft");
  await slider.fill("660");
  await expect(page.locator(".dial-time")).toHaveText("11:00");
  await expect(page.locator(".dial-app")).toHaveText("Firefox");
  await slider.focus(); await page.keyboard.press("ArrowRight");
  await expect(page.locator(".dial-time")).toHaveText("11:01");
  await page.clock.runFor(60_000);
  await expect(page.locator(".dial-time")).toHaveText("11:01");
  await page.getByRole("button",{name:"Back to now"}).click();
  await expect(page.locator(".dial-time")).toHaveText("08:43");
});

test("website appearance persists and respects reduced motion",async({page}) => {
  await page.emulateMedia({reducedMotion:"reduce"});
  await page.goto("/");
  await page.getByRole("button",{name:"Switch to dark mode"}).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme","dark");
  await page.reload();
  await expect(page.getByRole("button",{name:"Switch to light mode"})).toBeVisible();
  await page.getByRole("button",{name:"Switch to light mode"}).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme","light");
});

test("appearance fades when view transitions are unavailable",async({page}) => {
  await page.addInitScript(() => Object.defineProperty(document,"startViewTransition",{value:undefined}));
  await page.goto("/");
  await page.getByRole("button",{name:"Switch to dark mode"}).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme","dark");
  await expect(page.getByRole("button",{name:"Switch to light mode"})).toBeVisible();
  await page.getByRole("button",{name:"Switch to light mode"}).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme","light");
});

test("screenshot tabs show matching appearances and work from the keyboard",async({page}) => {
  await page.emulateMedia({reducedMotion:"reduce"});
  await page.goto("/");
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("src",/light_screenshot/);
  await page.getByRole("tab",{name:/Make it yours/}).click();
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("alt",/light settings/);
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("src",/settings_light_screenshot/);
  await page.keyboard.press("ArrowDown");
  await expect(page.getByRole("tab",{name:/Time to focus/})).toHaveAttribute("aria-selected","true");
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("alt",/light Pomodoro/);
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("src",/pomodoro_light_screenshot/);
  await page.getByRole("button",{name:"Switch to dark mode"}).click();
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("alt",/dark Pomodoro/);
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("src",/pomodoro_screenshot/);
  await expect(page.locator(".product-caption .theme-preview-dark")).toBeVisible();
  await page.getByRole("tab",{name:/The big picture/}).click();
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("src",/dark_screenshot/);
  await page.reload();
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("src",/dark_screenshot/);
  await page.getByRole("button",{name:"Switch to light mode"}).click();
  await expect(page.getByRole("tabpanel").getByRole("img")).toHaveAttribute("src",/light_screenshot/);
});

test("docs search, mobile navigation, and adjacent chapters work",async({page},testInfo) => {
  await page.goto("/docs");
  await expect(page).toHaveURL(/\/docs\/start$/);
  if (testInfo.project.name === "mobile") await page.getByRole("button",{name:/Chapters/}).click();
  await page.getByRole("searchbox",{name:"Find a chapter"}).fill("collector");
  await expect(page.getByRole("navigation",{name:"Documentation chapters",exact:true}).getByRole("link")).toHaveCount(1);
  await page.getByRole("navigation",{name:"Documentation chapters",exact:true}).getByRole("link",{name:"The collector"}).click();
  await expect(page).toHaveURL(/\/docs\/collector$/);
  await page.getByRole("navigation",{name:"Adjacent documentation chapters"}).getByRole("link",{name:/Next.*Themes/}).click();
  await expect(page).toHaveURL(/\/docs\/appearance$/);
});

test("mobile menu closes with Escape and navigation",async({page},testInfo) => {
  test.skip(testInfo.project.name !== "mobile");
  await page.goto("/");
  await page.getByRole("button",{name:"Open menu"}).click();
  await expect(page.getByRole("navigation",{name:"Main navigation"})).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(page.getByRole("button",{name:"Open menu"})).toBeFocused();
  await page.getByRole("button",{name:"Open menu"}).click();
  await page.getByRole("navigation",{name:"Main navigation"}).getByRole("link",{name:"Docs"}).click();
  await expect(page).toHaveURL(/start$/);
  await expect(page.getByRole("button",{name:"Open menu"})).toBeVisible();
});

test("install commands copy exactly and remain selectable",async({page,context}) => {
  await context.grantPermissions(["clipboard-read","clipboard-write"]);
  await page.goto("/");
  await page.getByRole("button",{name:"Linux",exact:true}).click();
  await page.getByRole("button",{name:"Copy Quick start / Linux x86_64 commands"}).click();
  await expect(page.getByText("Copied",{exact:true})).toBeVisible();
  const copied = await page.evaluate(() => navigator.clipboard.readText());
  expect(copied).toBe(INSTALL);
  expect(copied).toBe("curl -fsSL https://gethyprtrack.vercel.app/install.sh | bash -s -- --autostart");
});

test("restricted browser storage does not break interactions",async({page}) => {
  await page.addInitScript(() => {Object.defineProperty(window,"localStorage",{get(){throw new Error("Storage unavailable");}});});
  await page.goto("/");
  await page.getByRole("button",{name:"Switch to dark mode"}).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme","dark");
});

test("unknown chapters return a useful 404 and metadata routes work",async({page,request}) => {
  const response = await page.goto("/docs/missing-chapter");
  expect(response?.status()).toBe(404);
  await expect(page.getByRole("heading",{name:/This moment got away/})).toBeVisible();
  for (const path of ["/sitemap.xml","/robots.txt","/icon.svg","/opengraph-image"]) expect((await request.get(path)).status(),path).toBe(200);
});

test("key pages and both appearances pass automated accessibility checks",async({page}) => {
  for (const path of ["/","/docs/start","/docs/shortcuts","/docs/mac","/docs/windows","/releases"]) {
    await page.goto(path);
    const results = await new AxeBuilder({page}).withTags(["wcag2a","wcag2aa","wcag21aa"]).analyze();
    expect(results.violations.map(v => ({id:v.id,nodes:v.nodes.map(n => n.target)})),path).toEqual([]);
  }
  await page.goto("/");
  await page.getByRole("button",{name:"Switch to dark mode"}).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme","dark");
  const dark = await new AxeBuilder({page}).withTags(["wcag2a","wcag2aa","wcag21aa"]).analyze();
  expect(dark.violations.map(v => ({id:v.id,nodes:v.nodes.map(n => n.target)}))).toEqual([]);
});


test("the clock uses IST even outside India and rolls over at midnight",async({browser,baseURL}) => {
  const context = await browser.newContext({baseURL,timezoneId:"America/New_York"});
  const page = await context.newPage();
  await page.clock.install({time:new Date("2026-10-08T18:29:59Z")});
  await page.clock.pauseAt(new Date("2026-10-08T18:29:59Z"));
  await page.goto("/");
  await expect(page.locator(".dial-time")).toHaveText("23:59");
  await expect(page.locator(".dial-zone")).toHaveText("IST · UTC+05:30");
  await page.clock.runFor(1000);
  await expect(page.locator(".dial-time")).toHaveText("00:00");
  await context.close();
});

test("desktop hero and app preview fit inside a laptop screen",async({page},testInfo) => {
  test.skip(testInfo.project.name !== "desktop");
  for (const [width,height] of [[1024,640],[1280,720],[1366,768],[1440,900],[1920,1080]]) {
    await page.setViewportSize({width,height});
    await page.goto("/");
    await page.evaluate(() => document.fonts.ready);
    expect(await page.locator(".hero").evaluate(el => el.getBoundingClientRect().bottom),`hero at ${width}x${height}`).toBeLessThanOrEqual(height);
    expect(await page.locator(".product-frame").evaluate(el => el.getBoundingClientRect().height),`preview at ${width}x${height}`).toBeLessThanOrEqual(height);
  }
});

test("previews are loaded before switching tabs and reuse their images",async({page}) => {
  await page.goto("/");
  const images = page.locator(".product-image");
  await expect(images).toHaveCount(6);
  await expect.poll(() => images.evaluateAll(nodes => nodes.every(node => (node as HTMLImageElement).complete && (node as HTMLImageElement).naturalWidth > 0))).toBe(true);
  const imageRequests:string[] = [];
  page.on("request",request => { if (request.resourceType() === "image") imageRequests.push(request.url()); });
  for (const title of ["Make it yours","Time to focus","The big picture"]) {
    await page.getByRole("tab",{name:new RegExp(title)}).click();
    await expect(page.getByRole("tabpanel").getByRole("img")).toBeVisible();
  }
  expect(imageRequests).toEqual([]);
});

test("the install link leads to a readable script and old handbook URLs still work", async ({page,request}) => {
  await page.goto("/");
  await page.getByRole("link",{name:"Get HyprTrack"}).click();
  await expect(page).toHaveURL(/#download$/);
  await page.getByRole("button",{name:"Linux",exact:true}).click();
  await expect(page.getByText(INSTALL,{exact:true})).toBeVisible();
  const script = await request.get("/install.sh");
  expect(script.ok()).toBe(true);
  expect(script.headers()["content-type"]).toContain("text/plain");
  expect(await script.text()).toContain("main \"$@\"");
  for (const [oldName,name] of [["getting-started","start"],["themes-and-focus","appearance"]]) {
    const res = await request.get("/docs/"+oldName,{maxRedirects:0});
    expect(res.status()).toBe(308);
    expect(res.headers().location).toContain("/docs/"+name);
  }
});

test("releases show the command, requirements and individual Linux files", async ({page, request, context}) => {
  await context.grantPermissions(["clipboard-read","clipboard-write"]);
  await page.goto("/releases");
  const latest = page.getByRole("article").first();
  await expect(latest.getByText(INSTALL, {exact:true})).toBeVisible();
  await expect(latest.getByText(/glibc/)).toBeVisible();
  await latest.getByRole("button", {name:/Copy/}).click();
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(INSTALL);
  for (const [label, path, file] of [
    ["AppImage", "/appimage", "HyprTrack.Desktop_2.4.1_amd64.AppImage"],
    ["DEB", "/deb", "HyprTrack.Desktop_2.4.1_amd64.deb"],
    ["RPM", "/rpm", "HyprTrack.Desktop-2.4.1-1.x86_64.rpm"],
    ["Checksums", "/checksums", "SHA256SUMS"],
  ]) {
    const link = latest.getByRole("link", {name:label, exact:true});
    await expect(link).toBeVisible();
    await expect(link).toHaveAttribute("href",path);
    const response = await request.get(path, {maxRedirects:0});
    expect(response.status()).toBe(307);
    expect(response.headers().location).toBe("https://github.com/wrestle-R/HyprTrack/releases/download/v2.4.1/" + file);
  }
  for (const [name, target] of [
    ["Install with curl", "/#download"],
    ["Release files", "https://github.com/wrestle-R/HyprTrack/releases/tag/v2.4.1"],
    ["Update safely", "/docs/updating"],
  ]) {
    const link = latest.getByRole("link",{name,exact:true});
    await expect(link).toHaveAttribute("href",target);
    await expect(link).toHaveCSS("border-bottom-width","1px");
    await page.keyboard.press("Tab");
    await link.focus();
    await expect(link).toBeFocused();
    await expect(link).toHaveCSS("outline-style","solid");
  }
});

test("the original landing layout leads with the day dial and explains platform availability",async({page}) => {
  await page.goto("/");
  const hero = page.locator(".hero");
  await expect(hero.getByRole("heading",{level:1})).toHaveAccessibleName("Time leaves a trace.");
  await expect(hero.getByRole("slider",{name:/Drag through a day/})).toBeVisible();
  await expect(hero.locator("em")).toHaveText("trace.");
  await expect(page.getByRole("group",{name:"Choose your operating system"}).getByRole("button")).toHaveText(["Linux","macOS","Windows"]);
  await expect(page.locator(".product-chrome")).toContainText("v2.4.1");
});

test("previous release notes can be read and closed with the keyboard",async({page}) => {
  await page.goto("/releases");
  await page.getByRole("link",{name:"Previous versions"}).click();
  await expect(page).toHaveURL(/#archive$/);
  const entry = page.locator("details").first();
  await entry.locator("summary").focus();
  await page.keyboard.press("Enter");
  const link = entry.getByRole("link",{name:"Release files"});
  await expect(link).toBeVisible();
  await expect(link).toHaveAttribute("href",/releases\/tag\/v2\.4\.0$/);
  await page.keyboard.press("Space");
  await expect(link).toBeHidden();
});

test("Mac commands carry explicit consent and link to the matching release assets", async ({page, context, request}) => {
  await context.grantPermissions(["clipboard-read","clipboard-write"]);
  expect(MAC_INSTALL).toBe("curl -fsSL https://gethyprtrack.vercel.app/install.sh | HYPRTRACK_ALLOW_UNSIGNED_MAC=1 bash -s -- --autostart");
  for (const path of ["/", "/releases", "/docs/mac"]) {
    await page.goto(path);
    if (path === "/") await page.getByRole("button",{name:"macOS",exact:true}).click();
    await expect(page.getByText(MAC_INSTALL, {exact:true})).toBeVisible();
    await expect(page.getByText(/Apple Developer ID/)).toBeVisible();
    await page.getByRole("button", {name:"Copy Mac / Apple Silicon or Intel commands"}).click();
    await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(MAC_INSTALL);
    if (path === "/") continue;
    for (const [label, href, file] of [
      ["Apple Silicon", "/mac", "HyprTrack.Desktop_2.4.1_aarch64.dmg"],
      ["Intel", "/intel", "HyprTrack.Desktop_2.4.1_x64.dmg"],
      ["Mac checksums", "/macsums", "SHA256SUMS"],
    ]) {
      await expect(page.getByRole("link", {name:label, exact:true})).toHaveAttribute("href",href);
      const response = await request.get(href, {maxRedirects:0});
      expect(response.status()).toBe(307);
      expect(response.headers().location).toBe("https://github.com/wrestle-R/HyprTrack/releases/download/macos-v2.4.1/" + file);
    }
  }
  await expect(page.locator("#login")).toContainText("After a restart");
  await expect(page.locator("#first")).toContainText("Open Anyway");
});

test("Windows setup is linked from the homepage, release and guide", async ({ page, request, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  for (const path of ["/", "/releases", "/docs/windows"]) {
    await page.goto(path);
    if (path === "/") await page.getByRole("button",{name:"Windows",exact:true}).click();
    const link = page.getByRole("link", {name:/^Windows installer/});
    await expect(link).toBeVisible();
    await expect(link).toHaveAttribute("href", "/windows");
    if (path !== "/") {
      await expect(page.getByRole("link", {name:"Windows checksums"})).toHaveAttribute("href","/windowsums");
    }
  }
  for (const [path, file] of [["/windows", "HyprTrack.Desktop_2.4.1_x64_setup.exe"], ["/windowsums", "SHA256SUMS"]]) {
    const response = await request.get(path, { maxRedirects: 0 });
    expect(response.status()).toBe(307);
    expect(response.headers().location).toBe("https://github.com/wrestle-R/HyprTrack/releases/download/windows-v2.4.1/" + file);
  }
  await expect(page.locator("#login")).toContainText("Recording is off on a fresh install");
  await expect(page.locator("#update")).toContainText("%LOCALAPPDATA%");
  const digest = await page.getByLabel("Installer SHA-256 code").textContent();
  expect(digest).toMatch(/^[a-f0-9]{64}$/);
  await page.getByRole("button", { name:"Copy Install / Windows x64 commands" }).click();
  await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(WINDOWS_INSTALL);
  expect(WINDOWS_INSTALL).toContain("https://gethyprtrack.vercel.app/windows");
  expect(WINDOWS_INSTALL).toContain(digest);
});

for (const [os, platform, ua, touches] of [
    ["Windows", "Win32", "Windows NT 10.0; Win64; x64", 0],
    ["macOS", "MacIntel", "Macintosh; Intel Mac OS X", 0],
    ["Linux", "Linux x86_64", "X11; Linux x86_64", 0],
    ["", "MacIntel", "Macintosh", 5],
    ["", "Linux armv8l", "Android; Mobile", 1],
  ] as const) {
  test(`Quick Start selects ${platform} (touch points ${touches}) and supports switching`, async ({page}) => {
    await page.addInitScript(([id, agent, count]) => {
      Object.defineProperties(navigator, {
        userAgentData: {value: undefined, configurable:true},
        platform: {value: id, configurable:true},
        userAgent: {value: agent, configurable:true},
        maxTouchPoints: {value: count, configurable:true},
      });
    }, [platform, ua, touches] as const);
    await page.goto("/#download");
    const panel = page.locator("#download");
    await expect(panel.locator(".code-block")).toHaveCount(os ? 1 : 0);
    if (os) await expect(panel.getByRole("button", {name:os, exact:true})).toHaveAttribute("aria-pressed", "true");
    await expect(panel.locator("code")).toHaveCount(os === "Linux" || os === "macOS" ? 1 : 0);
    await expect(panel.locator('a[href="/windows"]')).toHaveCount(os === "Windows" ? 1 : 0);
    await panel.getByRole("button",{name:"macOS"}).click();
    await expect(panel.locator("code")).toHaveText(MAC_INSTALL);
    await expect(panel.locator('a[href="/windows"]')).toHaveCount(0);
  });
}

test("notification feed only advertises the versions linked from Releases", async ({ request }) => {
  const { VERSION, MAC_VERSION, WINDOWS_VERSION } = await import("../lib/site");
  const response = await request.get("/updates.json");
  expect(response.ok()).toBeTruthy();
  expect(await response.json()).toEqual({ linux: VERSION, macos: MAC_VERSION, windows: WINDOWS_VERSION });
});

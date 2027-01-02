import { expect, test } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { ANDROID_SHA256, ANDROID_VERSION, INSTALL, MAC_INSTALL, MAC_VERSION, REPO, VERSION, WINDOWS_INSTALL, WINDOWS_SHA256, WINDOWS_VERSION } from "../lib/site";

const chapters = ["start","collector","appearance","mappings","shortcuts","updating","privacy","performance","mac","windows","android","connect","troubleshooting"];

test("home and every handbook chapter render without browser errors", async ({page}) => {
  const errors:string[] = [];
  page.on("pageerror",error => errors.push(error.message));
  for (const path of ["/",...chapters.map(slug => `/docs/${slug}`),"/releases"]) {
    const response = await page.goto(path);
    expect(response?.status(),path).toBe(200);
    await expect(page.locator("h1")).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),path).toBe(true);
    await expect(page.locator('a[href$=".AppImage"]')).toHaveCount(0);
    await expect(page.locator('a[href^="/connect/"], a[href*="/connect-v"]')).toHaveCount(0);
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
    for (const path of ["/","/docs/updating","/docs/collector","/docs/mac","/docs/windows","/docs/android","/docs/connect","/releases"]) {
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
  const pointer = page.locator(".dial-pointer circle");
  const live = await pointer.getAttribute("cx");
  await slider.press("Home");
  await expect(slider).toHaveAttribute("aria-valuetext",/^00:00 IST, VS Code/);
  await expect(page.locator(".dial-time")).toHaveText("00:00");
  await expect(pointer).toHaveAttribute("cx","260");
  await slider.press("End");
  await expect(page.locator(".dial-time")).toHaveText("23:59");
  await expect(pointer).not.toHaveAttribute("cx","260");
  await slider.press("ArrowLeft");
  await expect(page.locator(".dial-time")).toHaveText("23:58");
  await page.getByRole("button",{name:"Back to now"}).press("Enter");
  await expect(slider).toBeFocused();
  await expect(pointer).toHaveAttribute("cx",live!);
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

test("software WebKit switches themes without invoking native snapshots", async ({ page }) => {
  await page.addInitScript(() => {
    const match = window.matchMedia.bind(window);
    window.matchMedia = query => match(query === "(-webkit-transform-3d: 0)" ? "all" : query);
    Object.defineProperty(document, "startViewTransition", {
      value: () => { throw new Error("No compositor"); },
    });
  });
  await page.goto("/");
  await page.getByRole("button", { name: "Switch to dark mode" }).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "dark");
  await page.getByRole("button", { name: "Switch to light mode" }).click();
  await expect(page.locator("html")).toHaveAttribute("data-theme", "light");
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
  await expect(page.getByRole("article")).toHaveCount(0);
  await page.getByRole("link",{name:"Open the handbook"}).click();
  await expect(page).toHaveURL(/\/docs\/start$/);
  await page.goto("/no-such-page");
  await page.getByRole("link",{name:"Back to the day"}).click();
  await expect(page.locator("#hero-title")).toBeVisible();
  for (const path of ["/sitemap.xml","/robots.txt","/icon.svg","/opengraph-image"]) expect((await request.get(path)).status(),path).toBe(200);
});

test("key pages and both appearances pass automated accessibility checks",async({page}) => {
  for (const path of ["/","/docs/start","/docs/shortcuts","/docs/mac","/docs/windows","/docs/android","/docs/connect","/releases"]) {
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
  await expect(latest).toHaveAccessibleName("Linux v" + VERSION);
  await expect(latest).toContainText("Combined once for Overview, Insights, Applications, Dataflow and Activity");
  await expect(page.locator('details[id="v2.6.2"]')).toContainText("Mappings and Keybindings");
  await expect(page.locator('details[id="v2.6.1"]')).toContainText("graphics acceleration");
  await expect(latest).toContainText("Install & restart");
  await expect(latest.getByText(INSTALL, {exact:true})).toBeVisible();
  await expect(latest.getByText(/glibc/)).toBeVisible();
  await latest.getByRole("button", {name:/Copy/}).click();
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(INSTALL);
  for (const [label, path, file] of [
    ["AppImage", "/appimage", `HyprTrack.Desktop_${VERSION}_amd64.AppImage`],
    ["DEB", "/deb", `HyprTrack.Desktop_${VERSION}_amd64.deb`],
    ["RPM", "/rpm", `HyprTrack.Desktop-${VERSION}-1.x86_64.rpm`],
    ["Checksums", "/checksums", "SHA256SUMS"],
  ]) {
    const link = latest.getByRole("link", {name:label, exact:true});
    await expect(link).toBeVisible();
    await expect(link).toHaveAttribute("href",path);
    const response = await request.get(path, {maxRedirects:0});
    expect(response.status()).toBe(307);
    expect(response.headers().location).toBe(`https://github.com/wrestle-R/HyprTrack/releases/download/v${VERSION}/${file}`);
  }
  for (const [name, target] of [
    ["Install with curl", "/#download"],
    ["Release files", `https://github.com/wrestle-R/HyprTrack/releases/tag/v${VERSION}`],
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
  await expect(hero.getByRole("link")).toHaveText(["Get HyprTrack","Try the demo","Features"]);
  await expect(hero.getByRole("link",{name:"Try the demo"})).toHaveAttribute("href","/demo");
  await expect(hero.getByRole("link",{name:"Features"})).toHaveAttribute("href","#features");
  await expect(hero.getByRole("slider")).toHaveAccessibleDescription("Illustrative data");
  await expect(page.getByRole("group",{name:"Choose your operating system"}).getByRole("button")).toHaveText(["Linux","macOS","Windows","Android"]);
  await expect(page.locator(".product-chrome")).toContainText(`Linux / v${VERSION}`);
});

test("previous release notes can be read and closed with the keyboard",async({page}) => {
  await page.goto("/releases");
  await page.getByRole("link",{name:"Previous versions"}).click();
  await expect(page).toHaveURL(/#archive$/);
  const archive = page.locator("#archive details");
  for (const item of await archive.all()) {
    const version = await item.getAttribute("id");
    await expect(item.locator("a", {hasText: "Release files"})).toHaveAttribute("href", `${REPO}/releases/tag/${version}`);
  }
  const entry = archive.first();
  await entry.locator("summary").focus();
  await page.keyboard.press("Enter");
  const link = entry.getByRole("link",{name:"Release files"});
  await expect(link).toBeVisible();
  await expect(link).toHaveAttribute("href",/releases\/tag\/v2\.6\.2$/);
  await page.keyboard.press("Space");
  await expect(link).toBeHidden();
});

test("Mac commands carry explicit consent and link to the matching release assets", async ({page, context, request}) => {
  await context.grantPermissions(["clipboard-read","clipboard-write"]);
  expect(MAC_INSTALL).toBe("curl -fsSL https://gethyprtrack.vercel.app/install.sh | HYPRTRACK_ALLOW_UNSIGNED_MAC=1 bash -s -- --autostart");
  for (const path of ["/", "/releases", "/docs/mac"]) {
    await page.goto(path);
    if (path === "/") await page.getByRole("button",{name:"macOS",exact:true}).click();
    const mac = path === "/releases"
      ? page.getByRole("article", { name: "macOS v" + MAC_VERSION, exact: true })
      : page;
    await expect(mac.getByText(MAC_INSTALL, {exact:true})).toBeVisible();
    await expect(mac.getByText(/Apple Developer ID/)).toBeVisible();
    await mac.getByRole("button", {name:"Copy Mac / Apple Silicon or Intel commands"}).click();
    await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(MAC_INSTALL);
    if (path === "/") continue;
    for (const [label, href, file] of [
      ["Apple Silicon", "/mac", `HyprTrack.Desktop_${MAC_VERSION}_aarch64.dmg`],
      ["Intel", "/intel", `HyprTrack.Desktop_${MAC_VERSION}_x64.dmg`],
      ["Mac checksums", "/macsums", "SHA256SUMS"],
    ]) {
      await expect(mac.getByRole("link", {name:label, exact:true})).toHaveAttribute("href",href);
      const response = await request.get(href, {maxRedirects:0});
      expect(response.status()).toBe(307);
      expect(response.headers().location).toBe(`https://github.com/wrestle-R/HyprTrack/releases/download/macos-v${MAC_VERSION}/${file}`);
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
  for (const [path, file] of [["/windows", `HyprTrack.Desktop_${WINDOWS_VERSION}_x64_setup.exe`], ["/windowsums", "SHA256SUMS"]]) {
    const response = await request.get(path, { maxRedirects: 0 });
    expect(response.status()).toBe(307);
    expect(response.headers().location).toBe(`https://github.com/wrestle-R/HyprTrack/releases/download/windows-v${WINDOWS_VERSION}/${file}`);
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
    ["Android", "Linux armv8l", "Android; Mobile", 1],
    ["Android", "Linux aarch64", "Android; Tablet", 5],
    ["", "Linux aarch64", "X11; Linux aarch64", 0],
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
    const versions = { Linux: VERSION, macOS: MAC_VERSION, Windows: WINDOWS_VERSION, Android: ANDROID_VERSION };
    await expect(page.locator(".hero-platform")).toHaveText(os ? `${os} v${versions[os]} · Free` : "Free on desktop and Android");
    const panel = page.locator("#download");
    await expect(panel.locator(".code-block")).toHaveCount(os ? 1 : 0);
    if (os) await expect(panel.getByRole("button", {name:os, exact:true})).toHaveAttribute("aria-pressed", "true");
    await expect(panel.locator("code")).toHaveCount(os === "Linux" || os === "macOS" ? 1 : 0);
    await expect(panel.locator('a[href="/windows"]')).toHaveCount(os === "Windows" ? 1 : 0);
    await expect(panel.locator('a[href="/android"]')).toHaveCount(os === "Android" ? 1 : 0);
    await expect(panel.getByRole("link",{name:"Pair your devices"})).toHaveAttribute("href","/docs/connect");
    await panel.getByRole("button",{name:"macOS"}).click();
    await expect(panel.locator("code")).toHaveText(MAC_INSTALL);
    await expect(panel.locator('a[href="/windows"]')).toHaveCount(0);
  });
}

test("notification feed only advertises the versions linked from Releases", async ({ request }) => {
  const response = await request.get("/updates.json");
  expect(response.ok()).toBeTruthy();
  expect(await response.json()).toEqual({ linux: VERSION, macos: MAC_VERSION, windows: WINDOWS_VERSION });
});

test("the navigation follows the menu trigger and stays in flow", async ({page}) => {
  await page.emulateMedia({reducedMotion:"reduce"});
  const header = page.getByRole("banner");
  const menu = header.getByRole("navigation", {name:"Main navigation"});
  const toggle = header.getByRole("button", {name:/menu/i});
  for (const width of [320,390,680]) {
    await page.setViewportSize({width,height:640});
    await page.goto("/");
    await expect(page.locator(".dial-time")).not.toHaveText("--:--");
    await toggle.press("Enter");
    await expect(menu).toBeVisible();
    const links = menu.getByRole("link");
    await expect(links).toHaveText(["Features","Docs","Releases","GitHub repository","Install"]);
    expect(await menu.evaluate(el => el.getBoundingClientRect().bottom <= document.querySelector("main")!.getBoundingClientRect().top)).toBe(true);
    for (let i=0; i<5; i++) {
      await page.keyboard.press("Tab");
      await expect(links.nth(i)).toBeFocused();
      await expect(links.nth(i)).toBeInViewport();
      await expect(links.nth(i)).toHaveCSS("outline-style","solid");
    }
    for (let i=3; i>=0; i--) {
      await page.keyboard.press("Shift+Tab");
      await expect(links.nth(i)).toBeFocused();
    }
    await page.keyboard.press("Shift+Tab");
    await expect(toggle).toBeFocused();
    await page.keyboard.press("Tab");
    await page.keyboard.press("Escape");
    await expect(toggle).toBeFocused();
    await expect(menu).toBeHidden();
    await page.keyboard.press("Tab");
    await expect(page.getByRole("link",{name:"Get HyprTrack"})).toBeFocused();
    await toggle.press("Space");
    await links.last().press("Tab");
    await expect(menu).toBeHidden();
    await expect(page.getByRole("link",{name:"Get HyprTrack"})).toBeFocused();
    await toggle.press("Enter");
    await menu.getByRole("link",{name:"Install"}).press("Enter");
    await expect(page).toHaveURL(/#download$/);
    await expect(menu).toBeHidden();
    await expect(page.getByRole("group",{name:"Choose your operating system"})).toBeInViewport();
  }
  for (const width of [681,768]) {
    await page.setViewportSize({width,height:720});
    await page.goto("/releases");
    await expect(toggle).toBeHidden();
    await expect(menu.getByRole("link")).toHaveText(["Features","Docs","Releases","GitHub repository"]);
    await expect(menu.getByRole("link",{name:"Releases"})).toHaveAttribute("aria-current","page");
    await expect(header.getByRole("link",{name:"Install"})).toBeVisible();
    expect(await header.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
  }
});

test("the two-line headline, dial and sample note fit the phone gutters",async({page}) => {
  await page.clock.setFixedTime(new Date("2026-12-31T22:15:00Z"));
  await page.emulateMedia({reducedMotion:"reduce"});
  for (const width of [320,360,375,390,412]) {
    await page.setViewportSize({width,height:844});
    await page.goto("/");
    await page.evaluate(() => document.fonts.ready);
    const slider = page.getByRole("slider");
    await expect(page.locator(".dial-time")).not.toHaveText("--:--");
    const trackTop = await slider.evaluate(el => el.getBoundingClientRect().top + scrollY);
    await slider.press("Home");
    await expect(page.getByRole("button",{name:"Back to now"})).toBeVisible();
    expect(await slider.evaluate(el => el.getBoundingClientRect().top + scrollY)).toBeCloseTo(trackTop,0);
    const geometry = await page.locator(".hero").evaluate(hero => {
      const shell = hero.getBoundingClientRect();
      const range = document.createRange();
      range.selectNodeContents(hero.querySelector("h1")!.firstChild!);
      const line = range.getBoundingClientRect();
      const dial = hero.querySelector(".day-dial")!.getBoundingClientRect();
      const note = hero.querySelector(".scrubber-caption .mono")!;
      const inside = Array.from(hero.querySelectorAll(".hero-copy,.dial-hour,.scrubber-caption > *")).every(n => {
        const rect = n.getBoundingClientRect();
        return rect.left >= shell.left - 1 && rect.right <= shell.right + 1;
      });
      return {lines:range.getClientRects().length, overrun:line.right-shell.right,
        center:Math.abs(dial.left+dial.width/2-shell.left-shell.width/2), inside,
        noteLines:note.getBoundingClientRect().height/parseFloat(getComputedStyle(note).lineHeight)};
    });
    expect(geometry.lines).toBe(1);
    expect(Math.abs(geometry.overrun), width+"px").toBeLessThanOrEqual(1);
    expect(geometry.center).toBeLessThanOrEqual(1);
    expect(geometry.inside).toBe(true);
    expect(geometry.noteLines).toBeLessThanOrEqual(1.05);
  }
});

test("all previews enlarge in the selected theme and return focus",async({page}) => {
  await page.emulateMedia({reducedMotion:"reduce"});
  await page.goto("/");
  const panel = page.getByRole("tabpanel");
  const expand = page.getByRole("button",{name:"View full size"});
  const dialog = page.getByRole("dialog");
  const first = page.getByRole("tab",{name:/The big picture/});
  await expect(page.getByRole("link",{name:"Try the interactive demo"})).toHaveAttribute("href","/demo");
  await expect(panel.getByRole("img")).toHaveAttribute("alt",/Your screen time.*internet usage/);
  const height = await panel.evaluate(el => el.getBoundingClientRect().height);
  for (const theme of ["light","dark"]) {
    if (theme === "dark") await page.getByRole("button",{name:"Switch to dark mode"}).click();
    await first.press("Home");
    for (const title of ["Overview","Settings","Pomodoro"]) {
      if (title !== "Overview") await page.keyboard.press("ArrowRight");
      await expect(panel).toContainText(title);
      expect(await panel.evaluate(el => el.getBoundingClientRect().height)).toBeCloseTo(height,0);
      const thumbnail = panel.getByRole("img");
      await expect(thumbnail).toHaveAttribute("alt",new RegExp("HyprTrack "+theme));
      await page.keyboard.press("Tab");
      await expect(expand).toBeFocused();
      await page.keyboard.press("Enter");
      await expect(dialog).toHaveAccessibleName(new RegExp(title));
      const full = dialog.getByRole("img");
      await expect(full).toHaveAttribute("alt",(await thumbnail.getAttribute("alt"))!);
      await expect.poll(() => full.evaluate(el => (el as HTMLImageElement).naturalWidth)).toBeGreaterThan(1000);
      expect(await full.evaluate(el => (el as HTMLImageElement).naturalWidth === el.clientWidth)).toBe(true);
      await expect(dialog.getByRole("button",{name:"Close"})).toBeInViewport();
      if (title === "Overview") await dialog.getByRole("button",{name:"Close"}).press("Enter");
      else await page.keyboard.press("Escape");
      await expect(dialog).toBeHidden();
      await expect(expand).toBeFocused();
      await page.keyboard.press("Shift+Tab");
      await expect(page.getByRole("tab",{selected:true})).toBeFocused();
    }
  }
});

test("phone installers keep warnings, commands and related links in reading order",async({page,context}) => {
  await context.grantPermissions(["clipboard-read","clipboard-write"]);
  await page.emulateMedia({reducedMotion:"reduce"});
  const panel = page.locator("#download");
  for (const width of [320,390]) {
    await page.setViewportSize({width,height:844});
    await page.goto("/#download");
    await page.evaluate(() => document.fonts.ready);
    const gap = await page.locator(".feature-notes").evaluate(el =>
      document.querySelector(".install-copy")!.getBoundingClientRect().top - el.getBoundingClientRect().bottom);
    expect(gap).toBeGreaterThanOrEqual(56);
    expect(gap).toBeLessThanOrEqual(72);
    for (const platform of ["Linux","macOS","Windows","Android"]) {
      const option = panel.getByRole("button",{name:platform,exact:true});
      await option.click();
      await expect(option).toHaveAttribute("aria-pressed","true");
      await expect(panel.getByRole("button",{pressed:true})).toHaveCount(1);
      expect(await panel.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
      expect(await panel.locator(".platform-content p").evaluate(el =>
        el.getBoundingClientRect().bottom <= el.nextElementSibling!.getBoundingClientRect().top)).toBe(true);
      if (platform === "Android" || platform === "Windows") {
        await expect(panel.getByRole("button",{name:/Copy/})).toHaveCount(0);
        await expect(panel.locator(".install-file a")).toHaveAttribute("href",platform === "Android" ? "/android" : "/windows");
        continue;
      }
      const expected = platform === "Linux" ? INSTALL : MAC_INSTALL;
      const command = panel.locator("pre");
      expect(await command.textContent()).toBe(expected);
      expect(await command.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
      if (platform === "macOS") {
        await expect(panel.getByRole("link",{name:"first launch steps"})).toHaveAttribute("href","/docs/mac");
      }
      const copy = panel.getByRole("button",{name:/Copy/});
      await expect(copy).toBeInViewport({ratio:1});
      await copy.press("Enter");
      await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(expected);
    }
  }
  const links = page.getByRole("contentinfo").getByRole("link");
  await expect(links).toHaveText(["HyprTrack.","Docs","Your data","Releases","GitHub","MIT License"]);
  await links.first().focus();
  for (let i=1;i<6;i++) {
    await page.keyboard.press("Tab");
    await expect(links.nth(i)).toBeFocused();
  }
});

test("installer flags stay visible and selectable when clipboard access is denied", async ({page}) => {
  await page.addInitScript(() => {
    navigator.clipboard.writeText = async () => { throw new DOMException("Denied", "NotAllowedError"); };
  });
  await page.goto("/#download");
  const panel = page.locator("#download");
  for (const width of [320, 390, 1366]) {
    await page.setViewportSize({width, height:844});
    for (const [platform, command] of [["Linux", INSTALL], ["macOS", MAC_INSTALL]]) {
      await panel.getByRole("button", {name:platform, exact:true}).click();
      expect(await panel.locator("pre").evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
      await panel.getByRole("button", {name:/Copy/}).press("Enter");
      await expect(panel.getByText("Select & copy")).toBeVisible();
      expect(await page.evaluate(() => window.getSelection()?.toString())).toBe(command);
    }
  }
});

test("Android links reach matching signed release assets, setup and pairing", async ({page,request}) => {
  await page.goto("/");
  await page.getByRole("button",{name:"Android",exact:true}).click();
  const install = page.locator("#download");
  await expect(install).toContainText("Android 10");
  await expect(install).toContainText("v"+ANDROID_VERSION);
  await expect(install.getByRole("link",{name:"Download Android APK"})).toHaveAttribute("href","/android");
  await expect(install.getByRole("link",{name:"APK checksum"})).toHaveAttribute("href","/androidsum");
  await install.getByRole("link",{name:"Android setup"}).click();
  await expect(page).toHaveURL(/\/docs\/android$/);
  await expect(page.locator(".doc-facts")).toContainText("Android 10+");
  await page.goto("/releases");
  const android = page.getByRole("article",{name:"Android v"+ANDROID_VERSION});
  await expect(android).toContainText("arm64-v8a, armeabi-v7a, x86_64");
  for (const [name,path,suffix] of [["Android APK","/android","apk"],["APK checksum","/androidsum","apk.sha256"]]) {
    await expect(android.getByRole("link",{name,exact:true})).toHaveAttribute("href",path);
    const response = await request.get(path,{maxRedirects:0});
    expect(response.status()).toBe(307);
    expect(response.headers().location).toBe(`https://github.com/wrestle-R/HyprTrack/releases/download/android-v${ANDROID_VERSION}/HyprTrack-${ANDROID_VERSION}.${suffix}`);
  }
  expect(ANDROID_SHA256).toMatch(/^[a-f0-9]{64}$/);
  await expect(android.getByLabel("APK SHA-256 code")).toHaveText(ANDROID_SHA256);
  await android.getByRole("link",{name:/pair your devices/i}).click();
  await expect(page).toHaveURL(/\/docs\/connect$/);
  await expect(page.locator(".doc-facts span")).toHaveText(["Desktop v2.7.0+", "Android v"+ANDROID_VERSION]);
});

test("each handbook chapter identifies the platforms and applicable versions", async ({page}) => {
  const desktop = "Linux, macOS and Windows";
  const coverage: Record<string, [string[], string?]> = {
    start: [["Linux x86_64", "Desktop v" + VERSION], VERSION],
    collector: [["Linux x86_64", "Desktop v" + VERSION], VERSION],
    mac: [["Apple Silicon", "Intel", "Desktop v" + MAC_VERSION], MAC_VERSION],
    windows: [["Windows x64", "Desktop v" + WINDOWS_VERSION], WINDOWS_VERSION],
    android: [["Android 10+", "App v" + ANDROID_VERSION], ANDROID_VERSION],
    connect: [["Desktop v2.7.0+", "Android v" + ANDROID_VERSION]],
    appearance: [["Covers", desktop]],
    mappings: [["Covers", desktop]],
    shortcuts: [["Covers", desktop]],
    updating: [["Covers", "Linux steps and links for macOS, Windows and Android"]],
    privacy: [["Covers", desktop]],
    performance: [["Covers", "Linux, macOS and Android"]],
    troubleshooting: [["Covers", desktop]],
  };
  for (const slug of chapters) {
    const [facts, version] = coverage[slug];
    await page.goto("/docs/" + slug);
    await expect(page.locator(".doc-facts span")).toHaveText(facts);
    await expect(page.locator(".docs-sidebar-version")).toHaveText(version ? "Handbook for v" + version : "All releases");
  }
  await page.goto("/docs/appearance");
  await expect(page.getByRole("link", {name:"update to 2.6.1 or later"})).toHaveAttribute("href","/docs/updating");
});

test("the whole checksum fits a phone and copies without spaces or newlines", async ({page, context}) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  for (const [path, label, expected] of [
    ["/releases#android", "APK SHA-256", ANDROID_SHA256],
    ["/docs/windows", "Installer SHA-256", WINDOWS_SHA256],
  ]) {
    await page.goto(path);
    await page.evaluate(() => document.fonts.ready);
    const digest = page.getByLabel(label + " code");
    await expect(digest).toHaveText(expected);
    for (const width of [320, 390, 768, 1440]) {
      await page.setViewportSize({width, height:844});
      await expect(digest).toBeVisible();
      expect(await digest.evaluate(el => el.scrollWidth <= el.clientWidth), label + " at " + width).toBe(true);
    }
    await page.setViewportSize({width:320, height:700});
    await page.getByRole("button", { name: "Copy " + label, exact: true }).click();
    await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(expected);
  }
});

test("legacy download links go to the built-in pairing guide", async ({request}) => {
  for (const path of ["/connect", "/connect/linux", "/connect/mac", "/connect/intel", "/connect/windows", "/connect/checksums"]) {
    const response = await request.get(path, {maxRedirects:0});
    expect(response.status(), path).toBe(308);
    expect(response.headers().location, path).toBe("/docs/connect");
  }
});

test("the four platform releases point to the same pairing guide", async ({page}) => {
  await page.goto("/releases#connect");
  await expect(page.locator("#connect")).toBeInViewport();
  await expect(page.getByRole("navigation", {name:"Jump to platform"}).getByRole("link"))
    .toHaveText(["Linux", "macOS", "Windows", "Android"]);
  await expect(page.getByRole("article")).toHaveCount(4);
  for (const article of await page.getByRole("article").all()) {
    await expect(article.locator('a[href="/docs/connect"]')).toBeVisible();
  }
});

test("platform jumps reach version headings and the long archive row keeps focus",async({page}) => {
  await page.emulateMedia({reducedMotion:"reduce"});
  for (const width of [320,1440]) {
    await page.setViewportSize({width,height:900});
    await page.goto("/releases");
    const jumps = page.getByRole("navigation",{name:"Jump to platform"});
    for (const platform of ["Linux","macOS","Windows","Android"]) {
      await jumps.getByRole("link",{name:platform}).press("Enter");
      const article = page.getByRole("article",{name:new RegExp("^"+platform+" v")});
      await expect(article.getByRole("heading",{level:2})).toBeInViewport({ratio:1});
      await expect(article.getByRole("link",{name:/checksum/i})).toBeVisible();
    }
    const row = page.locator('details[id="v2.1.0"]');
    const summary = row.locator("summary");
    await summary.press("Enter");
    await expect(row.locator(".release-notes")).toBeVisible();
    await page.keyboard.press("Space");
    await expect(row.locator(".release-notes")).toBeHidden();
    await expect(summary).toBeFocused();
  }
});

test("chapter search trims, resets, matches aliases and returns to the article",async({page},testInfo) => {
  await page.emulateMedia({reducedMotion:"reduce"});
  await page.goto("/docs");
  await expect(page).toHaveURL(/\/docs\/start$/);
  const mobile = testInfo.project.name === "mobile";
  const chaptersButton = page.getByRole("button",{name:/Chapters/});
  if (mobile) await chaptersButton.click();
  const search = page.getByRole("searchbox",{name:"Find a chapter"});
  const nav = page.getByRole("navigation",{name:"Documentation chapters",exact:true});
  await expect(search).toHaveAttribute("placeholder","Find a chapter");
  await search.fill("  ");
  await expect(nav.getByRole("link")).toHaveCount(chapters.length);
  await search.fill("xyzzy");
  await expect(nav.getByRole("link")).toHaveCount(0);
  await expect(page.getByRole("status")).toContainText("No matching chapter");
  await search.press("Tab");
  const clear = page.getByRole("button",{name:"Clear chapter search"});
  await expect(clear).toBeFocused();
  await page.keyboard.press("Enter");
  await expect(search).toBeFocused();
  await expect(search).toHaveValue("");
  await expect(nav.getByRole("link")).toHaveCount(chapters.length);
  for (const [term,slug] of [["  BACKUP ","updating"],["autostart","collector"],["QR code","connect"]]) {
    await search.fill(term);
    const result = nav.getByRole("link");
    await expect(result).toHaveCount(1);
    await expect(result).toHaveAttribute("href","/docs/"+slug);
    await result.press("Enter");
    await expect(page).toHaveURL(new RegExp("/docs/"+slug+"$"));
    if (mobile) {
      await expect(nav).toBeHidden();
      const title = page.getByRole("heading",{level:1});
      await expect(title).toBeFocused();
      await expect(title).toBeInViewport({ratio:1});
      await chaptersButton.click();
    }
    await expect(search).toHaveValue("");
    await expect(nav.locator('[aria-current="page"]')).toHaveAttribute("href","/docs/"+slug);
  }
  await page.goto("/docs/mac#update");
  await expect(page.locator("#update h2")).toBeInViewport({ratio:1});
});

test("all handbook links stay reachable on a short laptop screen",async({page}) => {
  await page.emulateMedia({reducedMotion:"reduce"});
  await page.setViewportSize({width:1024,height:580});
  await page.goto("/docs/start");
  await page.getByRole("searchbox").focus();
  const sidebar = page.getByRole("complementary");
  const links = sidebar.getByRole("link");
  await expect(links).toHaveCount(chapters.length+1);
  for (const link of await links.all()) {
    await page.keyboard.press("Tab");
    await expect(link).toBeFocused();
    await expect(link).toBeInViewport({ratio:1});
  }
});

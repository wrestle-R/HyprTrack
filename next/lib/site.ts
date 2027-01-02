export const VERSION = "2.7.0";
export const WINDOWS_VERSION = "2.7.0";
export const MAC_VERSION = "2.7.0";
export const ANDROID_VERSION = "1.4.0";
export const PLATFORM_VERSIONS = {
  linux: VERSION,
  mac: MAC_VERSION,
  windows: WINDOWS_VERSION,
  android: ANDROID_VERSION,
};
export const REPO = "https://github.com/wrestle-R/HyprTrack";
export const RELEASE = `${REPO}/releases/tag/v${VERSION}`;
export const ANDROID_RELEASE = `${REPO}/releases/tag/android-v${ANDROID_VERSION}`;
export const ANDROID_SHA256 = "4e729956948cb3ce3e7a3fb5ae1e5693683171c44b20ce8e3397e2a12ba23735";
export const ANDROID_FILES = [
  { label: "Android APK", path: "/android", file: `HyprTrack-${ANDROID_VERSION}.apk` },
  { label: "APK checksum", path: "/androidsum", file: `HyprTrack-${ANDROID_VERSION}.apk.sha256` },
] as const;
export const LINUX_FILES = [
  { label: "AppImage", path: "/appimage", file: `HyprTrack.Desktop_${VERSION}_amd64.AppImage` },
  { label: "DEB", path: "/deb", file: `HyprTrack.Desktop_${VERSION}_amd64.deb` },
  { label: "RPM", path: "/rpm", file: `HyprTrack.Desktop-${VERSION}-1.x86_64.rpm` },
  { label: "Checksums", path: "/checksums", file: "SHA256SUMS" },
] as const;
export const MAC_FILES = [
  { label: "Apple Silicon", path: "/mac", file: `HyprTrack.Desktop_${MAC_VERSION}_aarch64.dmg` },
  { label: "Intel", path: "/intel", file: `HyprTrack.Desktop_${MAC_VERSION}_x64.dmg` },
  { label: "Mac checksums", path: "/macsums", file: "SHA256SUMS" },
] as const;
export const WINDOWS_FILES = [
  { label: "Windows installer", path: "/windows", file: `HyprTrack.Desktop_${WINDOWS_VERSION}_x64_setup.exe` },
  { label: "Windows checksums", path: "/windowsums", file: "SHA256SUMS" },
] as const;
export const SITE_URL = "https://gethyprtrack.vercel.app";
export const INSTALL = `curl -fsSL ${SITE_URL}/install.sh | bash -s -- --autostart`;

export const MAC_INSTALL = `curl -fsSL ${SITE_URL}/install.sh | HYPRTRACK_ALLOW_UNSIGNED_MAC=1 bash -s -- --autostart`;

// Pin the verified setup digest here when updating the Windows download.
export const WINDOWS_SHA256 = "23e033a5134c3d9a5848981e64beac6125a2830cf9b43c66838cf29e1288ccc1";
export const WINDOWS_INSTALL = `& {
  $ErrorActionPreference = 'Stop'
  $setup = Join-Path $env:TEMP ([guid]::NewGuid().ToString() + '.exe')
  try {
    Invoke-WebRequest -UseBasicParsing ${SITE_URL}/windows -OutFile $setup
    $expected = '${WINDOWS_SHA256}'
    if ((Get-FileHash $setup -Algorithm SHA256).Hash -ne $expected) {
      throw 'HyprTrack checksum mismatch. Setup stopped.'
    }
    Start-Process -FilePath $setup -Wait
  } finally {
    Remove-Item -LiteralPath $setup -ErrorAction SilentlyContinue
  }
}`;

export const DOCS = [
  { slug: "start", title: "Getting started", description: "Install HyprTrack on Linux and check that your first session appears." },
  { slug: "collector", title: "The collector", description: "Set up automatic recording, check permissions and confirm the recorder is running." },
  { slug: "appearance", title: "Themes & focus", description: "Set your display preferences and use the focus timer." },
  { slug: "mappings", title: "App mappings", description: "Group apps and window titles under the names you use." },
  { slug: "shortcuts", title: "Keyboard shortcuts", description: "Navigate the dashboard and change your shortcuts." },
  { slug: "updating", title: "Updating safely", description: "Back up your database, replace the app and check your history." },
  { slug: "privacy", title: "Your data", description: "Where it lives, what it contains, and how to inspect it." },
  { slug: "performance", title: "Background usage", description: "Measured memory and CPU costs, and how to check your own machine." },
  { slug: "mac", title: "Mac setup", description: "Choose the right build for your Mac, check the download and set up recording at login." },
  { slug: "windows", title: "Windows setup", description: "Install HyprTrack for your Windows account and choose whether to record at sign-in." },
  { slug: "android", title: "Android setup", description: "Install the signed app, choose what your phone records and add a home screen widget." },
  { slug: "connect", title: "Pair your devices", description: "Pair by QR or code, check offline reports and see how much data sharing uses." },
  { slug: "troubleshooting", title: "Troubleshooting", description: "Resolve startup, recording and launcher issues." },
] as const;

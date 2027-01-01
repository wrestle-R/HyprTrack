import type { NextConfig } from "next";
import { ANDROID_FILES, ANDROID_VERSION, CONNECT_FILES, CONNECT_VERSION, LINUX_FILES, MAC_FILES, MAC_VERSION, REPO, VERSION, WINDOWS_FILES, WINDOWS_VERSION } from "./lib/site";

const nextConfig: NextConfig = {
  poweredByHeader: false,
  async rewrites() {
    return [{ source: "/demo", destination: "/play/index.html" }];
  },
  async redirects() {
    return [
      ...ANDROID_FILES.map(({path, file}) => ({
        source: path,
        destination: `${REPO}/releases/download/android-v${ANDROID_VERSION}/${file}`,
        permanent: false,
      })),
      ...CONNECT_FILES.map(({path, file}) => ({
        source: path,
        destination: `${REPO}/releases/download/connect-v${CONNECT_VERSION}/${file}`,
        permanent: false,
      })),
      ...LINUX_FILES.map(({path, file}) => ({
        source: path,
        destination: `${REPO}/releases/download/v${VERSION}/${file}`,
        permanent: false,
      })),
      ...MAC_FILES.map(({path, file}) => ({
        source: path,
        destination: `${REPO}/releases/download/macos-v${MAC_VERSION}/${file}`,
        permanent: false,
      })),
      ...WINDOWS_FILES.map(({path, file}) => ({
        source: path,
        destination: `${REPO}/releases/download/windows-v${WINDOWS_VERSION}/${file}`,
        permanent: false,
      })),
      { source: "/docs/getting-started", destination: "/docs/start", permanent: true },
      { source: "/docs/themes-and-focus", destination: "/docs/appearance", permanent: true },
    ];
  },
  async headers() {
    return [{
      source: "/install.sh",
      headers: [
        { key: "Content-Type", value: "text/plain; charset=utf-8" },
        { key: "Cache-Control", value: "public, max-age=0, must-revalidate" },
      ],
    }, {
      source: "/:path*",
      headers: [
        { key: "X-Content-Type-Options", value: "nosniff" },
        { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
        { key: "Permissions-Policy", value: "camera=(), microphone=(), geolocation=()" },
        { key: "X-Frame-Options", value: "DENY" },
      ],
    }];
  },
};
export default nextConfig;

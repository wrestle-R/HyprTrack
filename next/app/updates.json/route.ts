import { MAC_VERSION, VERSION, WINDOWS_VERSION } from "@/lib/site";

export const dynamic = "force-static";

export function GET() {
  return Response.json({ linux: VERSION, macos: MAC_VERSION, windows: WINDOWS_VERSION });
}

import type { ReactNode } from "react";
import Link from "next/link";
import { CodeBlock } from "../code-block";

export const database = "~/.local/bin/hyprtrack/collector/hyprtrack.db";
export const preferences = "~/.local/share/com.hyprtrack.desktop";
export const macData = "~/Library/Application Support/com.hyprtrack.desktop";
export const windowsDatabase = "%LOCALAPPDATA%\\com.hyprtrack.desktop\\hyprtrack.db";

export function Section({ number, title, id, children }: {
  number: string;
  title: string;
  id: string;
  children: ReactNode;
}) {
  return <section className="doc-section handbook-section" id={id} tabIndex={-1}>
    <h2><span aria-hidden="true">{number}</span>{title}</h2>
    {children}
  </section>;
}

export function Platforms({ update = false }: { update?: boolean }) {
  const suffix = update ? "#update" : "";
  return <nav className="handbook-links" aria-label={update ? "Update by platform" : "Setup by platform"}>
    <a href={update ? "#backup" : "#requirements"} aria-current="page">Linux</a>
    <Link href={`/docs/mac${suffix}`}>Mac</Link>
    <Link href={`/docs/windows${suffix}`}>Windows</Link>
    <Link href={`/docs/android${suffix}`}>Android</Link>
  </nav>;
}

export function Command({ label, code, children }: {
  label: string;
  code: string;
  children: ReactNode;
}) {
  return <div className="handbook-command">
    <CodeBlock label={label} code={code} />
    <p>{children}</p>
  </div>;
}

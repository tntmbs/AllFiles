import { z } from "zod";
import type { EditResult } from "./schema";

/**
 * Edits as numbered changes. The model sees the file with a number in front of every line, paragraph or row and
 * answers only with the parts that change; the server puts them into the file it was sent. The app gets the
 * complete result, the same as before, so every app version works with it.
 */
export type NumberedFile =
  | { format: "text"; items: string[] }
  | { format: "paragraphs"; items: string[]; keepCount?: boolean }
  | { format: "table"; items: string[][] };

interface FileContent {
  format: "text" | "paragraphs" | "table";
  text?: string;
  paragraphs?: string[];
  table?: string[][];
  keepCount?: boolean;
}

export function numbered(f: FileContent): NumberedFile {
  if (f.format === "text") return { format: "text", items: (f.text ?? "").split("\n") };
  if (f.format === "paragraphs") return { format: "paragraphs", items: f.paragraphs ?? [], keepCount: f.keepCount };
  return { format: "table", items: f.table ?? [] };
}

/** The file as the model sees it: "12| line". Paragraphs and rows are JSON, as they can hold line breaks. */
export function showNumbered(f: NumberedFile, gaps: number[] = []): string {
  const out = f.items.map((item: string | string[], i: number) =>
    `${gaps.includes(i) ? "[…]\n" : ""}${i + 1}| ${f.format === "text" ? item : JSON.stringify(item)}`);
  if (gaps.includes(f.items.length)) out.push("[…]");
  return out.join("\n");
}

const Cell = z.union([z.string(), z.number(), z.boolean(), z.null()]).transform((v) => (v === null ? "" : String(v)));
const Changes = z.object({
  changes: z.array(z.union([
    z.object({ from: z.number().int(), to: z.number().int().optional(), with: z.array(z.unknown()) }),
    z.object({ after: z.number().int(), with: z.array(z.unknown()) }),
  ])),
});

/** Puts [json]'s changes into the file. Null when they don't fit it (then nothing may be changed). */
export function applyChanges(json: unknown, f: NumberedFile): EditResult | null {
  const parsed = Changes.safeParse(json);
  if (!parsed.success) return null;
  const n = f.items.length;
  const item = f.format === "table" ? z.array(Cell) : z.string();
  const spans: { start: number; end: number; items: (string | string[])[] }[] = [];
  for (const c of parsed.data.changes) {
    const items = z.array(item).safeParse(c.with);
    if (!items.success) return null;
    // Zero-based, end not included; an insertion is an empty span.
    const start = "after" in c ? c.after : c.from - 1;
    const end = "after" in c ? c.after : (c.to ?? c.from);
    if (start < 0 || end > n || start > end || (!("after" in c) && start === end)) return null;
    if ("keepCount" in f && f.keepCount && items.data.length !== end - start) return null;
    spans.push({ start, end, items: items.data as (string | string[])[] });
  }
  spans.sort((a, b) => a.start - b.start || a.end - b.end);
  const out: (string | string[])[] = [];
  let at = 0;
  for (const s of spans) {
    if (s.start < at) return null; // two changes to the same place
    for (let i = at; i < s.start; i++) out.push(f.items[i]);
    for (const x of s.items) out.push(x); // not push(...): that fails on very long lists
    at = s.end;
  }
  for (let i = at; i < n; i++) out.push(f.items[i]);
  if (f.format === "text") return { format: "text", text: (out as string[]).join("\n") };
  if (f.format === "paragraphs") return { format: "paragraphs", paragraphs: out as string[] };
  return { format: "table", table: out as string[][] };
}

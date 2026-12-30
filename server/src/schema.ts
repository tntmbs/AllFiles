import { z } from "zod";

/**
 * What the app sends. The file is turned into one of three simple shapes:
 *  - "text":       the whole file as text (txt, md, code, html, json...)
 *  - "paragraphs": a list of paragraphs (Word documents, PowerPoint text boxes)
 *  - "table":      rows of cells (CSV, Excel sheets)
 * The answer uses the same shape.
 */
export const EditRequest = z.object({
  format: z.enum(["text", "paragraphs", "table"]),
  instruction: z.string().trim().min(1).max(1000),
  fileName: z.string().max(200).optional(),
  language: z.enum(["he", "en"]).optional(),
  text: z.string().optional(),
  paragraphs: z.array(z.string()).max(5000).optional(),
  table: z.array(z.array(z.string()).max(200)).max(5000).optional(),
  /** For "paragraphs" from PowerPoint: the number of paragraphs must stay the same. */
  keepCount: z.boolean().optional(),
}).superRefine((r, ctx) => {
  const present = r.format === "text" ? r.text !== undefined
    : r.format === "paragraphs" ? r.paragraphs !== undefined
    : r.table !== undefined;
  if (!present) ctx.addIssue({ code: "custom", message: `missing ${r.format}` });
});
export type EditRequest = z.infer<typeof EditRequest>;

/** What every AI provider must return (we ask for JSON and check it). */
export const TextResult = z.object({ text: z.string() });
export const ParagraphsResult = z.object({ paragraphs: z.array(z.string()) });
export const TableResult = z.object({ table: z.array(z.array(z.string())) });

export type EditResult =
  | { format: "text"; text: string }
  | { format: "paragraphs"; paragraphs: string[] }
  | { format: "table"; table: string[][] };

/** Size of the content in characters, to enforce MAX_CONTENT_CHARS. */
export function contentSize(r: EditRequest): number {
  if (r.format === "text") return r.text?.length ?? 0;
  if (r.format === "paragraphs") return (r.paragraphs ?? []).reduce((n, p) => n + p.length + 1, 0);
  return (r.table ?? []).reduce((n, row) => n + row.reduce((m, c) => m + c.length + 1, 0), 0);
}

/**
 * The JSON object in a provider's reply, or undefined. Models sometimes wrap it in ```json fences or add text
 * around it. The outermost {...} is tried first: the file's own text may hold ``` too.
 */
export function extractJson(raw: string): unknown {
  const fence = raw.match(/```(?:json)?\s*([\s\S]*?)```/);
  for (const s of fence ? [raw, fence[1]] : [raw]) {
    const start = s.indexOf("{");
    const end = s.lastIndexOf("}");
    if (start < 0 || end <= start) continue;
    try {
      return JSON.parse(s.slice(start, end + 1));
    } catch {
      // try the next candidate
    }
  }
  return undefined;
}

/** Parses a provider's reply. Returns null when it doesn't match the requested shape. */
export function parseResult(raw: string, req: EditRequest): EditResult | null {
  const json = extractJson(raw);
  if (req.format === "text") {
    const r = TextResult.safeParse(json);
    return r.success ? { format: "text", text: r.data.text } : null;
  }
  if (req.format === "paragraphs") {
    const r = ParagraphsResult.safeParse(json);
    if (!r.success) return null;
    if (req.keepCount && r.data.paragraphs.length !== (req.paragraphs ?? []).length) return null;
    return { format: "paragraphs", paragraphs: r.data.paragraphs };
  }
  const r = TableResult.safeParse(json);
  return r.success ? { format: "table", table: r.data.table } : null;
}

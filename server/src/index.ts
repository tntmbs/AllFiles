import { AuthError, verifyFirebaseToken } from "./auth";
import { buildPrompt, byAvailability, coolDown, providers, ProviderError, type Env } from "./providers";
import { contentSize, EditRequest, parseResult } from "./schema";

/**
 * AllFiles AI server.
 *   GET  /health   -> { ok: true, providers: [...] }   (no login needed)
 *   POST /ai/edit  -> { format, text | paragraphs | table, provider }
 * Requires a Firebase ID token of a user with a confirmed e-mail address.
 * Errors: 400 bad_request, 401 invalid_token, 403 email_not_verified, 413 too_large, 503 ai_busy.
 */
export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    try {
      if (request.method === "GET" && url.pathname === "/health") {
        return json(200, { ok: true, providers: providers(env).map((p) => p.name) });
      }
      if (url.pathname === "/ai/edit") {
        if (request.method !== "POST") return json(405, { error: "method_not_allowed" });
        return await edit(request, env);
      }
      return json(404, { error: "not_found" });
    } catch (e) {
      if (e instanceof AuthError) return json(e.status, { error: e.code });
      console.error("unexpected", e);
      return json(500, { error: "server_error" });
    }
  },
} satisfies ExportedHandler<Env>;

async function edit(request: Request, env: Env): Promise<Response> {
  await verifyFirebaseToken(request.headers.get("Authorization"), env.FIREBASE_PROJECT_ID);

  const maxChars = Number(env.MAX_CONTENT_CHARS) || 60000;
  // Refuse huge bodies before parsing them (JSON adds overhead, hence the margin).
  const length = Number(request.headers.get("Content-Length") ?? "0");
  if (length > maxChars * 6 + 10000) return json(413, { error: "too_large" });

  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return json(400, { error: "bad_request" });
  }
  const parsed = EditRequest.safeParse(body);
  if (!parsed.success) return json(400, { error: "bad_request" });
  const req = parsed.data;
  if (contentSize(req) > maxChars) return json(413, { error: "too_large" });

  const { system, user } = buildPrompt(req);
  const timeoutMs = (Number(env.PROVIDER_TIMEOUT_SECONDS) || 30) * 1000;
  for (const provider of byAvailability(providers(env))) {
    try {
      const raw = await provider.call(system, user, AbortSignal.timeout(timeoutMs));
      const result = parseResult(raw, req);
      if (result) return json(200, { ...result, provider: provider.name });
      console.warn(`${provider.name}: reply in the wrong shape, trying the next provider`);
    } catch (e) {
      // Rate limits (429), server errors and timeouts: try the next provider. Never log the content.
      const status = e instanceof ProviderError ? e.status : "timeout/network";
      if (status === 429) coolDown(provider.name, (e as ProviderError).retryAfterSeconds);
      console.warn(`${provider.name} failed: ${status}`);
    }
  }
  return json(503, { error: "ai_busy" });
}

function json(status: number, data: unknown): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" },
  });
}

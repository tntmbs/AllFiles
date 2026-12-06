import { afterEach, describe, expect, it } from "vitest";
import { byAvailability, coolDown, providers, resetCoolDowns, type Env } from "../src/providers";

const base: Env = {
  FIREBASE_PROJECT_ID: "p",
  GEMINI_ENABLED: "true",
  MISTRAL_MODEL: "m",
  GROQ_MODEL: "g",
  GEMINI_MODEL: "gm",
  CEREBRAS_MODEL: "c",
  OPENROUTER_MODELS: "a:free, b:free",
  WORKERS_AI_MODEL: "@cf/x",
  MAX_CONTENT_CHARS: "60000",
  PROVIDER_TIMEOUT_SECONDS: "30",
};
const ai = { run: async () => ({ response: "{}" }) };

afterEach(() => resetCoolDowns());

describe("provider list", () => {
  it("uses every provider that has a key, in order, with Workers AI last", () => {
    const env: Env = {
      ...base,
      MISTRAL_API_KEY: "k", GROQ_API_KEY: "k", CEREBRAS_API_KEY: "k", GEMINI_API_KEY: "k", OPENROUTER_API_KEY: "k", AI: ai,
    };
    expect(providers(env).map((p) => p.name)).toEqual(["mistral", "groq", "cerebras", "gemini", "openrouter", "workers-ai"]);
  });

  it("skips providers without keys, and Gemini when it is turned off", () => {
    const env: Env = { ...base, GEMINI_ENABLED: "false", GEMINI_API_KEY: "k", GROQ_API_KEY: "k", AI: ai };
    expect(providers(env).map((p) => p.name)).toEqual(["groq", "workers-ai"]);
  });

  it("skips OpenRouter when no models are set", () => {
    const env: Env = { ...base, OPENROUTER_MODELS: " ", OPENROUTER_API_KEY: "k" };
    expect(providers(env)).toEqual([]);
  });
});

describe("rate-limit cool-down", () => {
  const env: Env = { ...base, MISTRAL_API_KEY: "k", GROQ_API_KEY: "k", AI: ai };

  it("moves a rate-limited provider to the end, but still keeps it", () => {
    const now = 1_000_000;
    coolDown("mistral", 60, now);
    expect(byAvailability(providers(env), now + 1000).map((p) => p.name)).toEqual(["groq", "workers-ai", "mistral"]);
  });

  it("puts it back in place when the cool-down is over", () => {
    const now = 1_000_000;
    coolDown("mistral", 60, now);
    expect(byAvailability(providers(env), now + 61_000).map((p) => p.name)).toEqual(["mistral", "groq", "workers-ai"]);
  });

  it("limits the cool-down to 10 minutes even if a service asks for longer", () => {
    const now = 1_000_000;
    coolDown("groq", 86_400, now);
    expect(byAvailability(providers(env), now + 601_000)[1].name).toBe("groq");
  });
});

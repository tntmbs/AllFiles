# AllFiles AI server (Cloudflare Worker)

A small server that makes "Edit with AI" work. The app sends the file's text and the user's instruction here;
the server checks that the user is signed in (Firebase) with a confirmed e-mail, asks an AI provider, checks the
answer has the right shape, and sends it back.

**The AI API keys live only here, as Cloudflare secrets.** They are never in the app, in `wrangler.toml` or in git.

Everything below uses free plans: Cloudflare Workers Free (100,000 requests a day, plus a daily Workers AI
allowance), Mistral's free "Experiment" plan, and the free tiers of Groq, Cerebras, Google Gemini and OpenRouter.

## How it works

| Endpoint | What it does |
|---|---|
| `GET /health` | Returns `{"ok":true}`. Use it to check the server is up. |
| `POST /ai/edit` | Needs `Authorization: Bearer <Firebase ID token>`. Body: `format` (`text`, `paragraphs` or `table`), `instruction`, and the content. |
| `POST /ai/chat` | The app's AI side chat. Same login. Body: `messages` (the conversation, newest last), `file` (the content, same shapes as above), `canEdit`, `fileName`, `language`. Answers as a stream (Server-Sent Events): `start`, many `delta` pieces of text, then `edit` (a checked change to the whole file) or `edit_failed`, and `done` — or `error`. |

Providers are tried in order: **Mistral → Groq → Cerebras → Gemini → OpenRouter → Cloudflare Workers AI**.
Each gets 30 seconds. A provider without a key is skipped (Gemini also needs `GEMINI_ENABLED = "true"`).
Workers AI needs no key: it runs in your Cloudflare account, so it is the last safety net.
A provider that answers "rate limit reached" (HTTP 429) moves to the back of the line for up to 10 minutes.
For the chat, the next provider is tried only until the first piece of the answer arrives (an answer is never
mixed from two providers); if it then breaks off, the app shows "The answer was cut off" with a Try again button.
`GET /health` lists the providers that are set up. If all fail the app shows "The AI is busy".

Errors: `400` bad request, `401` not signed in / expired token, `403` e-mail not confirmed, `413` too large,
`503` all providers busy.

> Privacy: Gemini's free tier and some of OpenRouter's free models may use prompts to improve their products.
> Mistral's free plan may also use data for training unless you opt out in its console (Admin → Privacy).
> Groq, Cerebras and Cloudflare Workers AI say they don't train on API data. The app shows users a one-time
> notice that names these services.

## 1. Get the free API keys

You need at least one. Two is better (if one is busy, the next one is used).

1. **Mistral** – go to <https://console.mistral.ai>, sign up, choose the free *Experiment* plan
   (it asks for a phone number, not a card), then **API Keys → Create new key**. Copy it.
2. **Groq** – go to <https://console.groq.com>, sign up, then **API Keys → Create API Key**. Copy it.
3. **Cerebras (not used now)** – the server supports it, but its sign-up now asks for payment details, so it
   is left out. If that changes: <https://cloud.cerebras.ai> → **API Keys**, then add the key as below and add
   Cerebras back to the app's AI notice (`ai_notice_body`).
4. **Gemini (optional)** – go to <https://aistudio.google.com/apikey>, sign in with Google, **Create API key**.
   Don't add billing to that Google project: it then stays free and can never charge you.
5. **OpenRouter (not used now)** – supported by the server, but left out because sign-up wasn't smooth. If you
   add it later (<https://openrouter.ai> → **Keys**), only `:free` models are used; also add OpenRouter back to
   the app's AI notice, since some free models may train on prompts.

Cloudflare Workers AI needs no key.

Keep the keys somewhere safe (a password manager). Never paste them into the app's code.

## 2. Set up Cloudflare

1. Create a free account at <https://dash.cloudflare.com/sign-up>.
2. Install Node.js 20 or newer from <https://nodejs.org> (the LTS version).
3. In a terminal, in this `server` folder:

```powershell
npm install
```

```powershell
npx wrangler login
```

   A browser window opens; allow access.

## 3. Configure

Open `wrangler.toml` and set `FIREBASE_PROJECT_ID` to your Firebase project id
(Firebase console → ⚙ Project settings → General → *Project ID*). This is not secret.

Then store the keys as secrets (each command asks you to paste the key):

```powershell
npx wrangler secret put MISTRAL_API_KEY
```

```powershell
npx wrangler secret put GROQ_API_KEY
```

Optional:

```powershell
npx wrangler secret put GEMINI_API_KEY
```

(Gemini is used only while `GEMINI_ENABLED = "true"` in `wrangler.toml`.)

## 4. Deploy

```powershell
npm run deploy
```

Wrangler prints the address, for example `https://allfiles-ai.<your-name>.workers.dev`.
Check it works by opening `https://allfiles-ai.<your-name>.workers.dev/health` in a browser.

## 5. Point the app at it

In the project's root `gradle.properties` (this address is public, it is not a secret):

```properties
allfiles.aiServerUrl=https://allfiles-ai.<your-name>.workers.dev
```

Rebuild the app. If this is empty, the app says AI editing isn't set up.

## Local testing

Copy `.dev.vars.example` to `.dev.vars` (it is git-ignored), put your keys in it, then:

```powershell
npm run dev
```

Checks: `npm run typecheck` and `npm test`.

## Changing models or limits

Edit the `[vars]` in `wrangler.toml` (`MISTRAL_MODEL`, `GROQ_MODEL`, `CEREBRAS_MODEL`, `GEMINI_MODEL`,
`OPENROUTER_MODELS`, `WORKERS_AI_MODEL`, `MAX_CONTENT_CHARS`, `PROVIDER_TIMEOUT_SECONDS`) and run `npm run deploy` again. If you change `MAX_CONTENT_CHARS`, also change
`AiPayload.MAX_CHARS` in the app.

## Limits and abuse

Only signed-in users with a confirmed e-mail can use it. To cap usage further, add a rate limit in the
Cloudflare dashboard (Workers & Pages → your worker → Settings) or a Cloudflare WAF rate-limiting rule, both
available on the free plan.

#!/usr/bin/env node
// Tells every phone with AllFiles that a new version is out, right after a GitHub release is published.
//
// Sends one silent Firebase message to the "updates" topic. Each phone then checks GitHub itself and shows the
// usual "update available" notification (once per version, and only if "Check for updates" is on).
//
// Needs a Firebase service-account key, which must NEVER be in this repo. Default place:
//   %USERPROFILE%\.allfiles\firebase-service-account.json   (or pass the path as the first argument)
// Firebase console -> Project settings -> Service accounts -> Generate new private key.
//
// Usage:  node tools/send-update-push.mjs [path-to-key.json]
// Uses only Node's built-in modules (Node 18+).

import { readFileSync } from 'node:fs';
import { createSign } from 'node:crypto';
import { homedir } from 'node:os';
import { join } from 'node:path';

const keyPath = process.argv[2] || join(homedir(), '.allfiles', 'firebase-service-account.json');
let key;
try {
  key = JSON.parse(readFileSync(keyPath, 'utf8'));
} catch (e) {
  console.error(`Can't read the service-account key at ${keyPath}`);
  process.exit(1);
}

const b64url = (data) => Buffer.from(data).toString('base64').replace(/=+$/, '').replace(/\+/g, '-').replace(/\//g, '_');

async function accessToken() {
  const now = Math.floor(Date.now() / 1000);
  const header = b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const claims = b64url(JSON.stringify({
    iss: key.client_email,
    scope: 'https://www.googleapis.com/auth/firebase.messaging',
    aud: key.token_uri || 'https://oauth2.googleapis.com/token',
    iat: now,
    exp: now + 3600,
  }));
  const signer = createSign('RSA-SHA256');
  signer.update(`${header}.${claims}`);
  const jwt = `${header}.${claims}.${b64url(signer.sign(key.private_key))}`;
  const res = await fetch(key.token_uri || 'https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: jwt }),
  });
  if (!res.ok) throw new Error(`Google sign-in failed: HTTP ${res.status} ${await res.text()}`);
  return (await res.json()).access_token;
}

const token = await accessToken();
const res = await fetch(`https://fcm.googleapis.com/v1/projects/${key.project_id}/messages:send`, {
  method: 'POST',
  headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
  body: JSON.stringify({
    message: {
      topic: 'updates',
      data: { type: 'update' },
      android: { priority: 'high', ttl: '86400s' },
    },
  }),
});
if (!res.ok) {
  console.error(`Sending failed: HTTP ${res.status} ${await res.text()}`);
  process.exit(1);
}
console.log('Sent. Phones will check for the new version now.');

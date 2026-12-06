import { createRemoteJWKSet, jwtVerify, type JWTPayload } from "jose";

// Google's public keys for Firebase ID tokens. jose caches them and refreshes when Google rotates them.
const JWKS = createRemoteJWKSet(
  new URL("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com"),
);

export class AuthError extends Error {
  constructor(public status: 401 | 403, public code: string) {
    super(code);
  }
}

export interface FirebaseUser {
  uid: string;
  email?: string;
}

/**
 * Checks the "Authorization: Bearer <Firebase ID token>" header: signature, issuer, audience, expiry,
 * and that the user confirmed their e-mail address.
 */
export async function verifyFirebaseToken(header: string | null, projectId: string): Promise<FirebaseUser> {
  const token = header?.match(/^Bearer\s+(.+)$/i)?.[1];
  if (!token) throw new AuthError(401, "missing_token");
  let payload: JWTPayload & { email?: string; email_verified?: boolean };
  try {
    const result = await jwtVerify(token, JWKS, {
      issuer: `https://securetoken.google.com/${projectId}`,
      audience: projectId,
      algorithms: ["RS256"],
    });
    payload = result.payload as typeof payload;
  } catch {
    throw new AuthError(401, "invalid_token");
  }
  if (!payload.sub) throw new AuthError(401, "invalid_token");
  if (payload.email_verified !== true) throw new AuthError(403, "email_not_verified");
  return { uid: payload.sub, email: payload.email };
}

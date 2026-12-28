// Approves a desktop QR login with a session of the desktop's own.
//
// The phone calls this with its access token and the QR's id + secret. Rather than handing the
// phone's own session to the desktop (both would then share one refresh-token chain, and Supabase
// revokes the whole chain when an already-used refresh token comes back), this mints a fresh
// session for the same user (a magic-link token that is verified here, never emailed) and stores
// it on the pending request. The desktop's claim_device_link() then picks it up unchanged.
//
// Body: {"id": "<uuid>", "secret": "<base64url>"}  ->  {"ok": true} | {"ok": false, "reason": "..."}

const URL_ = Deno.env.get("SUPABASE_URL")!;
const ANON = Deno.env.get("SUPABASE_ANON_KEY")!;
const SERVICE = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

// Bearer-token auth (no cookies), so any origin may call it; the phone app needs no CORS at all.
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { ...CORS, "Content-Type": "application/json" } });

const service = { apikey: SERVICE, Authorization: `Bearer ${SERVICE}`, "Content-Type": "application/json" };

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
  if (req.method !== "POST") return json({ ok: false, reason: "method" }, 405);
  const jwt = (req.headers.get("Authorization") ?? "").replace(/^Bearer\s+/i, "");
  if (!jwt) return json({ ok: false, reason: "signed_out" }, 401);

  // Who is approving: the phone's own signed-in user.
  const who = await fetch(`${URL_}/auth/v1/user`, { headers: { apikey: ANON, Authorization: `Bearer ${jwt}` } });
  if (!who.ok) return json({ ok: false, reason: "signed_out" }, 401);
  const user = await who.json();
  if (!user?.id || !user?.email) return json({ ok: false, reason: "no_email" }, 400);

  let id = "", secret = "";
  try {
    const b = await req.json();
    id = String(b.id ?? "");
    secret = String(b.secret ?? "");
  } catch { /* fall through */ }
  if (!UUID.test(id) || secret.length < 32 || secret.length > 128) return json({ ok: false, reason: "bad_code" }, 400);

  const rowUrl = `${URL_}/rest/v1/device_links?id=eq.${id}&secret=eq.${encodeURIComponent(secret)}`;
  // Only mint a session for a request that is still waiting.
  const pending = await fetch(`${rowUrl}&status=eq.pending&expires_at=gt.now()&select=id`, { headers: service });
  if (!pending.ok) return json({ ok: false, reason: "server" }, 500);
  if ((await pending.json()).length !== 1) return json({ ok: false, reason: "expired" });

  // A one-time magic-link token for this user (generate_link never sends an email)...
  const gen = await fetch(`${URL_}/auth/v1/admin/generate_link`, {
    method: "POST", headers: service, body: JSON.stringify({ type: "magiclink", email: user.email }),
  });
  if (!gen.ok) return json({ ok: false, reason: "server" }, 500);
  const g = await gen.json();
  const tokenHash = g.hashed_token ?? g.properties?.hashed_token;
  // ...verified right here, which signs in a brand-new session (the desktop's).
  const ver = await fetch(`${URL_}/auth/v1/verify`, {
    method: "POST", headers: { apikey: ANON, "Content-Type": "application/json" },
    body: JSON.stringify({ type: "magiclink", token_hash: tokenHash }),
  });
  if (!ver.ok) return json({ ok: false, reason: "server" }, 500);
  const s = await ver.json();
  if (!s.access_token || !s.refresh_token || s.user?.id !== user.id) return json({ ok: false, reason: "server" }, 500);

  const upd = await fetch(`${rowUrl}&status=eq.pending&expires_at=gt.now()`, {
    method: "PATCH",
    headers: { ...service, Prefer: "return=representation" },
    body: JSON.stringify({
      status: "approved",
      user_id: user.id,
      access_token: s.access_token,
      refresh_token: s.refresh_token,
      token_expires_at: s.expires_at ?? Math.floor(Date.now() / 1000) + (s.expires_in ?? 3600),
      email: user.email,
    }),
  });
  const rows = upd.ok ? await upd.json() : [];
  if (rows.length !== 1) {
    // Expired or taken in the meantime: drop the session nobody will claim.
    await fetch(`${URL_}/auth/v1/logout?scope=local`, { method: "POST", headers: { apikey: ANON, Authorization: `Bearer ${s.access_token}` } });
    return json({ ok: false, reason: "expired" });
  }
  return json({ ok: true, email: user.email });
});

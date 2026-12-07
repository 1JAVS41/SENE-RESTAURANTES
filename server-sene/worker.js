/**
 * SERVER-SENE Worker API
 * Cloudflare Worker + D1 binding DB.
 * Secrets: TELEGRAM_BOT_TOKEN, TELEGRAM_CHAT_ID.
 * Secreto del aviso push FCM (ver sección FCM abajo): FCM_SERVICE_ACCOUNT_JSON.
 * Secretos del productor GUARDIÁN (canal del propietario, ver abajo):
 * GUARDIAN_DELIVERY_ENC_KEY, GUARDIAN_DELIVERY_HMAC_KEY.
 * Autenticación [SYNC] (A13, 2026-12-06): cada llamada /sync/* puede ir
 * firmada con HMAC-SHA-256 usando como clave el SHA-256 del código de
 * activación (activation_codes.code_hash, el único secreto por instalación
 * que el servidor ya guarda; ambas apps ya tienen el código). Encabezados
 * X-Sene-Signature / X-Sene-Timestamp; mensaje
 * "<timestamp>\n<METHOD>\n<path>\n<body>". MODO TRANSICIÓN: sin firma se
 * acepta; con firma inválida se rechaza 401. No hay secreto nuevo.
 * Public settings: amount_cents in app_settings.
 */
const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET,POST,OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, X-Sene-Signature, X-Sene-Timestamp",
  "Content-Type": "application/json; charset=utf-8"
};
const json = (data, status = 200) => new Response(JSON.stringify(data), { status, headers: cors });
const nowIso = () => new Date().toISOString();
const plusHours = (date, hours) => new Date(date.getTime() + hours * 3600000).toISOString();
const normalizeName = value => value.normalize("NFKD").replace(/[\u0300-\u036f]/g, "").trim().replace(/\s+/g, " ").toLowerCase();
const randomCode = () => {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const bytes = new Uint8Array(10);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, b => alphabet[b % alphabet.length]).join("");
};
const sha256 = async value => {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, "0")).join("");
};
const validText = (v, min, max) => typeof v === "string" && v.trim().length >= min && v.trim().length <= max;

// M48 (auditoría 2026-12-07): el bloqueo por 5 intentos fallidos ya no es
// para siempre: caduca tras 1 hora de enfriamiento. Devuelve true si el
// código sigue bloqueado; si locked_at tiene más de 1 hora, limpia el
// bloqueo (locked_at NULL y contador a 0) y devuelve false para permitir
// el intento. Los contadores de /redeem y traspaso siguen compartidos
// (misma tabla activation_codes, sin cambio de esquema); solo caduca el
// bloqueo. Se usa en redeemCode y en transferAccountDevice.
const CODE_LOCK_COOLDOWN_MS = 60 * 60 * 1000;
async function codeStillLocked(db, row) {
  if (!row.locked_at && row.attempt_count < 5) return false;
  if (row.locked_at && Date.now() - new Date(row.locked_at).getTime() > CODE_LOCK_COOLDOWN_MS) {
    await db.prepare("UPDATE activation_codes SET locked_at=NULL, attempt_count=0 WHERE id=?").bind(row.code_id).run();
    return false;
  }
  return true;
}

/**
 * Productor de eventos de licencia para SENE GUARDIÁN (canal del propietario).
 *
 * Destino: POST https://sene-guardian-api.nagavs28.workers.dev/v1/guardian/owner-events
 * Contrato (definido por guardian-worker/src/owner-delivery.ts en SeneAdmin):
 * el evento viaja cifrado con AES-GCM (clave de 32 bytes) y firmado con
 * HMAC-SHA-256. Encabezados: x-sene-timestamp (segundos unix, 10 dígitos),
 * x-sene-event-id (UUID) y x-sene-signature (HMAC base64url de
 * "timestamp.eventId.iv.ciphertext"). Cuerpo JSON: { event_id, iv, ciphertext }
 * (todo base64url). El AES-GCM usa el event_id como additionalData.
 *
 * Eventos enviados (solo al canal del propietario; NUNCA a un Muse de cliente):
 * - "activation.requested" / "renewal.requested": al crear la solicitud en
 *   POST /requests, después de avisar por Telegram. payment_status "pending"
 *   y expires_at (48 h; informativo: la solicitud ya no vence para activar).
 * - "activation.completed" / "renewal.completed": al canjear el código en
 *   POST /redeem, después de guardar la suscripción en D1. payment_status
 *   "paid", valid_from / valid_until (30 días).
 * - "transfer.completed": al transferir la cuenta a otro dispositivo en
 *   POST /account/device/transfer, después de mover businesses.installation_id.
 *   Sin código ni monto: solo folio, negocio, titular, WhatsApp y vigencia.
 *
 * FLUJO EN UN SOLO SENTIDO (regla del propietario): SENE VENTAS solo envía
 * avisos hacia GUARDIÁN; el administrador solo recibe a través de su Muse.
 * Nunca hay flujo del administrador ni del Muse del propietario hacia SENE
 * VENTAS. Este productor hace una única llamada saliente (POST a
 * /v1/guardian/owner-events) y no añade ninguna ruta entrante, ninguna
 * escritura en D1 ni ninguna aprobación, activación o envío de códigos
 * hacia SENE VENTAS.
 *
 * Claves: GUARDIAN_DELIVERY_ENC_KEY y GUARDIAN_DELIVERY_HMAC_KEY son secretos
 * del Worker (base64url, nunca en código). Deben tener EXACTAMENTE los mismos
 * valores que los secretos del mismo nombre en el Worker sene-guardian-api;
 * si no coinciden, GUARDIÁN rechaza el evento y el propietario no lo ve.
 *
 * BEST-EFFORT: si las claves no están configuradas, si GUARDIÁN no responde
 * o si rechaza el evento, esto NUNCA rompe la activación ni la renovación:
 * el envío se registra con console.warn y el flujo comercial sigue igual.
 * La única notificación que sí puede cancelar una solicitud es Telegram
 * (comportamiento previo, sin cambios).
 */
const GUARDIAN_OWNER_EVENTS_URL = "https://sene-guardian-api.nagavs28.workers.dev/v1/guardian/owner-events";
const b64urlEncode = bytes => {
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
};
const b64urlDecode = value => {
  if (typeof value !== "string" || !/^[A-Za-z0-9_-]+$/.test(value)) throw new Error("invalid_base64url");
  const raw = atob(value.replace(/-/g, "+").replace(/_/g, "/"));
  return Uint8Array.from(raw, c => c.charCodeAt(0));
};
// Diagnóstico de entrega GUARDIÁN (2026-11-28): el aviso fallaba en silencio
// (solo console.warn, sin registro consultable). Cada intento —éxito o fallo—
// deja una fila en guardian_delivery_log con el motivo exacto, para leerlo
// después con una consulta. Nunca rompe el flujo comercial: cualquier error
// del registro se ignora. No guarda secretos, solo el motivo y la longitud
// de la dirección (que revela espacios extra sin exponer nada).
async function logGuardianDelivery(env, event, step, detail) {
  try {
    await env.DB.prepare(
      "CREATE TABLE IF NOT EXISTS guardian_delivery_log (id INTEGER PRIMARY KEY AUTOINCREMENT, created_at TEXT, event_type TEXT, folio TEXT, step TEXT, detail TEXT)"
    ).run();
    await env.DB.prepare(
      "INSERT INTO guardian_delivery_log (created_at, event_type, folio, step, detail) VALUES (?,?,?,?,?)"
    ).bind(new Date().toISOString(), event.event_type, event.folio || "", step, String(detail || "").slice(0, 500)).run();
  } catch {}
}
async function notifyGuardianOwner(env, event) {
  try {
    if (!env.GUARDIAN_DELIVERY_ENC_KEY || !env.GUARDIAN_DELIVERY_HMAC_KEY) {
      console.warn("guardian: delivery no configurado, evento no enviado (" + event.event_type + ")");
      await logGuardianDelivery(env, event, "missing_keys", "ENC=" + !!env.GUARDIAN_DELIVERY_ENC_KEY + " HMAC=" + !!env.GUARDIAN_DELIVERY_HMAC_KEY);
      return false;
    }
    const encRaw = b64urlDecode(env.GUARDIAN_DELIVERY_ENC_KEY);
    if (encRaw.byteLength !== 32) throw new Error("invalid_enc_key");
    const hmacRaw = b64urlDecode(env.GUARDIAN_DELIVERY_HMAC_KEY);
    if (hmacRaw.byteLength < 32) throw new Error("invalid_hmac_key");
    const aesKey = await crypto.subtle.importKey("raw", encRaw, "AES-GCM", false, ["encrypt"]);
    const hmacKey = await crypto.subtle.importKey("raw", hmacRaw, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
    const eventId = crypto.randomUUID();
    const timestamp = String(Math.floor(Date.now() / 1000));
    const plaintext = new TextEncoder().encode(JSON.stringify({ ...event, event_id: eventId }));
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const ciphertext = new Uint8Array(await crypto.subtle.encrypt(
      { name: "AES-GCM", iv, additionalData: new TextEncoder().encode(eventId), tagLength: 128 },
      aesKey, plaintext));
    const ivB64 = b64urlEncode(iv);
    const ctB64 = b64urlEncode(ciphertext);
    const canonical = [timestamp, eventId, ivB64, ctB64].join(".");
    const signature = b64urlEncode(new Uint8Array(await crypto.subtle.sign(
      "HMAC", hmacKey, new TextEncoder().encode(canonical))));
    const url = env.GUARDIAN_OWNER_EVENTS_URL || GUARDIAN_OWNER_EVENTS_URL;
    const response = await fetch(url, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "x-sene-timestamp": timestamp,
        "x-sene-event-id": eventId,
        "x-sene-signature": signature
      },
      body: JSON.stringify({ event_id: eventId, iv: ivB64, ciphertext: ctB64 }),
      signal: AbortSignal.timeout(5000)
    });
    if (!response.ok) {
      console.warn("guardian: evento rechazado (" + event.event_type + "): HTTP " + response.status);
      let bodySnippet = "";
      try { bodySnippet = (await response.text()).slice(0, 200); } catch {}
      await logGuardianDelivery(env, event, "fetch_rejected", "HTTP " + response.status + " url=" + url + " body=" + bodySnippet);
      return false;
    }
    await logGuardianDelivery(env, event, "sent", "HTTP " + response.status + " url_len=" + url.length);
    return true;
  } catch (error) {
    // Best-effort: un fallo del productor nunca rompe el flujo comercial.
    console.warn("guardian: no se pudo enviar evento (" + event.event_type + "): " + (error?.message || error));
    await logGuardianDelivery(env, event, "error", (error?.message || error) + " url=" + (env.GUARDIAN_OWNER_EVENTS_URL || GUARDIAN_OWNER_EVENTS_URL));
    return false;
  }
}

async function telegram(env, message) {
  if (!env.TELEGRAM_BOT_TOKEN || !env.TELEGRAM_CHAT_ID) throw new Error("Telegram secrets missing");
  const response = await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ chat_id: env.TELEGRAM_CHAT_ID, text: message })
  });
  if (!response.ok) throw new Error("Telegram notification failed");
  const result = await response.json();
  if (!result.ok) throw new Error("Telegram notification rejected");
}

// Precio por tipo (regla del propietario, 2026-11-28): la activacion
// cuesta $299 (incluye la primera mensualidad) y la renovacion/mensualidad
// $100. Se lee la llave segun el tipo; si falta, se usa la llave unica
// anterior (amount_cents) para no romper solicitudes viejas.
async function getAmount(db, type) {
  const key = type === "renewal" ? "amount_cents_renewal" : "amount_cents_activation";
  const row = await db.prepare("SELECT setting_value FROM app_settings WHERE setting_key=?").bind(key).first();
  let amount = Number(row?.setting_value);
  if (!Number.isSafeInteger(amount) || amount < 1) {
    const legacy = await db.prepare("SELECT setting_value FROM app_settings WHERE setting_key='amount_cents'").first();
    amount = Number(legacy?.setting_value);
  }
  if (!Number.isSafeInteger(amount) || amount < 1) throw new Error("amount_cents is not configured");
  return amount;
}

async function createRequest(request, env) {
  const body = await request.json();
  const type = body.type;
  const holder = typeof body.holder_name === "string" ? body.holder_name.trim() : "";
  const phone = typeof body.whatsapp === "string" ? body.whatsapp.replace(/\D/g, "") : "";
  const businessName = typeof body.business_name === "string" ? body.business_name.trim() : "";
  const installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  if (!["activation", "renewal"].includes(type) ||
      !validText(holder, 2, 100) || phone.length < 10 || phone.length > 15 ||
      !validText(businessName, 2, 80) || !validText(installationId, 20, 100)) {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  const db = env.DB;
  const normalized = normalizeName(businessName);
  let business = await db.prepare(
    "SELECT * FROM businesses WHERE business_name_normalized=?"
  ).bind(normalized).first();

  if (business && business.status === "blocked") {
    return json({ ok: false, error: "NEGOCIO_BLOQUEADO",
      message: "Este negocio está bloqueado. Contacta al responsable de SENE." }, 403);
  }

  if (type === "activation" && !business) {
    const linked = await db.prepare(
      "SELECT business_name FROM businesses WHERE installation_id=? LIMIT 1"
    ).bind(installationId).first();
    if (linked) {
      return json({ ok: false, error: "DISPOSITIVO_YA_VINCULADO",
        message: "Este dispositivo ya está vinculado al negocio: " + linked.business_name + ". Para renovar, usa PAGAR MENSUALIDAD." }, 409);
    }
  }

  if (type === "activation" && business && business.installation_id !== installationId) {
    return json({ ok: false, error: "NOMBRE_EN_USO", message: "NOMBRE EN USO. ELIGE OTRO NOMBRE." }, 409);
  }
  if (type === "activation" && business && business.status === "active") {
    return json({ ok: false, error: "NEGOCIO_YA_ACTIVO", message: "Este negocio ya está registrado. Elige PAGAR MENSUALIDAD." }, 409);
  }
  if (type === "renewal" && !business) {
    return json({ ok: false, error: "NEGOCIO_NO_ENCONTRADO", message: "No encontramos ese negocio. Revisa el nombre registrado." }, 404);
  }
  // M47 (auditoría 2026-12-07): renovar desde un teléfono nuevo SÍ se
  // permite. Ya NO se rechaza la renovación con installation_id distinto:
  // el rebind del dispositivo ocurre al canjear el código nuevo, en
  // redeemCode (UPDATE businesses SET installation_id=...). La corrección
  // G2 sigue intacta abajo: renewal con business.status "pending" se
  // rechaza con 409 NEGOCIO_NO_ACTIVADO.
  if (type === "renewal" && business.status === "blocked") {
    return json({ ok: false, error: "NEGOCIO_BLOQUEADO" }, 403);
  }
  // G2 (auditoría 2026-12-07): una renovación solo vale para un negocio
  // active o expired. Un negocio pending nunca se activó: renovarlo
  // cobraría $100 en vez de los $299 de la activación, y el canje lo
  // pondría active con 30 días. Ese caso debe pedir ACTIVACIÓN.
  if (type === "renewal" && business.status === "pending") {
    return json({ ok: false, error: "NEGOCIO_NO_ACTIVADO",
      message: "Este negocio aún no está activado. Elige ACTIVAR NEGOCIO NUEVO." }, 409);
  }

  // M47: buscar la solicitud pendiente por dispositivo O por negocio, para
  // que una renovación desde un teléfono nuevo también vea la solicitud
  // activa del mismo negocio (y devuelva SOLICITUD_ACTIVA en vez de crear
  // una segunda). Para un negocio nuevo business es null y b.id no casa.
  const pending = await db.prepare(
    "SELECT r.id,r.folio,r.expires_at,r.amount_cents FROM activation_requests r JOIN businesses b ON b.id=r.business_id WHERE (b.installation_id=? OR b.id=?) AND r.status='pending' ORDER BY r.created_at DESC LIMIT 1"
  ).bind(installationId, business?.id || "").first();
  if (pending && new Date(pending.expires_at).getTime() > Date.now()) {
    return json({ ok: false, error: "SOLICITUD_ACTIVA", folio: pending.folio, amount_cents: pending.amount_cents, expires_at: pending.expires_at }, 409);
  }
  if (pending) {
    await db.batch([
      db.prepare("UPDATE activation_requests SET status='expired' WHERE id=? AND status='pending'").bind(pending.id),
      db.prepare("UPDATE activation_codes SET invalidated_at=? WHERE request_id=? AND consumed_at IS NULL AND invalidated_at IS NULL").bind(nowIso(), pending.id)
    ]);
  }

  const amount = await getAmount(db, type);
  const requestId = crypto.randomUUID();
  const folio = "SENE-" + new Date().toISOString().slice(0, 10).replace(/-/g, "") + "-" + crypto.randomUUID().slice(0, 6).toUpperCase();
  const code = randomCode();
  const codeHash = await sha256(code);
  const created = new Date();
  const createdAt = created.toISOString();
  const expiresAt = plusHours(created, 48);
  const businessId = business?.id || crypto.randomUUID();

  const statements = [];
  if (!business) {
    statements.push(db.prepare(
      "INSERT INTO businesses (id,business_name,business_name_normalized,holder_name,whatsapp,installation_id,status,created_at,updated_at) VALUES (?,?,?,?,?,?, 'pending',?,?)"
    ).bind(businessId, businessName, normalized, holder, phone, installationId, createdAt, createdAt));
  } else {
    statements.push(db.prepare(
      "UPDATE businesses SET holder_name=?,whatsapp=?,updated_at=? WHERE id=?"
    ).bind(holder, phone, createdAt, businessId));
  }
  statements.push(db.prepare(
    "INSERT INTO activation_requests (id,folio,business_id,request_type,status,amount_cents,created_at,expires_at) VALUES (?,?,?,?,'pending',?,?,?)"
  ).bind(requestId, folio, businessId, type, amount, createdAt, expiresAt));
  statements.push(db.prepare(
    "INSERT INTO activation_codes (id,request_id,code_hash,created_at) VALUES (?,?,?,?)"
  ).bind(crypto.randomUUID(), requestId, codeHash, createdAt));
  statements.push(db.prepare(
    "INSERT INTO payments (id,request_id,amount_cents,verification_status) VALUES (?,?,?,'pending')"
  ).bind(crypto.randomUUID(), requestId, amount));
  statements.push(db.prepare(
    "INSERT INTO notifications (id,request_id,notification_type,status,created_at) VALUES (?,?, 'new_request','pending',?)"
  ).bind(crypto.randomUUID(), requestId, createdAt));

  try {
    await db.batch(statements);
  } catch (error) {
    if (String(error).includes("UNIQUE")) {
      return json({ ok: false, error: "NOMBRE_EN_USO", message: "NOMBRE EN USO. ELIGE OTRO NOMBRE." }, 409);
    }
    throw error;
  }

  const pesos = (amount / 100).toFixed(2);
  const message = [
    "📩 NUEVA SOLICITUD SERVER-SENE",
    "Folio: " + folio,
    "Tipo: " + (type === "activation" ? "ACTIVACIÓN" : "RENOVACIÓN"),
    "Negocio: " + businessName,
    "Titular: " + holder,
    "WhatsApp: " + phone,
    "Importe: $" + pesos + " MXN",
    "Código (entregar SOLO después de verificar el pago): " + code
  ].join("\n");

  try {
    await telegram(env, message);
    await db.prepare("UPDATE notifications SET status='sent',sent_at=? WHERE request_id=?")
      .bind(nowIso(), requestId).run();
  } catch (error) {
    await db.batch([
      db.prepare("UPDATE notifications SET status='failed' WHERE request_id=?").bind(requestId),
      db.prepare("UPDATE activation_requests SET status='cancelled' WHERE id=? AND status='pending'").bind(requestId),
      db.prepare("UPDATE activation_codes SET invalidated_at=? WHERE request_id=? AND consumed_at IS NULL").bind(nowIso(), requestId)
    ]);
    return json({ ok: false, error: "NOTIFICACION_TELEGRAM_FALLO", message: "No se pudo avisar al responsable por Telegram. Puedes volver a enviar la solicitud.", folio }, 503);
  }

  // Productor GUARDIÁN (best-effort): avisa al Muse del propietario de la
  // solicitud pendiente. Si falla, la solicitud sigue creada y vigente.
  await notifyGuardianOwner(env, {
    event_type: type + ".requested",
    installation_id: installationId,
    folio,
    request_type: type,
    created_at: createdAt,
    amount_cents: amount,
    currency: "MXN",
    business_name: businessName,
    holder_name: holder,
    whatsapp: phone,
    payment_status: "pending",
    expires_at: expiresAt
  });

  return json({
    ok: true,
    folio,
    amount_cents: amount,
    currency: "MXN",
    request_expires_at: expiresAt,
    request_type: type
  }, 201);
}

async function redeemCode(request, env) {
  const body = await request.json();
  const folio = typeof body.folio === "string" ? body.folio.trim() : "";
  const code = typeof body.code === "string" ? body.code.trim().toUpperCase() : "";
  const installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  if (!validText(folio, 8, 50) || !/^[A-HJ-NP-Z2-9]{10}$/.test(code) ||
      !validText(installationId, 20, 100)) {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  const db = env.DB;
  const row = await db.prepare(`
    SELECT ac.id AS code_id, ac.code_hash, ac.consumed_at, ac.invalidated_at,
           ac.attempt_count, ac.locked_at, ar.id AS request_id, ar.folio, ar.business_id,
           ar.request_type, ar.status AS request_status, ar.expires_at AS request_expires,
           ar.amount_cents, ar.created_at, b.installation_id,
           b.business_name, b.holder_name, b.whatsapp,
           b.status AS business_status, b.expires_at AS business_expires
    FROM activation_requests ar
    JOIN activation_codes ac ON ac.request_id=ar.id
    JOIN businesses b ON b.id=ar.business_id
    WHERE ar.folio=?
  `).bind(folio).first();

  if (!row) return json({ ok: false, error: "FOLIO_NO_ENCONTRADO" }, 404);
  if (row.request_status !== "pending") return json({ ok: false, error: "SOLICITUD_NO_DISPONIBLE" }, 409);
  if (row.business_status === "blocked") {
    return json({ ok: false, error: "NEGOCIO_BLOQUEADO" }, 403);
  }
  // La solicitud NO vence para activar (orden del propietario, 2026-11-29):
  // una solicitud pendiente se canjea aunque pasen más de 48 horas. expires_at
  // se sigue guardando y enviando (informativo, y lo usa el candado de
  // solicitudes duplicadas en createRequest), pero ya no rechaza el canje ni
  // invalida el código por viejo. El código solo muere si se usa, si una
  // solicitud nueva lo reemplaza, o si se bloquea por intentos fallidos.
  if (row.consumed_at) return json({ ok: false, error: "CODIGO_YA_UTILIZADO" }, 409);
  if (row.invalidated_at) return json({ ok: false, error: "CODIGO_INVALIDADO" }, 409);
  if (await codeStillLocked(db, row)) return json({ ok: false, error: "CODIGO_BLOQUEADO" }, 429);
  // M47: una renovación puede canjearse desde un teléfono nuevo: el canje
  // rebindará el dispositivo (UPDATE businesses abajo). La activación
  // sigue exigiendo el dispositivo que pidió el código.
  if (row.request_type !== "renewal" && row.installation_id !== installationId) return json({ ok: false, error: "DISPOSITIVO_NO_AUTORIZADO" }, 403);

  const suppliedHash = await sha256(code);
  if (suppliedHash !== row.code_hash) {
    await db.prepare("UPDATE activation_codes SET attempt_count=attempt_count+1, locked_at=CASE WHEN attempt_count+1>=5 THEN ? ELSE locked_at END WHERE id=?")
      .bind(nowIso(), row.code_id).run();
    return json({ ok: false, error: "CODIGO_INCORRECTO" }, 401);
  }

  const now = new Date();
  const currentExpiry = row.business_expires ? new Date(row.business_expires) : null;
  const starts = row.request_type === "renewal" && currentExpiry && currentExpiry > now ? currentExpiry : now;
  const expires = new Date(starts.getTime() + 30 * 24 * 60 * 60 * 1000);
  const activatedAt = now.toISOString();
  const expiresAt = expires.toISOString();

  try {
    const results = await db.batch([
      db.prepare("UPDATE activation_codes SET consumed_at=? WHERE id=? AND consumed_at IS NULL AND invalidated_at IS NULL AND locked_at IS NULL")
        .bind(activatedAt, row.code_id),
      db.prepare("UPDATE activation_requests SET status='completed' WHERE id=? AND EXISTS (SELECT 1 FROM activation_codes WHERE id=? AND consumed_at=?)")
        .bind(row.request_id, row.code_id, activatedAt),
      db.prepare("UPDATE payments SET verification_status='verified',verified_at=? WHERE request_id=? AND EXISTS (SELECT 1 FROM activation_codes WHERE id=? AND consumed_at=?)")
        .bind(activatedAt, row.request_id, row.code_id, activatedAt),
      // M47: el canje rebindará el dispositivo: installation_id pasa a ser
      // el del teléfono que canjea. En activación es el mismo valor que ya
      // tenía (el chequeo de arriba lo exige); en renovación es el nuevo.
      db.prepare("UPDATE businesses SET status='active',installation_id=?,activated_at=COALESCE(activated_at,?),expires_at=?,updated_at=? WHERE id=? AND EXISTS (SELECT 1 FROM activation_codes WHERE id=? AND consumed_at=?)")
        .bind(installationId, activatedAt, expiresAt, activatedAt, row.business_id, row.code_id, activatedAt),
      db.prepare("INSERT INTO subscriptions (id,business_id,request_id,starts_at,expires_at,created_at) SELECT ?,?,?,?,?,? WHERE EXISTS (SELECT 1 FROM activation_codes WHERE id=? AND consumed_at=?)")
        .bind(crypto.randomUUID(), row.business_id, row.request_id, starts.toISOString(), expiresAt, activatedAt, row.code_id, activatedAt)
    ]);
    if (!results[0]?.meta || results[0].meta.changes !== 1) {
      return json({ ok: false, error: "CODIGO_YA_UTILIZADO" }, 409);
    }
  } catch (_) {
    return json({ ok: false, error: "NO_SE_PUDO_ACTIVAR" }, 500);
  }

  // Productor GUARDIÁN (best-effort): avisa al Muse del propietario de la
  // licencia activada/renovada. Si falla, la activación ya quedó guardada
  // en D1 y la respuesta al cliente no cambia.
  await notifyGuardianOwner(env, {
    event_type: row.request_type + ".completed",
    installation_id: installationId, // M47: el dispositivo que canjeó (tras el rebind)
    folio: row.folio,
    request_type: row.request_type,
    created_at: row.created_at,
    amount_cents: row.amount_cents,
    currency: "MXN",
    business_name: row.business_name,
    holder_name: row.holder_name,
    whatsapp: String(row.whatsapp || "").replace(/\D/g, ""),
    payment_status: "paid",
    valid_from: starts.toISOString(),
    valid_until: expiresAt
  });

  return json({ ok: true, status: "active", activated_at: activatedAt, expires_at: expiresAt });
}


async function requestAccountRecovery(request, env) {
  const body = await request.json();
  const businessName = typeof body.business_name === "string" ? body.business_name.trim() : "";
  const phone = typeof body.whatsapp === "string" ? body.whatsapp.replace(/\D/g, "") : "";
  const installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  if (!validText(businessName, 2, 80) || phone.length < 10 || phone.length > 15 ||
      !validText(installationId, 20, 100)) {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  const db = env.DB;
  const ddl = [
    "CREATE TABLE IF NOT EXISTS account_recovery_requests (",
    "id TEXT PRIMARY KEY, folio TEXT NOT NULL UNIQUE, business_id TEXT NOT NULL,",
    "old_installation_id TEXT NOT NULL, new_installation_id TEXT NOT NULL, code_hash TEXT NOT NULL,",
    "attempt_count INTEGER NOT NULL DEFAULT 0, locked_at TEXT, consumed_at TEXT, invalidated_at TEXT,",
    "status TEXT NOT NULL DEFAULT 'pending', created_at TEXT NOT NULL, expires_at TEXT NOT NULL)"
  ].join(" ");
  await db.prepare(ddl).run();

  const business = await db.prepare(
    "SELECT id,business_name,whatsapp,installation_id,status FROM businesses WHERE business_name_normalized=? LIMIT 1"
  ).bind(normalizeName(businessName)).first();

  // Respuesta genérica para no revelar si existe una cuenta o si el teléfono coincide.
  if (!business || (business.whatsapp || "").replace(/\D/g, "") !== phone ||
      business.status === "blocked") {
    return json({ ok: false, error: "DATOS_NO_VERIFICADOS", message: "No pudimos validar los datos. Revisa el nombre del negocio y el WhatsApp registrado." }, 404);
  }
  if (business.installation_id === installationId) {
    return json({ ok: false, error: "DISPOSITIVO_YA_VINCULADO", message: "Este dispositivo ya está vinculado a este negocio." }, 409);
  }

  const deviceOwner = await db.prepare(
    "SELECT business_name FROM businesses WHERE installation_id=? AND id<>? LIMIT 1"
  ).bind(installationId, business.id).first();
  if (deviceOwner) {
    return json({ ok: false, error: "DISPOSITIVO_OCUPADO", message: "Este dispositivo ya está vinculado a otro negocio." }, 409);
  }

  const currentTime = nowIso();
  const pendingBusinessRequest = await db.prepare(
    "SELECT folio,expires_at FROM activation_requests WHERE business_id=? AND status='pending' AND expires_at>? ORDER BY created_at DESC LIMIT 1"
  ).bind(business.id, currentTime).first();
  if (pendingBusinessRequest && business.status !== "pending") {
    return json({ ok: false, error: "SOLICITUD_ACTIVA", folio: pendingBusinessRequest.folio,
      expires_at: pendingBusinessRequest.expires_at,
      message: "El negocio tiene una solicitud de pago pendiente. Espera a que termine antes de cambiar de dispositivo." }, 409);
  }

  const pendingRecovery = await db.prepare(
    "SELECT folio,expires_at FROM account_recovery_requests WHERE business_id=? AND status='pending' AND expires_at>? AND consumed_at IS NULL AND invalidated_at IS NULL ORDER BY created_at DESC LIMIT 1"
  ).bind(business.id, currentTime).first();
  if (pendingRecovery) {
    return json({ ok: false, error: "RECUPERACION_EN_CURSO", folio: pendingRecovery.folio,
      expires_at: pendingRecovery.expires_at,
      message: "Ya existe una recuperación pendiente para este negocio. Contacta al responsable de SENE." }, 409);
  }

  await db.prepare(
    "UPDATE account_recovery_requests SET status='expired',invalidated_at=? WHERE business_id=? AND status='pending' AND expires_at<=? AND consumed_at IS NULL"
  ).bind(currentTime, business.id, currentTime).run();

  const id = crypto.randomUUID();
  const folio = "TRAS-" + new Date().toISOString().slice(0, 10).replace(/-/g, "") + "-" + crypto.randomUUID().slice(0, 6).toUpperCase();
  const code = randomCode();
  const codeHash = await sha256(code);
  const expiresAt = plusHours(new Date(), 48);
  await db.prepare(
    "INSERT INTO account_recovery_requests (id,folio,business_id,old_installation_id,new_installation_id,code_hash,created_at,expires_at) VALUES (?,?,?,?,?,?,?,?)"
  ).bind(id, folio, business.id, business.installation_id, installationId, codeHash, currentTime, expiresAt).run();

  const message = [
    "🔐 SOLICITUD DE CAMBIO DE DISPOSITIVO SENE",
    "Folio: " + folio,
    "Negocio: " + business.business_name,
    "WhatsApp registrado: " + phone,
    ...(pendingBusinessRequest ? ["Solicitud de activación pendiente: " + pendingBusinessRequest.folio] : []),
    "Código de autorización (ENTREGAR SOLO DESPUÉS DE VERIFICAR LA IDENTIDAD): " + code,
    "Vigencia: 48 horas",
    "El dispositivo anterior seguirá vinculado hasta que el cliente introduzca el código."
  ].join("\n");

  try {
    await telegram(env, message);
  } catch (error) {
    await db.prepare(
      "UPDATE account_recovery_requests SET status='cancelled',invalidated_at=? WHERE id=? AND status='pending'"
    ).bind(nowIso(), id).run();
    return json({ ok: false, error: "NOTIFICACION_TELEGRAM_FALLO", message: "No se pudo avisar al responsable por Telegram. Intenta más tarde." }, 503);
  }

  return json({ ok: true, folio, expires_at: expiresAt,
    activation_folio: pendingBusinessRequest?.folio || null,
    message: "Solicitud recibida. El responsable verificará tu identidad antes de entregarte el código." }, 201);
}

async function completeAccountRecovery(request, env) {
  const body = await request.json();
  const folio = typeof body.folio === "string" ? body.folio.trim().toUpperCase() : "";
  const code = typeof body.code === "string" ? body.code.trim().toUpperCase() : "";
  const installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  if (!validText(folio, 8, 50) || !/^[A-HJ-NP-Z2-9]{10}$/.test(code) ||
      !validText(installationId, 20, 100)) {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  const db = env.DB;
  const row = await db.prepare(
    "SELECT r.*, b.status AS business_status, b.installation_id AS current_installation_id FROM account_recovery_requests r JOIN businesses b ON b.id=r.business_id WHERE r.folio=?"
  ).bind(folio).first();

  if (!row) return json({ ok: false, error: "FOLIO_NO_ENCONTRADO" }, 404);
  if (row.status !== "pending" || row.consumed_at || row.invalidated_at) {
    return json({ ok: false, error: "SOLICITUD_NO_DISPONIBLE" }, 409);
  }
  if (new Date(row.expires_at).getTime() <= Date.now()) {
    await db.prepare("UPDATE account_recovery_requests SET status='expired',invalidated_at=? WHERE id=?")
      .bind(nowIso(), row.id).run();
    return json({ ok: false, error: "SOLICITUD_EXPIRADA" }, 410);
  }
  if (row.locked_at || row.attempt_count >= 5) {
    return json({ ok: false, error: "CODIGO_BLOQUEADO" }, 429);
  }
  if (row.new_installation_id !== installationId ||
      row.current_installation_id !== row.old_installation_id ||
      row.business_status === "blocked") {
    return json({ ok: false, error: "DISPOSITIVO_NO_AUTORIZADO" }, 403);
  }

  const suppliedHash = await sha256(code);
  if (suppliedHash !== row.code_hash) {
    await db.prepare("UPDATE account_recovery_requests SET attempt_count=attempt_count+1,locked_at=CASE WHEN attempt_count+1>=5 THEN ? ELSE locked_at END WHERE id=?")
      .bind(nowIso(), row.id).run();
    return json({ ok: false, error: "CODIGO_INCORRECTO" }, 401);
  }

  const completedAt = nowIso();
  const results = await db.batch([
    db.prepare("UPDATE account_recovery_requests SET consumed_at=?,status='completed' WHERE id=? AND status='pending' AND consumed_at IS NULL AND invalidated_at IS NULL AND EXISTS (SELECT 1 FROM businesses WHERE id=? AND installation_id=?)")
      .bind(completedAt, row.id, row.business_id, row.old_installation_id),
    db.prepare("UPDATE businesses SET installation_id=?,updated_at=? WHERE id=? AND installation_id=? AND EXISTS (SELECT 1 FROM account_recovery_requests WHERE id=? AND consumed_at=?)")
      .bind(installationId, completedAt, row.business_id, row.old_installation_id, row.id, completedAt)
  ]);
  if (!results[0]?.meta || results[0].meta.changes !== 1 ||
      !results[1]?.meta || results[1].meta.changes !== 1) {
    // Compensa el primer UPDATE si el segundo no pudo cambiar el dispositivo.
    // Solo revierte esta operación concreta; no pisa una transferencia posterior.
    await db.batch([
      db.prepare("UPDATE businesses SET installation_id=?,updated_at=? WHERE id=? AND installation_id=? AND updated_at=?")
        .bind(row.old_installation_id, nowIso(), row.business_id, installationId, completedAt),
      db.prepare("UPDATE account_recovery_requests SET consumed_at=NULL,status='pending' WHERE id=? AND consumed_at=? AND EXISTS (SELECT 1 FROM businesses WHERE id=? AND installation_id=?)")
        .bind(row.id, completedAt, row.business_id, row.old_installation_id)
    ]);
    return json({ ok: false, error: "NO_SE_PUDO_TRANSFERIR", message: "La cuenta cambió mientras se procesaba la solicitud. Contacta al responsable de SENE." }, 409);
  }

  // La solicitud pendiente no vence: se rebindea aunque tenga más de 48 h.
  const pendingActivation = await db.prepare(
    "SELECT folio FROM activation_requests WHERE business_id=? AND status='pending' ORDER BY created_at DESC LIMIT 1"
  ).bind(row.business_id).first();
  return json({ ok: true, status: row.business_status === "pending" ? "activation_device_rebound" : "transferred",
    activation_folio: pendingActivation?.folio || null,
    message: row.business_status === "pending"
      ? "Dispositivo autorizado para continuar la activación pendiente."
      : "Dispositivo autorizado. La suscripción y su fecha de vencimiento se conservaron." });
}

/**
 * Traspaso de cuenta por inicio de sesión ("YA SOY CLIENTE SENE").
 *
 * La app ya llama a este endpoint con el folio y el código de activación
 * ORIGINALES y el installation_id del teléfono nuevo. El código original
 * es de un solo uso y está atado al primer teléfono, así que aquí NO se
 * exige solicitud pendiente ni código sin consumir: la autorización es el
 * folio + el hash del código original, aunque ya esté consumido.
 *
 * Espejo de completeAccountRecovery, sin Telegram y sin tabla nueva:
 * mueve businesses.installation_id al dispositivo nuevo y conserva el
 * estado y la fecha de vencimiento tal cual. Si el negocio nunca se
 * activó (status "pending"), el traspaso solo rebindea la activación
 * pendiente al dispositivo nuevo.
 */
async function transferAccountDevice(request, env) {
  const body = await request.json();
  const folio = typeof body.folio === "string" ? body.folio.trim() : "";
  const code = typeof body.code === "string" ? body.code.trim().toUpperCase() : "";
  const installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  if (!validText(folio, 8, 50) || !/^[A-HJ-NP-Z2-9]{10}$/.test(code) ||
      !validText(installationId, 20, 100)) {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  const db = env.DB;
  const row = await db.prepare(`
    SELECT ac.id AS code_id, ac.code_hash, ac.consumed_at, ac.invalidated_at,
           ac.attempt_count, ac.locked_at, ar.id AS request_id, ar.business_id,
           ar.request_type, ar.status AS request_status, ar.expires_at AS request_expires,
           ar.amount_cents, ar.created_at, b.installation_id,
           b.business_name, b.holder_name, b.whatsapp,
           b.status AS business_status, b.expires_at AS business_expires
    FROM activation_requests ar
    JOIN activation_codes ac ON ac.request_id=ar.id
    JOIN businesses b ON b.id=ar.business_id
    WHERE ar.folio=?
  `).bind(folio).first();

  if (!row) return json({ ok: false, error: "FOLIO_NO_ENCONTRADO" }, 404);
  if (row.business_status === "blocked") {
    return json({ ok: false, error: "NEGOCIO_BLOQUEADO" }, 403);
  }
  if (row.invalidated_at) return json({ ok: false, error: "CODIGO_INVALIDADO" }, 409);
  if (await codeStillLocked(db, row)) return json({ ok: false, error: "CODIGO_BLOQUEADO" }, 429);

  // El código original autoriza el traspaso aunque ya esté consumido:
  // se verifica su hash sin exigir solicitud pendiente ni código sin usar.
  const suppliedHash = await sha256(code);
  if (suppliedHash !== row.code_hash) {
    await db.prepare("UPDATE activation_codes SET attempt_count=attempt_count+1, locked_at=CASE WHEN attempt_count+1>=5 THEN ? ELSE locked_at END WHERE id=?")
      .bind(nowIso(), row.code_id).run();
    return json({ ok: false, error: "CODIGO_INCORRECTO" }, 401);
  }

  const oldInstallationId = row.installation_id;
  if (installationId === oldInstallationId) {
    return json({ ok: true, status: "already_linked",
      business_name: row.business_name, expires_at: row.business_expires || null });
  }

  const deviceOwner = await db.prepare(
    "SELECT business_name FROM businesses WHERE installation_id=? AND id<>? LIMIT 1"
  ).bind(installationId, row.business_id).first();
  if (deviceOwner) {
    return json({ ok: false, error: "DISPOSITIVO_OCUPADO", message: "Este dispositivo ya está vinculado a otro negocio." }, 409);
  }

  const transferredAt = nowIso();
  let result;
  try {
    result = await db.prepare(
      "UPDATE businesses SET installation_id=?,updated_at=? WHERE id=? AND installation_id=?"
    ).bind(installationId, transferredAt, row.business_id, oldInstallationId).run();
  } catch (_) {
    return json({ ok: false, error: "NO_SE_PUDO_TRANSFERIR" }, 409);
  }
  if (!result?.meta || result.meta.changes !== 1) {
    return json({ ok: false, error: "NO_SE_PUDO_TRANSFERIR" }, 409);
  }

  // Rebind para /sync (best-effort): el id viejo sigue apuntando al nuevo,
  // así que SeneAdmin —que guarda el id del vínculo original— sigue
  // recibiendo. También se mueven su token FCM y su cursor de lectura al
  // id nuevo. Un fallo aquí nunca rompe el traspaso (que ya quedó guardado).
  try {
    await ensureSyncTables(db);
    await db.prepare(
      "INSERT OR REPLACE INTO installation_rebinds (old_installation_id, new_installation_id, updated_at) VALUES (?,?,?)"
    ).bind(oldInstallationId, installationId, transferredAt).run();
    await db.prepare(
      "UPDATE push_tokens SET installation_id=? WHERE installation_id=?"
    ).bind(installationId, oldInstallationId).run();
    await db.prepare(
      "UPDATE push_tokens_ventas SET installation_id=? WHERE installation_id=?"
    ).bind(installationId, oldInstallationId).run();
    await db.prepare(
      "UPDATE sync_state SET installation_id=? WHERE installation_id=?"
    ).bind(installationId, oldInstallationId).run();
  } catch (error) {
    console.warn("sync-rebind: no se pudo guardar el rebind del traspaso: " + (error?.message || error));
  }

  // Productor GUARDIÁN (best-effort): avisa al Muse del propietario del
  // traspaso. Sin código ni monto. Si falla, el traspaso ya quedó guardado
  // en D1 y la respuesta al cliente no cambia.
  await notifyGuardianOwner(env, {
    event_type: "transfer.completed",
    installation_id: installationId,
    old_installation_id: oldInstallationId,
    folio,
    business_name: row.business_name,
    holder_name: row.holder_name,
    whatsapp: String(row.whatsapp || "").replace(/\D/g, ""),
    created_at: transferredAt,
    valid_until: row.business_expires || null
  });

  if (row.business_status === "pending") {
    // La solicitud pendiente no vence: se rebindea aunque tenga más de 48 h.
    const pendingActivation = await db.prepare(
      "SELECT folio FROM activation_requests WHERE business_id=? AND status='pending' ORDER BY created_at DESC LIMIT 1"
    ).bind(row.business_id).first();
    return json({ ok: true, status: "activation_device_rebound",
      activation_folio: pendingActivation?.folio || null });
  }
  return json({ ok: true, status: "transferred",
    business_name: row.business_name, expires_at: row.business_expires || null });
}

async function subscriptionStatus(request, env) {
  const body = await request.json();
  const installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  if (!validText(installationId, 20, 100)) return json({ ok: false, error: "INSTALACION_INVALIDA" }, 400);

  const db = env.DB;
  let row = await db.prepare(
    "SELECT id,business_name,status,expires_at FROM businesses WHERE installation_id=? LIMIT 1"
  ).bind(installationId).first();

  const expiryTime = row?.expires_at ? new Date(row.expires_at).getTime() : 0;
  const hasExpired = !!row && expiryTime > 0 && expiryTime <= Date.now();

  // El servidor cambia el estado de la licencia al vencer los 30 días.
  // No elimina el negocio ni su historial: queda disponible para renovación.
  if (hasExpired && row.status === "active") {
    await db.prepare(
      "UPDATE businesses SET status='expired',updated_at=? WHERE id=? AND status='active' AND expires_at<=?"
    ).bind(nowIso(), row.id, nowIso()).run();
    row.status = "expired";
  }

  const active = !!row && row.status === "active" && expiryTime > Date.now();
  const expired = !!row && row.status === "expired" && hasExpired;
  return json({ ok: true, linked: !!row, active, expired,
    business_name: row?.business_name || null,
    expires_at: row?.expires_at || null,
    message: active ? "Suscripción vigente." : expired ? "LICENCIA_VENCIDA" : "Se requiere vincular o renovar SENE VENTAS." });
}

// ---------------------------------------------------------------------------
// Transporte [SYNC] (diccionario v1, docs/DICCIONARIO-SYNC-v1.md).
//
// SENE VENTAS sube paquetes [SYNC] con POST /sync/upload; el servidor los
// guarda pendientes para SeneAdmin, que los pide con POST /sync/pending y
// confirma con POST /sync/ack. VENTAS pregunta POST /sync/status para saber
// qué confirmó SeneAdmin y aplicar el ACK en su cola local.
// Camino inverso (2026-12-01, orden del propietario): SeneAdmin también
// sube paquetes con POST /sync/upload (FROM=SENEADMIN, TO=VENTAS) con los
// cambios de perfil del trabajador; VENTAS los pide con POST
// /sync/pending-ventas y confirma con POST /sync/ack. Cada dirección
// tiene su propia cola (columna direction en sync_events).
//
// Solo se añade: no se tocan las rutas de licencias (/requests, /redeem,
// /account/*, /subscription/status), ni el productor GUARDIÁN, ni el
// arreglo del folio. Autenticación: installation_id debe coincidir con
// businesses.installation_id con status='active' (y sin vencer) y, si la
// llamada trae firma (A13), la firma HMAC debe verificar con el SHA-256 del
// código de activación. MODO TRANSICIÓN: sin firma se acepta; la firma
// obligatoria solo se activa cuando las dos APK nuevas estén en vivo.
// Errores: 400 DATOS_INVALIDOS, 404 NEGOCIO_NO_ENCONTRADO,
// 403 LICENCIA_NO_VIGENTE, 400 PAQUETE_INVALIDO (con detail del primer
// problema). Sin secretos en las respuestas. Todo JSON.
// ---------------------------------------------------------------------------

const SYNC_EVENT_TYPES = new Set(["V", "IE", "IS", "SI", "MC", "PD", "CA", "CC", "AE", "AS", "PR", "CO", "NP", "TR", "PE", "BT"]);
const SYNC_EVENT_ID = /^E\d+-\d{3}$/;
const SYNC_BATCH = /^\d{6}$/;

async function ensureSyncTables(db) {
  await db.prepare(
    "CREATE TABLE IF NOT EXISTS sync_events (event_id TEXT PRIMARY KEY, installation_id TEXT, business_id TEXT, batch TEXT, type TEXT, ec TEXT, status TEXT, created_at TEXT, acked_at TEXT, direction TEXT)"
  ).run();
  // Migración del camino inverso (2026-12-01): la columna direction
  // distingue VENTAS→SeneAdmin de SENEADMIN→VENTAS. Las filas viejas
  // quedan en NULL y se tratan como VENTAS (todo lo anterior era solo
  // en esa dirección). Si la columna ya existe, el ALTER falla y se ignora.
  try {
    await db.prepare("ALTER TABLE sync_events ADD COLUMN direction TEXT").run();
  } catch (_) { /* columna ya existe */ }
  // Migraciones 2026-12-06 (A12/B22): seq = secuencia de inserción (el
  // orden de entrega; no depende del reloj del teléfono); error_count y
  // retry_at = reintentos con espera del camino inverso. Las filas viejas
  // toman seq=rowid, que es su orden real de inserción.
  try {
    await db.prepare("ALTER TABLE sync_events ADD COLUMN seq INTEGER").run();
  } catch (_) { /* columna ya existe */ }
  try {
    await db.prepare("ALTER TABLE sync_events ADD COLUMN error_count INTEGER NOT NULL DEFAULT 0").run();
  } catch (_) { /* columna ya existe */ }
  try {
    await db.prepare("ALTER TABLE sync_events ADD COLUMN retry_at TEXT").run();
  } catch (_) { /* columna ya existe */ }
  try {
    await db.prepare("UPDATE sync_events SET seq=rowid WHERE seq IS NULL").run();
  } catch (_) { /* sin filas viejas */ }
  await db.prepare(
    "CREATE INDEX IF NOT EXISTS idx_sync_events_pending ON sync_events (installation_id, status, created_at)"
  ).run();
  await db.prepare(
    "CREATE INDEX IF NOT EXISTS idx_sync_events_direction ON sync_events (installation_id, direction, status, created_at)"
  ).run();
  await db.prepare(
    "CREATE INDEX IF NOT EXISTS idx_sync_events_seq ON sync_events (installation_id, direction, status, seq)"
  ).run();
  await db.prepare(
    "CREATE TABLE IF NOT EXISTS push_tokens_ventas (installation_id TEXT PRIMARY KEY, fcm_token TEXT NOT NULL, updated_at TEXT)"
  ).run();
  await db.prepare(
    "CREATE TABLE IF NOT EXISTS sync_state (installation_id TEXT PRIMARY KEY, last_pull_batch INTEGER, updated_at TEXT)"
  ).run();
  await db.prepare(
    "CREATE TABLE IF NOT EXISTS push_tokens (installation_id TEXT PRIMARY KEY, fcm_token TEXT NOT NULL, updated_at TEXT)"
  ).run();
  await db.prepare(
    "CREATE TABLE IF NOT EXISTS installation_rebinds (old_installation_id TEXT PRIMARY KEY, new_installation_id TEXT NOT NULL, updated_at TEXT NOT NULL)"
  ).run();
}

// Negocio que puede sincronizar, o la respuesta de error que corresponde.
async function syncBusiness(db, installationId) {
  if (!validText(installationId, 20, 100)) {
    return { error: json({ ok: false, error: "DATOS_INVALIDOS" }, 400) };
  }

  const business = await db.prepare(
    "SELECT id, business_name, status, expires_at FROM businesses WHERE installation_id=? LIMIT 1"
  ).bind(installationId).first();

  if (!business) {
    return { error: json({ ok: false, error: "NEGOCIO_NO_ENCONTRADO" }, 404) };
  }

  const expired = !!business.expires_at && new Date(business.expires_at).getTime() <= Date.now();

  if (business.status !== "active" || expired) {
    return { error: json({ ok: false, error: "LICENCIA_NO_VIGENTE" }, 403) };
  }

  return { business };
}

// Rebind de instalación para /sync (igual que el rebind de GUARDIÁN):
// tras un traspaso, el id viejo sigue apuntando al id actual, así que
// SeneAdmin puede seguir pidiendo con el id que guardó al vincularse.
// Sigue la cadena (máximo 10 saltos, con protección contra bucles);
// sin rebind devuelve el mismo id.
async function resolveSyncInstallationId(db, installationId) {
  let current = installationId;
  const seen = new Set();
  for (let hop = 0; hop < 10; hop++) {
    if (seen.has(current)) break;
    seen.add(current);
    const row = await db.prepare(
      "SELECT new_installation_id FROM installation_rebinds WHERE old_installation_id=?"
    ).bind(current).first();
    if (!row?.new_installation_id) break;
    current = row.new_installation_id;
  }
  return current;
}

// ---------------------------------------------------------------------------
// Autenticación [SYNC] (A13, 2026-12-06).
//
// QUÉ SECRETO USA EL SERVIDOR: el servidor no guarda ninguna "shared key"
// ni token por instalación. Lo único secreto por instalación que ya existe
// en D1 es el hash SHA-256 del código de activación
// (activation_codes.code_hash; el código viaja en el QR y ambas apps ya lo
// tienen: VENTAS lo guarda cifrado al activar, SeneAdmin lo recibe con el
// QR al vincularse). La clave HMAC es exactamente esos 32 bytes.
// La sharedKey del QR NO se usa aquí: es la clave de los reportes para
// Muse y el servidor nunca la ve.
//
// ESQUEMA (lo que las apps deben firmar):
//   Encabezados: X-Sene-Signature = HMAC-SHA-256 en hex (minúsculas) y
//                  X-Sene-Timestamp = segundos unix.
//   Mensaje firmado: "<timestamp>\n<METHOD>\n<path>\n<body>" donde
//     <timestamp> es el mismo valor del encabezado,
//     <METHOD> es POST en mayúsculas,
//     <path> es solo el camino (por ejemplo "/sync/upload", sin host
//       ni query) y
//     <body> es el cuerpo JSON tal cual se envía, byte por byte
//       (sin re-serializar: se firma lo que sale por el cable).
//   Tolerancia de reloj: ±300 s. Comparación en tiempo constante.
//   Se acepta CUALQUIER código guardado de ese negocio (al renovar se
//   crea un código nuevo y la app puede traer todavía el anterior
//   hasta canjear el nuevo).
//
// DESPLIEGUE (MODO TRANSICIÓN): SYNC_SIGN_ENFORCE=false. Sin firma se
// acepta como antes (las APK viejas instaladas siguen sincronizando).
// Con firma presente pero inválida, caducada o mal formada se rechaza
// 401 FIRMA_INVALIDA. La firma obligatoria solo se activa poniendo
// SYNC_SIGN_ENFORCE=true cuando las dos APK nuevas estén en vivo.
// ---------------------------------------------------------------------------

const SYNC_SIGNATURE_SKEW_SECONDS = 300;
const SYNC_SIGN_ENFORCE = false; // MODO TRANSICIÓN: false = sin firma se acepta.

function hexToBytes(hex) {
  if (typeof hex !== "string" || hex.length % 2 !== 0 || !/^[0-9a-fA-F]+$/.test(hex)) return null;
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  return out;
}

function timingSafeEqualBytes(a, b) {
  if (!a || !b || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
  return diff === 0;
}

async function hmacSha256Hex(keyBytes, message) {
  const key = await crypto.subtle.importKey("raw", keyBytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(message));
  return Array.from(new Uint8Array(sig), b => b.toString(16).padStart(2, "0")).join("");
}

// Claves HMAC de la instalación: los SHA-256 de sus códigos de activación
// (el más reciente primero; se prueban todos).
async function getSyncKeys(db, businessId) {
  const rows = await db.prepare(
    "SELECT code_hash FROM activation_codes ac JOIN activation_requests ar ON ar.id=ac.request_id WHERE ar.business_id=? ORDER BY ac.created_at DESC LIMIT 10"
  ).bind(businessId).all();
  const keys = [];
  for (const r of rows?.results || []) {
    const bytes = hexToBytes(r?.code_hash || "");
    if (bytes && bytes.length === 32) keys.push(bytes);
  }
  return keys;
}

// Verifica la firma de una llamada /sync/*. Devuelve { signed: true/false }
// o { error: Response 401 }. Sin firma y sin enforcement: se acepta
// (transición). rawText es el cuerpo tal cual llegó.
async function verifySyncSignature(request, env, rawText, business) {
  const signature = request.headers.get("x-sene-signature");
  const timestamp = request.headers.get("x-sene-timestamp");
  if (!signature && !timestamp) {
    if (SYNC_SIGN_ENFORCE) return { error: json({ ok: false, error: "FIRMA_REQUERIDA" }, 401) };
    return { signed: false };
  }
  if (!signature || !timestamp || !/^\d{9,10}$/.test(timestamp)) {
    return { error: json({ ok: false, error: "FIRMA_INVALIDA" }, 401) };
  }
  const ts = Number(timestamp);
  if (!Number.isSafeInteger(ts) || Math.abs(Math.floor(Date.now() / 1000) - ts) > SYNC_SIGNATURE_SKEW_SECONDS) {
    return { error: json({ ok: false, error: "FIRMA_INVALIDA" }, 401) };
  }
  const sigBytes = hexToBytes(signature.trim());
  if (!sigBytes || sigBytes.length !== 32) {
    return { error: json({ ok: false, error: "FIRMA_INVALIDA" }, 401) };
  }
  const url = new URL(request.url);
  const message = timestamp + "\n" + request.method.toUpperCase() + "\n" + url.pathname + "\n" + rawText;
  const keys = await getSyncKeys(env.DB, business.id);
  if (keys.length === 0) {
    // Sin código guardado no hay con qué verificar: se acepta y se avisa
    // (no puede pasar en un negocio activado por /requests + /redeem).
    console.warn("sync-auth: negocio sin código guardado, se acepta sin verificar");
    return { signed: false };
  }
  for (const keyBytes of keys) {
    const expected = await hmacSha256Hex(keyBytes, message);
    if (timingSafeEqualBytes(sigBytes, hexToBytes(expected))) return { signed: true };
  }
  return { error: json({ ok: false, error: "FIRMA_INVALIDA" }, 401) };
}

// Reintentos del camino inverso (A12): espera creciente por intento y
// máximo de intentos antes de marcar error terminal.
const SYNC_ACK_MAX_ATTEMPTS = 10;
function retryDelaySeconds(attempt) {
  const delays = [60, 300, 900, 3600, 21600];
  return delays[Math.min(Math.max(attempt - 1, 0), delays.length - 1)];
}
const retryAtIso = seconds => new Date(Date.now() + seconds * 1000).toISOString();

// ---------------------------------------------------------------------------
// Validación [SYNC] por lado y por tipo (A14, 2026-12-06).
//
// Listas derivadas de los emisores reales del código (no del resumen de la
// auditoría): TR es bidireccional — VENTAS lo emite al crear/editar un
// perfil y al iniciar turno (SeneSync.emitWorkerProfile), y SeneAdmin al
// cambiar perfil, horario, vacaciones o permisos. PR y CO también: la
// solicitud va VENTAS→SeneAdmin y la decisión (campo R) vuelve
// SeneAdmin→VENTAS. VENTAS no puede mandar decisiones (R) ni BT;
// SeneAdmin no puede mandar ventas, caja, asistencias, inventario,
// nómina ni PE. AB ya no existe en el protocolo (M25).
// ---------------------------------------------------------------------------

const SYNC_VENTAS_TYPES = new Set(["V", "IE", "IS", "SI", "MC", "PD", "CA", "CC", "AE", "AS", "PR", "CO", "NP", "TR", "PE"]);
const SYNC_SENEADMIN_TYPES = new Set(["TR", "BT", "PR", "CO", "NP"]);

// El dinero viaja como decimal con hasta 2 decimales ("123.45") o entero
// ("250000"); ambas formas se aceptan.
function syncIsMoney(v, min, max) {
  if (typeof v !== "string" || !/^-?\d+(\.\d{1,2})?$/.test(v)) return false;
  const n = Number(v);
  return Number.isFinite(n) && n >= min && n <= max;
}
function syncIsInt(v, min, max) {
  if (typeof v !== "string" || !/^-?\d+$/.test(v)) return false;
  const n = Number(v);
  return Number.isSafeInteger(n) && n >= min && n <= max;
}
function syncIsHourMinute(v) {
  return typeof v === "string" && /^([01]\d|2[0-3]):[0-5]\d$/.test(v);
}
// M21 (auditoría 2026-12-07): una lista de periodos del TR es "-" (nada)
// o "AAAA-MM-DD/AAAA-MM-DD" separados por comas, con inicio <= fin y
// fechas reales. Un periodo mal escrito perdía días con goce en silencio.
function syncIsPeriodList(v) {
  if (typeof v !== "string" || v.length === 0) return false;
  if (v === "-") return true;
  const dateRe = /^\d{4}-\d{2}-\d{2}$/;
  for (const part of v.split(",")) {
    const slash = part.indexOf("/");
    if (slash <= 0) return false;
    const start = part.slice(0, slash);
    const end = part.slice(slash + 1);
    if (!dateRe.test(start) || !dateRe.test(end)) return false;
    const startMs = Date.parse(start + "T00:00:00.000Z");
    const endMs = Date.parse(end + "T00:00:00.000Z");
    if (!Number.isFinite(startMs) || !Number.isFinite(endMs) || startMs > endMs) return false;
  }
  return true;
}
// M21: el par sal+hash del PIN de VENTAS (PSL/PPH): sal 32 hex, hash 64 hex.
function syncIsHex(v, length) {
  return typeof v === "string" && new RegExp("^[0-9a-fA-F]{" + length + "}$").test(v);
}
// Ningún campo puede ser larguísimo (P, la lista de productos de una venta,
// admite hasta 4000 caracteres).
function syncBadFields(f) {
  for (const [k, v] of Object.entries(f)) {
    if (typeof v !== "string") return "campo " + k + " inválido";
    if (v.length > (k === "P" ? 4000 : 500)) return "campo " + k + " demasiado largo";
  }
  return null;
}

// Devuelve el detalle del primer problema, o null si el evento es válido
// para su lado. `from` es "VENTAS" o "SENEADMIN".
function validateSyncEventFields(type, from, f) {
  const tooLong = syncBadFields(f);
  if (tooLong) return tooLong;
  // La caja viaja en CADA evento (CAJ); si viene, debe ser dinero. Puede
  // ser negativa: hoy una corrección puede dejar la caja en negativo.
  if (f.CAJ !== undefined && !syncIsMoney(f.CAJ, -999999.99, 999999.99)) return "CAJ inválido en evento " + (f.ID || "");
  if (!syncIsInt(f.TS || "", 1000000000000, Date.now() + 7 * 24 * 3600 * 1000)) {
    return "TS fuera de rango en evento " + (f.ID || "");
  }
  const need = k => typeof f[k] === "string" && f[k].trim().length > 0;
  const forbid = k => f[k] !== undefined;
  switch (type) {
    case "V": {
      if (!need("D") || !need("P") || !need("TOT") || !need("TUR")) return "V requiere D, P, TOT y TUR";
      if (!syncIsMoney(f.TOT, -999999.99, 999999.99)) return "TOT inválido en evento " + f.ID;
      const items = f.P.split(",");
      if (items.length === 0) return "P vacío en evento " + f.ID;
      let allPositive = true;
      for (const item of items) {
        const sep = item.lastIndexOf(":");
        if (sep <= 0) return "P inválido en evento " + f.ID;
        const qty = item.slice(sep + 1);
        if (!syncIsInt(qty, -9999, 9999) || Number(qty) === 0) return "P inválido en evento " + f.ID;
        if (Number(qty) < 0) allPositive = false;
      }
      // Una venta (todo positivo) con total negativo o cero no es una
      // corrección: es un total falsificado.
      if (allPositive && Number(f.TOT) <= 0) return "venta con total no positivo en evento " + f.ID;
      return null;
    }
    case "IE":
      if (!need("P") || !syncIsInt(f.Q || "", 1, 999999)) return "IE requiere P y Q 1..999999";
      if (f.PAG !== undefined && !syncIsMoney(f.PAG, 0, 999999.99)) return "PAG inválido en evento " + f.ID;
      return null;
    case "IS":
      if (!need("P") || !syncIsInt(f.Q || "", 1, 999999)) return "IS requiere P y Q 1..999999";
      return null;
    case "SI":
      if (!need("P") || !need("NOM") || f.CAT === undefined || f.STOCK === undefined) return "SI requiere P, NOM, CAT y STOCK";
      if (!syncIsMoney(f.PRC || "", 0, 999999.99) || !syncIsInt(f.STOCK, 0, 999999)) return "SI con PRC o STOCK inválido";
      return null;
    case "MC":
      if (!need("P") || f.CAT === undefined) return "MC requiere P y CAT";
      if (!syncIsMoney(f.PRC || "", 0, 999999.99)) return "PRC inválido en evento " + f.ID;
      return null;
    case "PD":
      if (!need("P") || !syncIsInt(f.Q || "", 1, 999999) || f.M === undefined || f.D === undefined) return "PD requiere P, Q, M y D";
      return null;
    case "CA":
      if (!need("TUR") || !syncIsMoney(f.INI || "", 0, 999999.99)) return "CA requiere TUR e INI";
      if (f.TAR !== undefined && !syncIsInt(f.TAR, 0, 1440)) return "TAR inválido en evento " + f.ID;
      return null;
    case "CC":
      if (!need("TUR") || !syncIsMoney(f.ESP || "", 0, 999999.99)) return "CC requiere TUR y ESP";
      if (f.CON !== undefined && !syncIsMoney(f.CON, 0, 999999.99)) return "CON inválido en evento " + f.ID;
      return null;
    case "AE":
      if (!need("EMP") || !need("TUR") || !syncIsHourMinute(f.H || "")) return "AE requiere EMP, H (HH:mm) y TUR";
      if (f.TAR !== undefined && !syncIsInt(f.TAR, 0, 1440)) return "TAR inválido en evento " + f.ID;
      return null;
    case "AS":
      if (!need("EMP") || !need("TUR") || !syncIsHourMinute(f.H || "") || f.MOT === undefined) return "AS requiere EMP, H (HH:mm), TUR y MOT";
      return null;
    case "PR":
      if (!need("D")) return "PR requiere D";
      if (from === "VENTAS") {
        // Solicitud: VENTAS no puede mandar decisiones (campo R).
        if (forbid("R")) return "VENTAS no puede mandar decisiones PR";
        if (!need("EMP") || !syncIsMoney(f.IMP || "", 0.01, 999999.99) || f.M === undefined) return "PR de VENTAS requiere EMP, IMP y M";
      } else {
        // Decisión de SeneAdmin: R=S autoriza, R=N rechaza; sin importe.
        if (!/^[SN]$/.test(f.R || "")) return "PR de SeneAdmin requiere R=S o R=N";
        if (forbid("IMP")) return "una decisión PR no lleva IMP";
      }
      return null;
    case "CO":
      if (!need("D")) return "CO requiere D";
      if (from === "VENTAS") {
        if (forbid("R")) return "VENTAS no puede mandar decisiones CO";
        if (!need("EMP") || !need("P") || !syncIsInt(f.Q || "", 1, 9999) || !syncIsMoney(f.IMP || "", 0.01, 999999.99)) return "CO de VENTAS requiere EMP, P, Q e IMP";
      } else {
        if (!/^[SN]$/.test(f.R || "")) return "CO de SeneAdmin requiere R=S o R=N";
        if (forbid("IMP") || forbid("P") || forbid("Q")) return "una decisión CO no lleva IMP, P ni Q";
      }
      return null;
    case "NP":
      if (!need("EMP") || !need("PER") || (f.PER || "").length > 20) return "NP requiere EMP y PER";
      if (!syncIsMoney(f.NET || "", 0, 999999.99)) return "NET inválido en evento " + f.ID;
      return null;
    case "TR": {
      if (!need("EMP")) return "TR requiere EMP";
      if (f.SUE !== undefined && !syncIsMoney(f.SUE, 0, 99999999.99)) return "SUE inválido en evento " + f.ID;
      if (f.DIA !== undefined && !syncIsInt(f.DIA, 1, 7)) return "DIA inválido en evento " + f.ID;
      if (f.HOR !== undefined && !syncIsInt(f.HOR, 1, 24)) return "HOR inválido en evento " + f.ID;
      if (f.FCH !== undefined && !syncIsInt(f.FCH, 1, 99999999999999)) return "FCH inválido en evento " + f.ID;
      if (f.TOL !== undefined && !syncIsInt(f.TOL, 0, 120)) return "TOL inválido en evento " + f.ID;
      if (f.ACT !== undefined && f.ACT !== "0" && f.ACT !== "1") return "ACT inválido en evento " + f.ID;
      if (f.HE !== undefined && !syncIsHourMinute(f.HE)) return "HE inválida en evento " + f.ID;
      if (f.HX !== undefined && !syncIsHourMinute(f.HX)) return "HX inválida en evento " + f.ID;
      if (f.HE !== undefined && f.HX !== undefined && f.HE >= f.HX) return "HE debe ser antes que HX en evento " + f.ID;
      if (f.DLAB !== undefined) {
        const days = f.DLAB.split(",");
        if (days.length === 0 || days.length > 7 || days.some(d => !syncIsInt(d, 1, 7))) return "DLAB inválido en evento " + f.ID;
      }
      // M21: los campos nuevos del TR (VAG/PEG/VAC/PER/PSL/PPH) ya no
      // pasan sin comprobar: un periodo mal escrito perdía días con
      // goce sin error ni aviso (la nómina pagaba $0 por un día con
      // goce). Igual que ya se validan HE/HX/TOL.
      if (f.VAG !== undefined && !syncIsPeriodList(f.VAG)) return "VAG inválido en evento " + f.ID;
      if (f.PEG !== undefined && !syncIsPeriodList(f.PEG)) return "PEG inválido en evento " + f.ID;
      if (f.VAC !== undefined && !syncIsPeriodList(f.VAC)) return "VAC inválido en evento " + f.ID;
      if (f.PER !== undefined && !syncIsPeriodList(f.PER)) return "PER inválido en evento " + f.ID;
      if (f.PSL !== undefined && !syncIsHex(f.PSL, 32)) return "PSL inválido en evento " + f.ID;
      if (f.PPH !== undefined && !syncIsHex(f.PPH, 64)) return "PPH inválido en evento " + f.ID;
      return null;
    }
    case "PE":
      if (!need("P")) return "PE requiere P";
      return null;
    case "BT":
      if (!need("EMP")) return "BT requiere EMP";
      return null;
    default:
      return "T no reconocido: " + type;
  }
}

// Interpreta un paquete [SYNC]. Devuelve { header, events, invalid } o
// { error } con el detalle del primer problema estructural (paquete vacío,
// cabecera mala, N distinto del número de eventos). Los eventos con
// problema NO rechazan el paquete entero (M17, auditoría 2026-12-07:
// un solo evento inválido bloqueaba toda la subida): los válidos se
// guardan y los inválidos se reportan por ID en `invalid`, como ya se
// hace con `conflicts`, para que el emisor los aparte y no los reenvíe.
function parseSyncPackage(text, installationId) {
  if (typeof text !== "string" || text.trim().length === 0) {
    return { error: "paquete vacío" };
  }

  const lines = text.replace(/\r\n/g, "\n").replace(/\r/g, "\n").split("\n");
  const first = lines.findIndex(l => l.trim().length > 0);

  if (first < 0 || lines[first].trim() !== "[SYNC]") {
    return { error: "el paquete debe empezar con [SYNC]" };
  }

  let last = lines.length - 1;

  while (last > first && lines[last].trim().length === 0) last--;

  if (lines[last].trim() !== "[/SYNC]") {
    return { error: "el paquete debe terminar con [/SYNC]" };
  }

  const header = {};
  const ecLines = [];

  for (let i = first + 1; i < last; i++) {
    const line = lines[i].trim();

    if (!line) continue;

    if (line.startsWith("[EC]")) {
      ecLines.push(line);
      continue;
    }

    const eq = line.indexOf("=");

    if (eq > 0) {
      header[line.slice(0, eq).trim()] = line.slice(eq + 1).trim();
      continue;
    }

    return { error: "línea no reconocida: " + line.slice(0, 40) };
  }

  if (header.V !== "1") return { error: "V debe ser 1" };
  if (header.FROM !== "VENTAS" && header.FROM !== "SENEADMIN") return { error: "FROM debe ser VENTAS o SENEADMIN" };
  if (!((header.FROM === "VENTAS" && header.TO === "SENEADMIN") || (header.FROM === "SENEADMIN" && header.TO === "VENTAS"))) return { error: "TO no corresponde con FROM" };

  if (header.INST !== undefined && header.INST !== "" && header.INST !== installationId) {
    return { error: "INST no coincide con installation_id" };
  }

  if (!SYNC_BATCH.test(header.BATCH || "")) {
    return { error: "BATCH debe tener 6 dígitos" };
  }

  if (!/^\d+$/.test(header.N || "") || Number(header.N) !== ecLines.length) {
    return { error: "N debe ser igual al número de eventos [EC]" };
  }

  if (ecLines.length === 0) {
    return { error: "el paquete no trae eventos [EC]" };
  }

  // Los eventos se interpretan ya con FROM conocido (A14): cada lado solo
  // puede mandar sus tipos, con sus campos y rangos. Un evento con
  // problema no tira el paquete: queda en `invalid` con su ID y su
  // detalle, y los demás se guardan (M17).
  const events = [];
  const invalid = [];
  for (const line of ecLines) {
    const parsed = parseSyncEvent(line, header.FROM);
    if (parsed.error) {
      const idMatch = line.match(/ID=([^|]*)/);
      invalid.push({ id: idMatch ? idMatch[1] : "", detail: parsed.error });
      continue;
    }
    events.push(parsed.event);
  }

  return { header, events, invalid };
}

// Interpreta una línea [EC]. Devuelve { event } o { error }.
function parseSyncEvent(line, from) {
  const rest = line.slice(4).trim();

  if (!rest.startsWith("ID=")) {
    return { error: "el evento debe empezar con ID=" };
  }

  const fields = {};

  for (const part of rest.split("|")) {
    const eq = part.indexOf("=");

    if (eq <= 0) {
      return { error: "campo sin = en evento: " + part.slice(0, 20) };
    }

    fields[part.slice(0, eq).trim()] = part.slice(eq + 1);
  }

  if (!SYNC_EVENT_ID.test(fields.ID || "")) {
    return { error: "ID con formato inválido: " + (fields.ID || "") };
  }

  if (!SYNC_EVENT_TYPES.has(fields.T || "")) {
    return { error: "T no reconocido: " + (fields.T || "") };
  }

  if (!/^\d+$/.test(fields.TS || "")) {
    return { error: "TS debe ser numérico en evento " + fields.ID };
  }

  // A14: cada lado solo puede mandar sus tipos, y cada tipo solo con sus
  // campos y rangos. Un evento de otro lado no se guarda: queda en
  // `invalid` (M17) para que el emisor lo aparte, sin bloquear al resto
  // del paquete.
  const allowed = from === "SENEADMIN" ? SYNC_SENEADMIN_TYPES : SYNC_VENTAS_TYPES;
  if (!allowed.has(fields.T)) {
    return { error: "T " + fields.T + " no permitido para " + from + " en evento " + fields.ID };
  }

  const fieldError = validateSyncEventFields(fields.T, from, fields);
  if (fieldError) return { error: fieldError };

  return { event: { id: fields.ID, type: fields.T, ec: line.trim() } };
}

// POST /sync/upload { installation_id, package }
// Guarda cada evento con INSERT OR IGNORE por event_id: un reenvío con
// otro BATCH no duplica. Un ID que ya existe con OTRO contenido se rechaza
// (B21) sin guardar ese evento; el resto del paquete sí se guarda.
// Responde { ok, batch, received, stored, duplicates, conflicts, invalid, signed }.
// `invalid` (M17) son los eventos con problema, por ID y detalle: no se
// guardaron, pero tampoco bloquearon a los válidos del mismo paquete.
async function syncUpload(request, env, pre, ctx) {
  const body = pre?.body;
  if (!body || typeof body !== "object") {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  const rawInstallationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  await ensureSyncTables(env.DB);
  // Rebind: SeneAdmin puede subir con el id viejo del vínculo original;
  // se guarda bajo el id actual para que VENTAS lo encuentre. La
  // comprobación INST del paquete usa el id tal como llegó (raw).
  const installationId = await resolveSyncInstallationId(env.DB, rawInstallationId);
  const auth = await syncBusiness(env.DB, installationId);

  if (auth.error) return auth.error;

  // A13: si la llamada trae firma, debe verificar con el código de
  // activación; sin firma se acepta (modo transición).
  const sig = await verifySyncSignature(request, env, pre.rawText, auth.business);
  if (sig.error) return sig.error;

  const parsed = parseSyncPackage(body.package, rawInstallationId);

  if (parsed.error) {
    return json({ ok: false, error: "PAQUETE_INVALIDO", detail: parsed.error }, 400);
  }

  // B21: un ID duplicado con contenido distinto no es un reenvío: se
  // rechaza ese evento (no se guarda) y se avisa en `conflicts`. Con el
  // mismo contenido es el duplicado silencioso de siempre.
  const ids = parsed.events.map(ev => ev.id);
  const existing = await env.DB.prepare(
    "SELECT event_id, ec FROM sync_events WHERE event_id IN (" + ids.map(() => "?").join(",") + ")"
  ).bind(...ids).all();
  const existingById = new Map((existing?.results || []).map(r => [r.event_id, r.ec]));
  const conflicts = [];
  const toInsert = [];
  for (const ev of parsed.events) {
    const prev = existingById.get(ev.id);
    if (prev === undefined) { toInsert.push(ev); continue; }
    if (prev !== ev.ec) conflicts.push(ev.id);
  }

  const createdAt = nowIso();
  const statements = toInsert.map(ev => env.DB.prepare(
    "INSERT OR IGNORE INTO sync_events (event_id, installation_id, business_id, batch, type, ec, status, created_at, acked_at, direction) VALUES (?,?,?,?,?,?,'pending',?,NULL,?)"
  ).bind(ev.id, installationId, auth.business.id, parsed.header.BATCH, ev.type, ev.ec, createdAt, parsed.header.FROM));

  const results = toInsert.length > 0 ? await env.DB.batch(statements) : [];
  const stored = results.reduce((n, r) => n + (r?.meta?.changes === 1 ? 1 : 0), 0);
  const received = parsed.events.length;

  // B22: la secuencia de inserción es el rowid (el orden real de llegada,
  // no el reloj del teléfono). Se fija tras insertar; las filas viejas ya
  // la tienen por el backfill de ensureSyncTables.
  if (stored > 0) {
    await env.DB.prepare(
      "UPDATE sync_events SET seq=rowid WHERE seq IS NULL AND event_id IN (" + toInsert.map(() => "?").join(",") + ")"
    ).bind(...toInsert.map(ev => ev.id)).run();
  }

  // Aviso push (best-effort): si se guardó al menos un evento nuevo, avisa
  // al instante a quien recibe, para que tome el paquete sin pedir nada.
  // L6 (auditoría 2026-12-07): el push NO se espera en línea dentro de
  // /sync/upload (llegaba a ~20 s de espera): se lanza en segundo plano
  // con ctx.waitUntil y la respuesta sale de inmediato. Sin ctx (fuera de
  // Workers) se espera como antes, para no perder el aviso.
  // Nunca cambia ni rompe esta respuesta (ver notifySeneAdminSync y
  // notifyVentasSync).
  if (stored > 0) {
    const notify = parsed.header.FROM === "SENEADMIN"
      ? notifyVentasSync(env, installationId, parsed.header.BATCH)
      : notifySeneAdminSync(env, installationId, parsed.header.BATCH);
    if (ctx && typeof ctx.waitUntil === "function") ctx.waitUntil(notify);
    else await notify;
  }

  return json({ ok: true, batch: parsed.header.BATCH, received, stored, duplicates: received - stored - conflicts.length, conflicts, invalid: parsed.invalid || [], signed: sig.signed });
}

// POST /sync/pending { installation_id, limit? } — SeneAdmin pide los
// pendientes VENTAS→SeneAdmin. POST /sync/pending-ventas — VENTAS pide
// los pendientes SENEADMIN→VENTAS. Devuelve los pendientes de esa
// instalación ordenados por secuencia de inserción (B22), reconstruidos como paquete
// [SYNC]. BATCH = contador de pull de sync_state (se incrementa por cada
// pull no vacío; lo comparten ambas direcciones). Sin pendientes:
// { ok: true, batch: null, count: 0, package: null }.
// Paginación (M26): limit por defecto 100, máximo 1000; con after_seq se
// sigue desde esa secuencia (responde has_more y next_after_seq).
// Los eventos en espera de reintento (retry_at futuro, A12) no se entregan
// hasta que les toca.
async function syncPending(request, env, direction, pre) {
  const body = pre?.body;
  if (!body || typeof body !== "object") {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  let installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  await ensureSyncTables(env.DB);
  // Rebind: SeneAdmin puede pedir con el id viejo del vínculo original;
  // a partir de aquí todo usa el id actual (al que apunta el rebind).
  installationId = await resolveSyncInstallationId(env.DB, installationId);
  const auth = await syncBusiness(env.DB, installationId);

  if (auth.error) return auth.error;

  // A13: si la llamada trae firma, debe verificar; sin firma se acepta
  // (modo transición).
  const sig = await verifySyncSignature(request, env, pre.rawText, auth.business);
  if (sig.error) return sig.error;

  let limit = Number(body.limit);

  if (!Number.isSafeInteger(limit) || limit < 1) limit = 100;
  if (limit > 1000) limit = 1000;

  // M26: paginación por secuencia de inserción (B22).
  const afterSeq = Number(body.after_seq);
  const useAfterSeq = Number.isSafeInteger(afterSeq) && afterSeq >= 0;

  // Solo la dirección pedida: las filas viejas (direction NULL) son
  // todas VENTAS→SeneAdmin, así que solo aparecen en /sync/pending.
  const dirFilter = direction === "SENEADMIN"
    ? "direction='SENEADMIN'"
    : "(direction='VENTAS' OR direction IS NULL)";
  // A12: los eventos en espera de reintento no se entregan hasta que les toca.
  const params = [installationId, nowIso()];
  if (useAfterSeq) params.push(afterSeq);
  params.push(limit + 1);
  const rows = await env.DB.prepare(
    "SELECT event_id, ec, seq FROM sync_events WHERE installation_id=? AND status='pending' AND " + dirFilter + " AND (retry_at IS NULL OR retry_at<=?)" +
    (useAfterSeq ? " AND seq>?" : "") +
    " ORDER BY seq ASC, rowid ASC LIMIT ?"
  ).bind(...params).all();

  const found = rows?.results || [];
  const hasMore = found.length > limit;
  const pending = hasMore ? found.slice(0, limit) : found;

  if (pending.length === 0) {
    return json({ ok: true, batch: null, count: 0, package: null, has_more: false, next_after_seq: null, signed: sig.signed });
  }

  const state = await env.DB.prepare(
    "SELECT last_pull_batch FROM sync_state WHERE installation_id=?"
  ).bind(installationId).first();

  const next = (Number(state?.last_pull_batch) || 0) + 1;

  await env.DB.prepare(
    "INSERT INTO sync_state (installation_id, last_pull_batch, updated_at) VALUES (?,?,?) ON CONFLICT(installation_id) DO UPDATE SET last_pull_batch=excluded.last_pull_batch, updated_at=excluded.updated_at"
  ).bind(installationId, next, nowIso()).run();

  const batch = String(next).padStart(6, "0");
  const from = direction === "SENEADMIN" ? "SENEADMIN" : "VENTAS";
  const to = direction === "SENEADMIN" ? "VENTAS" : "SENEADMIN";
  const lines = ["[SYNC]", "V=1", "FROM=" + from, "TO=" + to,
    "INST=" + installationId, "BATCH=" + batch, "N=" + pending.length];

  for (const row of pending) lines.push(row.ec);

  lines.push("[/SYNC]");

  const lastSeq = pending[pending.length - 1].seq;
  return json({ ok: true, batch, count: pending.length, package: lines.join("\n"), has_more: hasMore, next_after_seq: (typeof lastSeq === "number" ? lastSeq : null), signed: sig.signed });
}

// POST /sync/ack { installation_id, batch, ok: [ids], error: [ids], direction? }
// Marca como 'acked' solo los IDs de ok que pertenezcan a esa instalación,
// estén pendientes Y sean de la dirección que confirma (B24): direction
// "SENEADMIN" = los confirma VENTAS; "VENTAS" (o ausente, el caso viejo
// de SeneAdmin) = los confirma SeneAdmin. Los de error NO se pierden
// (A12): quedan pendientes y se re-entregan tras una espera creciente;
// solo tras 10 intentos fallidos pasan a 'error' terminal. Un tipo que
// quien confirma no entiende (de una versión futura) nunca va a error
// terminal: queda pendiente con re-entrega en 1 h.
async function syncAck(request, env, pre) {
  const body = pre?.body;
  if (!body || typeof body !== "object") {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  let installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  await ensureSyncTables(env.DB);
  // Rebind: SeneAdmin puede confirmar con el id viejo del vínculo original.
  installationId = await resolveSyncInstallationId(env.DB, installationId);
  const auth = await syncBusiness(env.DB, installationId);

  if (auth.error) return auth.error;

  // A13: si la llamada trae firma, debe verificar; sin firma se acepta
  // (modo transición).
  const sig = await verifySyncSignature(request, env, pre.rawText, auth.business);
  if (sig.error) return sig.error;

  const batch = typeof body.batch === "string" ? body.batch.trim() : "";

  if (typeof body.batch !== "string" || !Array.isArray(body.ok) || !Array.isArray(body.error)) {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  // B24: la dirección que se confirma. Sin direction se asume VENTAS
  // (SeneAdmin confirmando, el comportamiento viejo). Un actor solo puede
  // confirmar eventos de su propia dirección.
  const ackDir = body.direction === "SENEADMIN" ? "SENEADMIN" : "VENTAS";
  const dirFilter = ackDir === "SENEADMIN"
    ? "direction='SENEADMIN'"
    : "(direction='VENTAS' OR direction IS NULL)";

  const okIds = body.ok.filter(id => typeof id === "string" && id.length > 0);
  const errorIds = body.error.filter(id => typeof id === "string" && id.length > 0);

  const ackedAt = nowIso();
  const acked = [];
  const errored = [];
  const deferred = [];

  if (okIds.length > 0) {
    const results = await env.DB.batch(okIds.map(id => env.DB.prepare(
      "UPDATE sync_events SET status='acked', acked_at=? WHERE installation_id=? AND event_id=? AND status='pending' AND " + dirFilter
    ).bind(ackedAt, installationId, id)));

    results.forEach((r, i) => {
      if (r?.meta?.changes === 1) acked.push(okIds[i]);
    });
  }

  // A12: un error ya no es pérdida permanente. El evento queda pendiente
  // y se re-entrega tras una espera creciente (1 min, 5 min, 15 min, 1 h,
  // 6 h); solo tras 10 intentos fallidos pasa a 'error' terminal. Un tipo
  // que quien confirma no entiende (de una versión futura) nunca va a
  // error terminal: queda pendiente con re-entrega en 1 h, sin contar
  // intento, hasta que una versión lo entienda.
  if (errorIds.length > 0) {
    const typeRows = await env.DB.prepare(
      "SELECT event_id, type, error_count FROM sync_events WHERE installation_id=? AND event_id IN (" + errorIds.map(() => "?").join(",") + ") AND status='pending' AND " + dirFilter
    ).bind(installationId, ...errorIds).all();
    const byId = new Map((typeRows?.results || []).map(r => [r.event_id, r]));
    const understood = ackDir === "SENEADMIN" ? SYNC_SENEADMIN_TYPES : SYNC_VENTAS_TYPES;
    const updates = [];
    const meta = [];
    for (const id of errorIds) {
      const row = byId.get(id);
      if (!row) continue;
      const count = (Number(row.error_count) || 0) + 1;
      if (!understood.has(row.type)) {
        updates.push(env.DB.prepare(
          "UPDATE sync_events SET retry_at=? WHERE installation_id=? AND event_id=? AND status='pending' AND " + dirFilter
        ).bind(retryAtIso(3600), installationId, id));
        meta.push({ id, kind: "deferred" });
      } else if (count >= SYNC_ACK_MAX_ATTEMPTS) {
        updates.push(env.DB.prepare(
          "UPDATE sync_events SET status='error', acked_at=?, error_count=? WHERE installation_id=? AND event_id=? AND status='pending' AND " + dirFilter
        ).bind(ackedAt, count, installationId, id));
        meta.push({ id, kind: "errored" });
      } else {
        updates.push(env.DB.prepare(
          "UPDATE sync_events SET error_count=?, retry_at=? WHERE installation_id=? AND event_id=? AND status='pending' AND " + dirFilter
        ).bind(count, retryAtIso(retryDelaySeconds(count)), installationId, id));
        meta.push({ id, kind: "deferred" });
      }
    }
    if (updates.length > 0) {
      const results = await env.DB.batch(updates);
      results.forEach((r, i) => {
        if (r?.meta?.changes === 1) {
          if (meta[i].kind === "errored") errored.push(meta[i].id);
          else deferred.push(meta[i].id);
        }
      });
    }
  }

  const pendingRow = await env.DB.prepare(
    "SELECT COUNT(*) AS n FROM sync_events WHERE installation_id=? AND status='pending' AND " + dirFilter
  ).bind(installationId).first();

  return json({ ok: true, batch, acked, errored, deferred, still_pending: Number(pendingRow?.n) || 0, direction: ackDir, signed: sig.signed });
}

// ---------------------------------------------------------------------------
// Aviso push FCM a SeneAdmin (2026-11-30).
//
// Cuando SENE VENTAS sube un paquete [SYNC], el servidor avisa AL INSTANTE
// al teléfono de SeneAdmin con un mensaje FCM de datos, para que SeneAdmin
// tome el paquete luego luego sin pedir nada. El chequeo cada 15 min queda
// solo de respaldo.
//
// SeneAdmin registra su token FCM con POST /sync/register-push (un token por
// installation_id, ligado a la licencia activa; si el token cambia, se
// reemplaza). El secreto FCM_SERVICE_ACCOUNT_JSON es el JSON completo de la
// cuenta de servicio de Firebase (project_id, client_email, private_key);
// sin él, el aviso se salta con console.warn y el upload sigue normal.
// El envío usa la API HTTP v1 de FCM con OAuth2: un JWT RS256 firmado con
// la clave de la cuenta de servicio (crypto.subtle) se cambia por un
// access_token, que se guarda en memoria y se reutiliza hasta que caduca.
//
// BEST-EFFORT (como notifyGuardianOwner): si no hay token, si el secreto
// falta o si FCM rechaza el envío, esto NUNCA rompe ni cambia la respuesta
// de /sync/upload: solo queda un console.warn y el paquete ya está guardado.
// ---------------------------------------------------------------------------

const FCM_PROJECT_ID = "sene-eb450";
const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const FCM_TOKEN_URL = "https://oauth2.googleapis.com/token";

// Access token de FCM en memoria (módulo): se reutiliza hasta que caduca.
let fcmAccess = null; // { token, expiresAtMs }

// POST /sync/register-push { installation_id, fcm_token, app? }
// A13: una llamada firmada demuestra posesión de la clave de la
// instalación; sin firma se acepta (modo transición).
// Guarda (o reemplaza) el token FCM de esa instalación para esa app
// (app: "SENEADMIN" por omisión — la app vieja no lo manda — o "VENTAS").
// Cada app tiene su propio token: el de VENTAS vive en push_tokens_ventas
// para no pisar el de SeneAdmin (comparten installation_id).
// Responde { ok: true, signed }.
async function syncRegisterPush(request, env, pre) {
  const body = pre?.body;
  if (!body || typeof body !== "object") {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  let installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  const fcmToken = typeof body.fcm_token === "string" ? body.fcm_token.trim() : "";
  const app = typeof body.app === "string" && body.app.trim() === "VENTAS" ? "VENTAS" : "SENEADMIN";

  if (!validText(installationId, 20, 100) || fcmToken.length === 0 || fcmToken.length > 4096) {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  await ensureSyncTables(env.DB);
  // Rebind: SeneAdmin puede registrar su token con el id viejo del vínculo
  // original; el token se guarda bajo el id actual.
  installationId = await resolveSyncInstallationId(env.DB, installationId);
  const auth = await syncBusiness(env.DB, installationId);

  if (auth.error) return auth.error;

  // A13: una llamada firmada demuestra posesión de la clave de la
  // instalación; sin firma se acepta (modo transición).
  const sig = await verifySyncSignature(request, env, pre.rawText, auth.business);
  if (sig.error) return sig.error;

  if (app === "VENTAS") {
    await env.DB.prepare(
      "INSERT INTO push_tokens_ventas (installation_id, fcm_token, updated_at) VALUES (?,?,?) ON CONFLICT(installation_id) DO UPDATE SET fcm_token=excluded.fcm_token, updated_at=excluded.updated_at"
    ).bind(installationId, fcmToken, nowIso()).run();
  } else {
    await env.DB.prepare(
      "INSERT INTO push_tokens (installation_id, fcm_token, updated_at) VALUES (?,?,?) ON CONFLICT(installation_id) DO UPDATE SET fcm_token=excluded.fcm_token, updated_at=excluded.updated_at"
    ).bind(installationId, fcmToken, nowIso()).run();
  }

  return json({ ok: true, signed: sig.signed });
}

// Convierte una clave privada PEM (PKCS8) a bytes.
function pemToBytes(pem) {
  const body = String(pem)
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  const raw = atob(body);
  return Uint8Array.from(raw, c => c.charCodeAt(0));
}

// JWT RS256 para OAuth2 (cuenta de servicio): header { alg RS256, typ JWT },
// claims { iss: client_email, scope: firebase.messaging,
// aud: oauth2.googleapis.com/token, iat, exp: iat + 3600 }.
async function buildServiceAccountJwt(serviceAccount) {
  const nowSec = Math.floor(Date.now() / 1000);
  const header = b64urlEncode(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = b64urlEncode(new TextEncoder().encode(JSON.stringify({
    iss: serviceAccount.client_email,
    scope: FCM_SCOPE,
    aud: FCM_TOKEN_URL,
    iat: nowSec,
    exp: nowSec + 3600
  })));
  const unsigned = header + "." + claims;
  const key = await crypto.subtle.importKey(
    "pkcs8", pemToBytes(serviceAccount.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const signature = new Uint8Array(await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)));
  return unsigned + "." + b64urlEncode(signature);
}

// Access token de FCM (OAuth2). Devuelve null si el secreto no está
// configurado o está incompleto (el aviso se salta, no es error).
async function getFcmAccessToken(env) {
  if (fcmAccess && fcmAccess.expiresAtMs > Date.now() + 60000) return fcmAccess.token;

  let serviceAccount;

  try {
    serviceAccount = JSON.parse(env.FCM_SERVICE_ACCOUNT_JSON || "");
  } catch {
    console.warn("fcm: secreto FCM_SERVICE_ACCOUNT_JSON no configurado o inválido, aviso no enviado");
    return null;
  }

  if (!serviceAccount || typeof serviceAccount.client_email !== "string" ||
      typeof serviceAccount.private_key !== "string") {
    console.warn("fcm: secreto FCM_SERVICE_ACCOUNT_JSON incompleto, aviso no enviado");
    return null;
  }

  const jwt = await buildServiceAccountJwt(serviceAccount);
  const response = await fetch(FCM_TOKEN_URL, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + encodeURIComponent(jwt),
    signal: AbortSignal.timeout(10000)
  });

  if (!response.ok) {
    // L7 (auditoría 2026-12-07): un 401 invalida la caché: el token
    // guardado ya no vale y no debe seguir usándose hasta caducar
    // (máx. 1 h); el siguiente aviso pide uno nuevo.
    if (response.status === 401) fcmAccess = null;
    throw new Error("token HTTP " + response.status);
  }

  const data = await response.json();

  if (!data.access_token) throw new Error("sin access_token");

  fcmAccess = { token: data.access_token, expiresAtMs: Date.now() + (Number(data.expires_in) || 3600) * 1000 };
  return fcmAccess.token;
}

// Mensaje FCM de datos: SeneAdmin lo recibe aunque la app esté en segundo
// plano y dispara el sync al instante. Sin notificación visible.
function buildFcmMessage(token, batch) {
  return { message: { token, data: { type: "sync", batch }, android: { priority: "high" } } };
}

// L7 (auditoría 2026-12-07): pushTable es la tabla del token de esa app
// ("push_tokens" SeneAdmin o "push_tokens_ventas" VENTAS); solo se borra
// el token muerto de esa tabla, nunca de la otra app.
async function sendFcmSyncPush(env, token, batch, installationId, pushTable) {
  const accessToken = await getFcmAccessToken(env);

  if (!accessToken) return false;

  const response = await fetch("https://fcm.googleapis.com/v1/projects/" + FCM_PROJECT_ID + "/messages:send", {
    method: "POST",
    headers: { "Content-Type": "application/json", "Authorization": "Bearer " + accessToken },
    body: JSON.stringify(buildFcmMessage(token, batch)),
    signal: AbortSignal.timeout(10000)
  });

  if (!response.ok) {
    let snippet = "";
    try { snippet = (await response.text()).slice(0, 200); } catch {}
    console.warn("fcm: envío rechazado HTTP " + response.status + " " + snippet);
    // L7: un 401 invalida la caché del access token: ya no vale y el
    // siguiente aviso pide uno nuevo, en vez de fallar hasta caducar.
    if (response.status === 401) fcmAccess = null;
    // L7: token muerto (404 o UNREGISTERED): se borra de su tabla para
    // no reintentarlo en cada subida. Se vuelve a registrar solo al
    // abrir la app, que es lo que ya lo repara hoy.
    if ((response.status === 404 || snippet.includes("UNREGISTERED")) && installationId) {
      const table = pushTable === "push_tokens_ventas" ? "push_tokens_ventas" : "push_tokens";
      try {
        await env.DB.prepare("DELETE FROM " + table + " WHERE installation_id=?").bind(installationId).run();
        console.warn("fcm: token muerto borrado de " + table);
      } catch (error) {
        console.warn("fcm: no se pudo borrar el token muerto: " + (error?.message || error));
      }
    }
    return false;
  }

  return true;
}

// Best-effort: avisa a SeneAdmin de que llegó un paquete [SYNC] nuevo.
// Si no hay token registrado o el envío falla, solo queda un console.warn.
async function notifySeneAdminSync(env, installationId, batch) {
  try {
    const row = await env.DB.prepare(
      "SELECT fcm_token FROM push_tokens WHERE installation_id=?"
    ).bind(installationId).first();

    if (!row?.fcm_token) {
      console.warn("fcm: sin token registrado para la instalación, aviso no enviado");
      return false;
    }

    return await sendFcmSyncPush(env, row.fcm_token, batch, installationId, "push_tokens");
  } catch (error) {
    console.warn("fcm: no se pudo avisar a SeneAdmin: " + (error?.message || error));
    return false;
  }
}

// Best-effort: avisa a SENE VENTAS de que llegó un paquete [SYNC] inverso.
// Si no hay token registrado o el envío falla, solo queda un console.warn.
async function notifyVentasSync(env, installationId, batch) {
  try {
    const row = await env.DB.prepare(
      "SELECT fcm_token FROM push_tokens_ventas WHERE installation_id=?"
    ).bind(installationId).first();

    if (!row?.fcm_token) {
      console.warn("fcm: sin token de VENTAS registrado para la instalación, aviso no enviado");
      return false;
    }

    return await sendFcmSyncPush(env, row.fcm_token, batch, installationId, "push_tokens_ventas");
  } catch (error) {
    console.warn("fcm: no se pudo avisar a SENE VENTAS: " + (error?.message || error));
    return false;
  }
}

// POST /sync/status { installation_id, since?, since_id?, limit? }
// Para que VENTAS se entere de lo confirmado por SeneAdmin.
// Sin `since` (llamada vieja): los 500 confirmados más recientes, como
// antes, más has_more y acked_total. Con `since` (marca de agua ISO de
// acked_at + since_id de desempate): paginación por fecha de confirmación
// (A11) — devuelve los confirmados posteriores a la marca, en orden
// ascendente, hasta `limit` (por defecto 500, máximo 5000), con has_more
// y next_since/next_since_id para seguir. Así la cola local se vacía
// aunque haya más de 500 confirmados entre dos consultas.
// L15 (auditoría 2026-12-07): next_since/next_since_id se devuelven
// siempre (también en modo viejo, con el confirmado más viejo de la
// página), para que el cliente guarde la marca de agua y no barra el
// historial completo desde 1970 en cada envío.
async function syncStatus(request, env, pre) {
  const body = pre?.body;
  if (!body || typeof body !== "object") {
    return json({ ok: false, error: "DATOS_INVALIDOS" }, 400);
  }

  const installationId = typeof body.installation_id === "string" ? body.installation_id.trim() : "";
  const auth = await syncBusiness(env.DB, installationId);

  if (auth.error) return auth.error;

  await ensureSyncTables(env.DB);

  // A13: si la llamada trae firma, debe verificar; sin firma se acepta
  // (modo transición).
  const sig = await verifySyncSignature(request, env, pre.rawText, auth.business);
  if (sig.error) return sig.error;

  // Solo la dirección VENTAS→SeneAdmin: VENTAS pregunta aquí por sus
  // propios envíos; los eventos inversos confirmados por VENTAS no
  // deben aparecer como confirmados de su cola local.
  const dirFilter = "(direction='VENTAS' OR direction IS NULL)";

  const totalRow = await env.DB.prepare(
    "SELECT COUNT(*) AS n FROM sync_events WHERE installation_id=? AND status='acked' AND " + dirFilter
  ).bind(installationId).first();
  const ackedTotal = Number(totalRow?.n) || 0;

  const pendingRow = await env.DB.prepare(
    "SELECT COUNT(*) AS n FROM sync_events WHERE installation_id=? AND status='pending' AND " + dirFilter
  ).bind(installationId).first();

  // M16 (auditoría 2026-12-07): los eventos en error terminal (10
  // intentos fallidos, A12) nunca se vuelven a entregar y /sync/status
  // no los mencionaba: el emisor los re-subía para siempre sin saber
  // que estaban perdidos. Se informan aquí para que el emisor deje de
  // reenviarlos y los marque visibles.
  const erroredRows = await env.DB.prepare(
    "SELECT event_id FROM sync_events WHERE installation_id=? AND status='error' AND " + dirFilter + " ORDER BY acked_at ASC LIMIT 5000"
  ).bind(installationId).all();
  const errored = (erroredRows?.results || []).map(r => r.event_id);

  const since = typeof body.since === "string" ? body.since.trim() : "";
  const sinceMs = since ? Date.parse(since) : NaN;

  if (!Number.isNaN(sinceMs)) {
    // Modo marca de agua (A11): confirmados posteriores a (since,
    // since_id), en orden ascendente, hasta `limit` (por defecto 500,
    // máximo 5000). El cliente repite con next_since/next_since_id
    // hasta has_more=false; así la cola local se vacía aunque haya
    // más de 500 confirmados entre dos consultas.
    let limit = Number(body.limit);
    if (!Number.isSafeInteger(limit) || limit < 1) limit = 500;
    if (limit > 5000) limit = 5000;
    const sinceId = typeof body.since_id === "string" ? body.since_id : "";
    const rows = await env.DB.prepare(
      "SELECT event_id, acked_at FROM sync_events WHERE installation_id=? AND status='acked' AND " + dirFilter +
      " AND (acked_at>? OR (acked_at=? AND event_id>?)) ORDER BY acked_at ASC, event_id ASC LIMIT ?"
    ).bind(installationId, since, since, sinceId, limit + 1).all();
    const found = rows?.results || [];
    const hasMore = found.length > limit;
    const page = hasMore ? found.slice(0, limit) : found;
    const last = page.length > 0 ? page[page.length - 1] : null;
    // L15 (auditoría 2026-12-07): next_since/next_since_id se devuelven
    // siempre (no solo con has_more), como cursor del último confirmado
    // de la página: el cliente guarda esa marca de agua y el siguiente
    // ciclo pide solo los confirmados posteriores, sin barrer el
    // historial completo desde 1970.
    return json({
      ok: true,
      acked: page.map(r => r.event_id),
      errored,
      pending_count: Number(pendingRow?.n) || 0,
      acked_total: ackedTotal,
      has_more: hasMore,
      next_since: last ? last.acked_at : null,
      next_since_id: last ? last.event_id : null,
      signed: sig.signed
    });
  }

  // Modo viejo (sin marca de agua): los 500 confirmados más recientes,
  // como antes, más has_more y acked_total para detectar el tope.
  // L15: también se devuelve el cursor del confirmado más viejo de la
  // página (next_since/next_since_id), para que el cliente siembre su
  // marca de agua y los ciclos siguientes usen el modo marca de agua
  // en vez de barrer desde 1970. has_more se conserva como antes para
  // los clientes viejos que aún barren.
  const ackedRows = await env.DB.prepare(
    "SELECT event_id, acked_at FROM sync_events WHERE installation_id=? AND status='acked' AND " + dirFilter + " ORDER BY acked_at DESC LIMIT 500"
  ).bind(installationId).all();

  const acked = (ackedRows?.results || []).map(r => r.event_id);
  const oldest = ackedRows?.results?.length > 0 ? ackedRows.results[ackedRows.results.length - 1] : null;
  return json({
    ok: true,
    acked,
    errored,
    pending_count: Number(pendingRow?.n) || 0,
    acked_total: ackedTotal,
    has_more: ackedTotal > acked.length,
    next_since: oldest ? oldest.acked_at : null,
    next_since_id: oldest ? oldest.event_id : null,
    signed: sig.signed
  });
}

export default {
  // Ejecución automática programada: marca vencidas las licencias al pasar su fecha.
  async scheduled(controller, env, ctx) {
    const now = nowIso();
    ctx.waitUntil(
      env.DB.prepare(
        "UPDATE businesses SET status='expired',updated_at=? WHERE status='active' AND expires_at IS NOT NULL AND expires_at<=?"
      ).bind(now, now).run()
    );
  },

  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    const url = new URL(request.url);
    try {
      if (request.method === "GET" && url.pathname === "/health") {
        const check = await env.DB.prepare("SELECT 1 AS ok").first();
        return json({ servidor: "SERVER-SENE", estado: "funcionando", base_de_datos: check?.ok === 1 ? "conectada" : "sin respuesta" });
      }
      if (request.method === "GET" && url.pathname === "/config") {
        const amount = await getAmount(env.DB);
        return json({ ok: true, amount_cents: amount, currency: "MXN" });
      }
      if (request.method === "POST" && url.pathname === "/requests") return await createRequest(request, env);
      if (request.method === "POST" && url.pathname === "/redeem") return await redeemCode(request, env);
      if (request.method === "POST" && url.pathname === "/account/recovery/request") return await requestAccountRecovery(request, env);
      if (request.method === "POST" && url.pathname === "/account/recovery/complete") return await completeAccountRecovery(request, env);
      if (request.method === "POST" && url.pathname === "/account/device/transfer") return await transferAccountDevice(request, env);
      if (request.method === "POST" && url.pathname === "/subscription/status") return await subscriptionStatus(request, env);
      if (request.method === "POST" && url.pathname.startsWith("/sync/")) {
        // Las rutas /sync/* comparten el cuerpo crudo: la firma A13 se
        // verifica sobre los bytes tal cual llegaron, así que el cuerpo
        // se lee una sola vez aquí y se pasa ya interpretado (pre).
        const rawText = await request.text();
        let parsedBody = null;
        try { parsedBody = JSON.parse(rawText); } catch { parsedBody = null; }
        const pre = { rawText, body: parsedBody };
        if (url.pathname === "/sync/upload") return await syncUpload(request, env, pre, ctx);
        if (url.pathname === "/sync/register-push") return await syncRegisterPush(request, env, pre);
        if (url.pathname === "/sync/pending") return await syncPending(request, env, "VENTAS", pre);
        if (url.pathname === "/sync/pending-ventas") return await syncPending(request, env, "SENEADMIN", pre);
        if (url.pathname === "/sync/ack") return await syncAck(request, env, pre);
        if (url.pathname === "/sync/status") return await syncStatus(request, env, pre);
      }
      return json({ ok: false, error: "RUTA_NO_ENCONTRADA" }, 404);
    } catch (error) {
      return json({ ok: false, error: "ERROR_INTERNO" }, 500);
    }
  }
};


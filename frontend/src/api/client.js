/**
 * The HTTP layer. Nothing above this file knows about fetch, headers or
 * status codes — it only sees resolved data or a thrown error carrying
 * `status`, `detail` (from RFC 7807 ProblemDetail), or `conflict` for the 409
 * that optimistic locking produces.
 *
 * Paths are relative on purpose: Vite proxies /api and /auth to Spring Boot,
 * so the browser stays same-origin and the refresh cookie is sent.
 */

let accessToken = null;
let refreshInFlight = null;

export const setAccessToken = (t) => { accessToken = t; };
export const getAccessToken = () => accessToken;

async function tryRefreshToken() {
  if (!refreshInFlight) {
    refreshInFlight = fetch('/auth/refresh', {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' }
    })
      .then(async (res) => {
        if (!res.ok) throw new Error('refresh failed');
        const jwt = await res.json();
        setAccessToken(jwt.accessToken);
        return jwt.accessToken;
      })
      .finally(() => {
        refreshInFlight = null;
      });
  }
  return refreshInFlight;
}

/**
 * Restores an access token from the HttpOnly refresh cookie using the shared in-flight
 * lock so React StrictMode's double mount only rotates the refresh token once.
 */
export async function restoreSession() {
  if (accessToken) return accessToken;
  return tryRefreshToken();
}

export async function http(path, options = {}, retried = false) {
  const isFormData = typeof FormData !== 'undefined' && options.body instanceof FormData;
  const res = await fetch(path, {
    ...options,
    credentials: 'include',
    headers: {
      ...(isFormData ? {} : { 'Content-Type': 'application/json' }),
      ...(accessToken ? { Authorization: `Bearer ${accessToken}` } : {}),
      ...(options.headers || {})
    }
  });

  // Transparently refresh once if an authenticated call gets 401
  if (
    res.status === 401 &&
    !retried &&
    path !== '/auth/login' &&
    path !== '/auth/signup' &&
    path !== '/auth/otp/send' &&
    path !== '/auth/otp/verify' &&
    path !== '/auth/refresh' &&
    path !== '/auth/logout'
  ) {
    try {
      await tryRefreshToken();
      return http(path, options, true);
    } catch {
      setAccessToken(null);
    }
  }

  if (res.status === 204) {
    return null;
  }

  let body = null;
  const contentType = res.headers.get('content-type') || '';
  if (contentType.includes('json')) {
    try {
      body = await res.json();
    } catch {
      body = null;
    }
  }

  const detail = body?.detail || body?.title || null;

  // 409 is its own case: the row moved under us and the UI shows a
  // reconciliation strip rather than a generic failure.
  if (res.status === 409) {
    throw Object.assign(new Error(detail || 'conflict'), {
      conflict: true,
      status: 409,
      detail
    });
  }
  if (!res.ok) {
    throw Object.assign(new Error(detail || `HTTP ${res.status}`), {
      status: res.status,
      detail
    });
  }
  return body;
}

/**
 * Opens an authenticated Server-Sent Events stream using fetch() so Bearer JWT headers
 * can be sent (native EventSource cannot attach custom Authorization headers).
 * Automatically refreshes the token once on 401, sends Last-Event-ID on reconnect,
 * stops cleanly if displaced by a newer tab (`event: replaced`), and reconnects with
 * capped backoff (using a longer backoff on HTTP 429).
 */
export function openEventStream(path, {
  onEvent,
  onReconnect,
  onReplaced,
  getLastEventId,
  signal
}) {
  let attempt = 0;
  let lastEventId = null;
  let hasConnectedOnce = false;
  let stopped = false;

  async function connect() {
    while (!signal.aborted && !stopped) {
      let rateLimited = false;
      try {
        const effectiveLastId = hasConnectedOnce
          ? (lastEventId || getLastEventId?.() || null)
          : null;

        const res = await fetch(path, {
          method: 'GET',
          credentials: 'include',
          signal,
          headers: {
            Accept: 'text/event-stream',
            ...(accessToken ? { Authorization: `Bearer ${accessToken}` } : {}),
            ...(effectiveLastId ? { 'Last-Event-ID': effectiveLastId } : {})
          }
        });

        if (res.status === 401) {
          try {
            await tryRefreshToken();
            continue;
          } catch {
            setAccessToken(null);
            return;
          }
        }

        if (res.status === 429) {
          rateLimited = true;
          throw new Error('SSE HTTP 429');
        }

        if (!res.ok || !res.body) {
          throw new Error(`SSE HTTP ${res.status}`);
        }

        const isReconnect = hasConnectedOnce;
        hasConnectedOnce = true;
        attempt = 0;
        if (isReconnect && onReconnect) {
          onReconnect({ hadLastEventId: Boolean(effectiveLastId) });
        }

        const reader = res.body.getReader();
        const decoder = new TextDecoder();
        let buffer = '';

        while (!signal.aborted && !stopped) {
          const { value, done } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });
          const frames = buffer.split(/\r?\n\r?\n/);
          buffer = frames.pop() || '';
          for (const frame of frames) {
            if (!frame.trim() || frame.startsWith(':')) continue;
            let eventName = 'message';
            const dataLines = [];
            for (const line of frame.split(/\r?\n/)) {
              if (line.startsWith('id:')) {
                const idVal = line.slice(3).trim();
                if (idVal) lastEventId = idVal;
              } else if (line.startsWith('event:')) {
                eventName = line.slice(6).trim();
              } else if (line.startsWith('data:')) {
                dataLines.push(line.slice(5).trim());
              }
            }

            let parsedData = null;
            if (dataLines.length > 0) {
              const raw = dataLines.join('\n');
              try {
                parsedData = JSON.parse(raw);
              } catch {
                parsedData = raw;
              }
            }

            if (eventName === 'replaced') {
              stopped = true;
              reader.cancel().catch(() => {});
              onReplaced?.(parsedData);
              return;
            }

            if (dataLines.length > 0 && onEvent) {
              onEvent(eventName, parsedData);
            }
          }
        }
      } catch {
        if (signal.aborted || stopped) return;
      }

      if (signal.aborted || stopped) return;
      const delay = rateLimited
        ? Math.min(30000 * Math.pow(2, attempt), 60000)
        : Math.min(2000 * Math.pow(2, attempt), 10000);
      attempt += 1;
      await new Promise((resolve) => {
        const timer = setTimeout(resolve, delay);
        signal.addEventListener('abort', () => {
          clearTimeout(timer);
          resolve();
        }, { once: true });
      });
    }
  }

  connect();
}

/** Mock-mode helpers. Both disappear when USE_LIVE_API is true. */
export const wait = (ms) => new Promise((r) => setTimeout(r, ms));
export const clone = (v) => JSON.parse(JSON.stringify(v));

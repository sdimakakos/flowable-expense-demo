// Calls to the Spring Boot backend. The browser session (cookie) authenticates them.

// Spring Security puts the CSRF token in this cookie (SecurityConfig); every non-GET request sends it back as a header
export function csrfToken() {
  const m = document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/);
  return m ? decodeURIComponent(m[1]) : '';
}

/** A failed call. status: the HTTP status; body: the JSON error body if there was one (message, errors, problems). */
export class ApiError extends Error {
  constructor(status, message, body) {
    super(message);
    this.status = status;
    this.body = body;
  }
}

/**
 * api('GET', '/expenses'), api('POST', '/expenses', {...}).
 * body: a string is sent as BPMN XML, anything else as JSON. Returns the parsed JSON, or null for an empty response.
 */
export async function api(method, url, body) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = typeof body === 'string' ? 'application/xml' : 'application/json';
  if (method !== 'GET') headers['X-XSRF-TOKEN'] = csrfToken();
  const res = await fetch(url, {
    method,
    headers,
    body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
  });
  // Session expired: Spring Security redirects to its login page
  if ((res.redirected && new URL(res.url).pathname === '/login') || res.status === 401) {
    window.location.href = '/login';
    return new Promise(() => {});
  }
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch (e) { /* not JSON */ }
  if (!res.ok) {
    const detail = data?.message ? ` ${data.message}` : '';
    throw new ApiError(res.status, `${method} ${url} (${res.status})${detail}`, data);
  }
  return data;
}

export async function logout() {
  await fetch('/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrfToken() } });
  window.location.href = '/login?logout';
}

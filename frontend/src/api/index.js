/**
 * The single swap point.
 *
 * REAL — the request is written and correct against the current backend.
 * MOCK — names the endpoint it is waiting for and the shape it expects back.
 *
 * Turning a MOCK into a REAL is a one-function edit. Nothing outside this
 * folder knows which is which.
 */
import { USE_LIVE_API } from '../config.js';
import { http, openEventStream, restoreSession, setAccessToken, wait, clone } from './client.js';
import { FIXTURES } from './fixtures.js';

/* ── Auth ───────────────────────────────────────────────────────────── */

/** REAL — POST /auth/login → { accessToken, issuedAt, expiresAt }, plus the HttpOnly cookie. */
export async function login(email, password) {
  if (!USE_LIVE_API) { await wait(420); return clone(FIXTURES.me); }
  const jwt = await http('/auth/login', {
    method: 'POST',
    body: JSON.stringify({ email, password })
  });
  setAccessToken(jwt.accessToken);
  return me();
}

/** REAL — POST /auth/otp/send → 200, sends a 6-digit OTP to the prospective email. */
export async function sendSignupOtp(email) {
  if (!USE_LIVE_API) { await wait(300); return null; }
  return http('/auth/otp/send', {
    method: 'POST',
    body: JSON.stringify({ email })
  });
}

/** REAL — POST /auth/otp/verify → 200, validates the 6-digit OTP before completing signup. */
export async function verifySignupOtp(email, otp) {
  if (!USE_LIVE_API) { await wait(300); return null; }
  return http('/auth/otp/verify', {
    method: 'POST',
    body: JSON.stringify({ email, otp })
  });
}

/** REAL — POST /auth/signup → 200, empty body. 409 means the email is taken. */
export async function signup(username, email, password, otp) {
  if (!USE_LIVE_API) { await wait(520); return clone(FIXTURES.me); }
  await http('/auth/signup', {
    method: 'POST',
    body: JSON.stringify({ username, email, password, otp })
  });
  return login(email, password);
}

/** REAL — POST /auth/refresh reads the cookie and returns a fresh JWT. */
export async function refresh() {
  if (!USE_LIVE_API) return clone(FIXTURES.me);
  await restoreSession();
  return me();
}

/** REAL — GET /auth/me → { id, username, email, role, avatarUrl, bio, createdAt } */
export async function me() {
  if (!USE_LIVE_API) { await wait(120); return clone(FIXTURES.me); }
  return http('/auth/me');
}

/** REAL — PUT /auth/me → { id, username, email, role, avatarUrl, bio, createdAt } */
export async function updateProfile(body) {
  const payload = { username: body.username, bio: body.bio ?? null };
  if (!USE_LIVE_API) {
    await wait(200);
    return { ...clone(FIXTURES.me), ...payload };
  }
  return http('/auth/me', {
    method: 'PUT',
    body: JSON.stringify(payload)
  });
}

/** REAL — POST /auth/me/avatar (multipart/form-data) → UserProfileResponse */
export async function uploadAvatar(fileOrBlob) {
  if (!USE_LIVE_API) {
    await wait(200);
    return clone(FIXTURES.me);
  }
  const formData = new FormData();
  formData.append('file', fileOrBlob, 'avatar.jpg');
  return http('/auth/me/avatar', {
    method: 'POST',
    body: formData
  });
}

/** REAL — DELETE /auth/me/avatar → UserProfileResponse */
export async function deleteAvatar() {
  if (!USE_LIVE_API) {
    await wait(150);
    return { ...clone(FIXTURES.me), avatarUrl: null };
  }
  return http('/auth/me/avatar', {
    method: 'DELETE'
  });
}

/** REAL — DELETE /auth/me → 204, verifies password and permanently deletes the user account. */
export async function deleteAccount(password) {
  if (!USE_LIVE_API) {
    await wait(350);
    setAccessToken(null);
    return null;
  }
  await http('/auth/me', {
    method: 'DELETE',
    body: JSON.stringify({ password })
  });
  setAccessToken(null);
  return null;
}

/**
 * REAL — POST /auth/logout → 204
 * Revokes the family behind the refresh cookie and clears it. Needs only the
 * cookie, so it works even after the access token has expired.
 */
export async function logout() {
  if (!USE_LIVE_API) { await wait(200); return null; }
  try {
    return await http('/auth/logout', { method: 'POST' });
  } finally {
    setAccessToken(null);
  }
}

/**
 * REAL — POST /auth/logout-all → 204: every family the user owns, not just
 * this one. Unlike logout this throws on failure and keeps the token, so the
 * caller can tell the user the other devices are still signed in.
 */
export async function logoutEverywhere() {
  if (!USE_LIVE_API) { await wait(320); return null; }
  await http('/auth/logout-all', { method: 'POST' });
  setAccessToken(null);
  return null;
}

/* ── Tasks ──────────────────────────────────────────────────────────── */

/**
 * REAL — GET /api/tasks?title=&q=&done=&projectId=&assigneeId=&status=&priority=&page=&size=
 * Returns a Spring Data Page { content: [...], page: { size, number, totalElements, totalPages } }.
 */
export async function listTasksPage({
  title, q: searchQuery, done, projectId, assigneeId, status, priority, page = 0, size = 50, signal
} = {}) {
  if (!USE_LIVE_API) {
    await wait(260);
    let all = clone(FIXTURES.tasks);
    if (projectId) all = all.filter((t) => t.projectId === projectId);
    if (assigneeId) all = all.filter((t) => t.assigneeId === assigneeId);
    if (status) all = all.filter((t) => (t.status || (t.done ? 'DONE' : 'TODO')) === status);
    if (priority) all = all.filter((t) => (t.priority || 'NONE') === priority);
    if (done !== undefined && done !== null) all = all.filter((t) => t.done === done);
    if (searchQuery) {
      const needle = searchQuery.toLowerCase();
      all = all.filter((t) =>
        t.title?.toLowerCase().includes(needle)
        || t.details?.toLowerCase().includes(needle)
        || t.taskKey?.toLowerCase().includes(needle)
      );
    }
    const start = page * size;
    const slice = all.slice(start, start + size);
    return {
      content: slice,
      page: {
        size,
        number: page,
        totalElements: all.length,
        totalPages: Math.max(1, Math.ceil(all.length / size))
      }
    };
  }
  const q = new URLSearchParams();
  if (title) q.set('title', title);
  if (searchQuery) q.set('q', searchQuery);
  if (done !== undefined && done !== null) q.set('done', String(done));
  if (projectId) q.set('projectId', projectId);
  if (assigneeId) q.set('assigneeId', assigneeId);
  if (status) q.set('status', status);
  if (priority) q.set('priority', priority);
  q.set('page', String(page));
  q.set('size', String(size));
  return http(`/api/tasks?${q.toString()}`, signal ? { signal } : undefined);
}

/** REAL — GET /api/tasks/{id} */
export async function getTask(id) {
  if (!USE_LIVE_API) {
    await wait(120);
    return clone(FIXTURES.tasks.find((t) => t.id === id) || null);
  }
  return http(`/api/tasks/${id}`);
}

/** REAL — GET /api/tasks/summary → { openMine, doneMine, openAll } */
export async function getTaskSummary() {
  if (!USE_LIVE_API) {
    await wait(100);
    const all = FIXTURES.tasks;
    const closed = (t) => t.status === 'DONE' || t.status === 'CANCELLED' || (t.status == null && t.done);
    return {
      openMine: all.filter((t) => t.assigneeId === FIXTURES.me.id && !closed(t)).length,
      doneMine: all.filter((t) => t.assigneeId === FIXTURES.me.id && closed(t)).length,
      openAll: all.filter((t) => !closed(t)).length
    };
  }
  return http('/api/tasks/summary');
}

/**
 * REAL — GET /api/tasks
 * Fetches all pages (up to 100 per page) and returns the flat array of tasks.
 * Kept for compatibility; main workspace uses view-scoped listTasksPage().
 */
export async function listTasks({ title, q, done, projectId, assigneeId, status, priority } = {}) {
  if (!USE_LIVE_API) { await wait(260); return clone(FIXTURES.tasks); }
  const first = await listTasksPage({ title, q, done, projectId, assigneeId, status, priority, page: 0, size: 100 });
  if (Array.isArray(first)) return first;
  const items = [...(first?.content || [])];
  const totalPages = first?.page?.totalPages ?? 1;
  for (let p = 1; p < totalPages; p += 1) {
    const next = await listTasksPage({ title, q, done, projectId, assigneeId, status, priority, page: p, size: 100 });
    if (next?.content?.length) items.push(...next.content);
  }
  return items;
}

/**
 * REAL — POST /api/tasks { projectId, title, details, done, dueDate?, assigneeId? }
 * assigneeId must be a member of the project, or the server answers 400.
 */
export async function createTask(body) {
  if (!USE_LIVE_API) {
    await wait(240);
    return { id: crypto.randomUUID(), createdAt: new Date().toISOString(), version: 0, ...body };
  }
  return http('/api/tasks', { method: 'POST', body: JSON.stringify(body) });
}

/** REAL — PATCH /api/tasks/{id}/done { done, version }. Sending the version is what makes a 409 possible. */
export async function setDone(id, done, version) {
  if (!USE_LIVE_API) {
    await wait(180);
    return { id, done, status: done ? 'DONE' : 'TODO', version: version + 1 };
  }
  return http(`/api/tasks/${id}/done`, {
    method: 'PATCH',
    body: JSON.stringify({ done, version })
  });
}

/** REAL — PATCH /api/tasks/{id}/status { status, priority?, version }. */
export async function updateTaskStatus(id, { status, priority, version }) {
  if (!USE_LIVE_API) {
    await wait(180);
    const body = { id, status, done: status === 'DONE', version: version + 1 };
    if (priority) body.priority = priority;
    return body;
  }
  const payload = { status, version };
  if (priority) payload.priority = priority;
  return http(`/api/tasks/${id}/status`, {
    method: 'PATCH',
    body: JSON.stringify(payload)
  });
}

/**
 * REAL — PUT /api/tasks/{id} { title, details, done, dueDate, assigneeId, version }
 * Full replacement: omitting dueDate or assigneeId clears it.
 */
export async function updateTask(id, body) {
  if (!USE_LIVE_API) { await wait(200); return { id, ...body, version: (body.version ?? 0) + 1 }; }
  return http(`/api/tasks/${id}`, { method: 'PUT', body: JSON.stringify(body) });
}

/** REAL — DELETE /api/tasks/{id}?version= */
export async function deleteTask(id, version) {
  if (!USE_LIVE_API) { await wait(180); return null; }
  return http(`/api/tasks/${id}?version=${version}`, { method: 'DELETE' });
}

/* ── Projects ───────────────────────────────────────────────────────── */

/**
 * REAL — GET /api/projects?name=&status=&priority=&page=&size=
 * Returns a Spring Data Page { content: [...], page: { size, number, totalElements, totalPages } }
 * where each project includes memberCount, role, and task count summaries.
 */
export async function listProjectsPage({ name, status, priority, page = 0, size = 100, signal } = {}) {
  if (!USE_LIVE_API) {
    await wait(240);
    let all = clone(FIXTURES.projects);
    if (name) {
      const needle = name.toLowerCase();
      all = all.filter((p) => p.name?.toLowerCase().includes(needle));
    }
    if (status) all = all.filter((p) => p.status === status);
    if (priority) all = all.filter((p) => p.priority === priority);
    const start = page * size;
    const slice = all.slice(start, start + size);
    return {
      content: slice,
      page: {
        size,
        number: page,
        totalElements: all.length,
        totalPages: Math.max(1, Math.ceil(all.length / size))
      }
    };
  }
  const q = new URLSearchParams();
  if (name) q.set('name', name);
  if (status) q.set('status', status);
  if (priority) q.set('priority', priority);
  q.set('page', String(page));
  q.set('size', String(size));
  return http(`/api/projects?${q.toString()}`, signal ? { signal } : undefined);
}

/**
 * REAL — GET /api/projects (returns flat array of the first page up to 100 items)
 */
export async function listProjects(params = {}) {
  const res = await listProjectsPage({ page: 0, size: 100, ...params });
  return Array.isArray(res) ? res : (res?.content || []);
}

/**
 * REAL — POST /api/projects
 * { name, description, priority, status, startDate?, dueDate? }
 */
export async function createProject(body) {
  if (!USE_LIVE_API) {
    await wait(240);
    return {
      id: crypto.randomUUID(),
      role: 'MANAGER',
      memberCount: 1,
      version: 0,
      createdAt: new Date().toISOString(),
      ...body
    };
  }
  return http('/api/projects', { method: 'POST', body: JSON.stringify(body) });
}

/**
 * REAL — PUT /api/projects/{id}
 */
export async function updateProject(id, body) {
  if (!USE_LIVE_API) { await wait(200); return { id, ...body }; }
  return http(`/api/projects/${id}`, {
    method: 'PUT',
    body: JSON.stringify({ id, ...body })
  });
}

/**
 * REAL — DELETE /api/projects/{id}?version=
 */
export async function deleteProject(id, version) {
  if (!USE_LIVE_API) { await wait(200); return null; }
  return http(`/api/projects/${id}?version=${version}`, { method: 'DELETE' });
}

/**
 * REAL — GET /api/projects/{id}/members → [{ id, username, email, role }]
 */
export async function listMembers(projectId) {
  if (!USE_LIVE_API) {
    await wait(160);
    return clone(FIXTURES.members[projectId] || []);
  }
  return http(`/api/projects/${projectId}/members`);
}

/**
 * REAL — POST /api/projects/{id}/members { email?, userId?, role }
 */
export async function addMember(projectId, body) {
  if (!USE_LIVE_API) { await wait(160); return body; }
  return http(`/api/projects/${projectId}/members`, {
    method: 'POST',
    body: JSON.stringify(body)
  });
}

/**
 * REAL — DELETE /api/projects/{id}/members/{userId}
 */
export async function removeMember(projectId, userId) {
  if (!USE_LIVE_API) { await wait(160); return null; }
  return http(`/api/projects/${projectId}/members/${userId}`, { method: 'DELETE' });
}

/**
 * REAL — PUT /api/projects/{id}/members/{userId}/role { role }
 */
export async function updateMemberRole(projectId, userId, role) {
  if (!USE_LIVE_API) { await wait(160); return { id: userId, role }; }
  return http(`/api/projects/${projectId}/members/${userId}/role`, {
    method: 'PUT',
    body: JSON.stringify({ role })
  });
}

/**
 * REAL — GET /api/projects/{id}/activity?cursor=&size=
 * { items: [{ id, action, entityType, entityId, actorId, changes, createdAt }], size, nextCursor, hasMore }
 */
export async function listActivity(projectId, { cursor, size } = {}) {
  if (!USE_LIVE_API) {
    await wait(200);
    return { items: [], size: size || 20, nextCursor: null, hasMore: false };
  }
  const q = new URLSearchParams();
  if (cursor) q.set('cursor', cursor);
  if (size !== undefined && size !== null) q.set('size', String(size));
  const qs = q.toString();
  return http(`/api/projects/${projectId}/activity${qs ? `?${qs}` : ''}`);
}

/* ── Comments ───────────────────────────────────────────────────────── */

/** REAL — GET /api/tasks/{taskId}/comments?cursor=&size=&q= */
export async function listComments(taskId, { cursor, size, q: searchQuery, signal } = {}) {
  if (!USE_LIVE_API) {
    await wait(120);
    return { items: [], size: size || 20, nextCursor: null, hasMore: false };
  }
  const q = new URLSearchParams();
  if (cursor) q.set('cursor', cursor);
  if (size !== undefined && size !== null) q.set('size', String(size));
  if (searchQuery) q.set('q', searchQuery);
  const qs = q.toString();
  return http(`/api/tasks/${taskId}/comments${qs ? `?${qs}` : ''}`, signal ? { signal } : undefined);
}

/** REAL — GET /api/comments/search?q=&projectId=&size= */
export async function searchComments({ q: searchQuery, projectId, size, signal } = {}) {
  if (!USE_LIVE_API) {
    await wait(120);
    return { items: [], size: size || 8, hasMore: false };
  }
  const q = new URLSearchParams();
  if (searchQuery) q.set('q', searchQuery);
  if (projectId) q.set('projectId', projectId);
  if (size !== undefined && size !== null) q.set('size', String(size));
  const qs = q.toString();
  return http(`/api/comments/search${qs ? `?${qs}` : ''}`, signal ? { signal } : undefined);
}

/** REAL — POST /api/tasks/{taskId}/comments { body } */
export async function createComment(taskId, body) {
  if (!USE_LIVE_API) {
    await wait(140);
    return {
      id: crypto.randomUUID(),
      taskId,
      authorId: FIXTURES.me.id,
      authorUsername: FIXTURES.me.username,
      authorAvatarUrl: null,
      body,
      createdAt: new Date().toISOString(),
      updatedAt: null
    };
  }
  return http(`/api/tasks/${taskId}/comments`, {
    method: 'POST',
    body: JSON.stringify({ body })
  });
}

/** REAL — PUT /api/tasks/{taskId}/comments/{commentId} { body } */
export async function updateComment(taskId, commentId, body) {
  if (!USE_LIVE_API) {
    await wait(140);
    return { id: commentId, taskId, body, updatedAt: new Date().toISOString() };
  }
  return http(`/api/tasks/${taskId}/comments/${commentId}`, {
    method: 'PUT',
    body: JSON.stringify({ body })
  });
}

/** REAL — DELETE /api/tasks/{taskId}/comments/{commentId} */
export async function deleteComment(taskId, commentId) {
  if (!USE_LIVE_API) { await wait(120); return null; }
  return http(`/api/tasks/${taskId}/comments/${commentId}`, { method: 'DELETE' });
}

/* ── Notifications / Inbox (SSE) ────────────────────────────────────── */

/** REAL — GET /api/notifications?cursor=&size=&unreadOnly= → { items, unreadCount, size, nextCursor, hasMore } */
export async function listNotifications({ cursor, size, unreadOnly = false } = {}) {
  if (!USE_LIVE_API) {
    await wait(120);
    return { items: [], unreadCount: 0, size: size || 20, nextCursor: null, hasMore: false };
  }
  const q = new URLSearchParams();
  if (cursor) q.set('cursor', cursor);
  if (size !== undefined && size !== null) q.set('size', String(size));
  if (unreadOnly) q.set('unreadOnly', 'true');
  const qs = q.toString();
  return http(`/api/notifications${qs ? `?${qs}` : ''}`);
}

/** REAL — PATCH /api/notifications/{id}/read */
export async function markNotificationRead(id) {
  if (!USE_LIVE_API) return null;
  return http(`/api/notifications/${id}/read`, { method: 'PATCH' });
}

/** REAL — PATCH /api/notifications/{id}/unread */
export async function markNotificationUnread(id) {
  if (!USE_LIVE_API) return null;
  return http(`/api/notifications/${id}/unread`, { method: 'PATCH' });
}

/** REAL — POST /api/notifications/read-all */
export async function markAllNotificationsRead() {
  if (!USE_LIVE_API) return null;
  return http('/api/notifications/read-all', { method: 'POST' });
}

/** REAL — DELETE /api/notifications/{id} (archives the notification) */
export async function archiveNotification(id) {
  if (!USE_LIVE_API) return null;
  return http(`/api/notifications/${id}`, { method: 'DELETE' });
}

/** REAL — GET /api/notifications/stream (text/event-stream) */
export function subscribeNotifications(handlersOrCallback, signal) {
  if (!USE_LIVE_API) return;
  const onNotification = typeof handlersOrCallback === 'function'
    ? handlersOrCallback
    : handlersOrCallback?.onNotification;
  const onCommentEvent = typeof handlersOrCallback === 'object'
    ? handlersOrCallback?.onCommentEvent
    : null;
  const onResync = typeof handlersOrCallback === 'object'
    ? handlersOrCallback?.onResync
    : null;
  const onReconnect = typeof handlersOrCallback === 'object'
    ? handlersOrCallback?.onReconnect
    : null;
  const onReplaced = typeof handlersOrCallback === 'object'
    ? handlersOrCallback?.onReplaced
    : null;
  const getLastEventId = typeof handlersOrCallback === 'object'
    ? handlersOrCallback?.getLastEventId
    : null;
  openEventStream('/api/notifications/stream', {
    signal,
    onReconnect,
    onReplaced,
    getLastEventId,
    onEvent: (eventName, data) => {
      if (eventName === 'notification' && data && typeof data === 'object' && onNotification) {
        onNotification(data);
      } else if (eventName === 'task_comment' && data && typeof data === 'object' && onCommentEvent) {
        onCommentEvent(data);
      } else if (eventName === 'resync' && onResync) {
        onResync(data);
      }
    }
  });
}

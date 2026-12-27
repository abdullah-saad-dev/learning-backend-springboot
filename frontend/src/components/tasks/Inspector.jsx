import { useState, useEffect, useRef } from 'react';
import * as api from '../../api/index.js';
import QuickMenu from '../ui/QuickMenu.jsx';
import {
  CloseIcon,
  SearchIcon,
  StatusIcon,
  PriorityIcon,
  ProjectCubeIcon,
  UserCircleIcon,
  TrashIcon,
  CalendarIcon,
  CommentIcon,
  ActivityIcon
} from '../Icon.jsx';
import { renderHighlightedText } from '../../lib/highlight.jsx';
import { fmtDate, fmtDateTime, fmtRelativeTime } from '../../lib/dates.js';
import { isLead, roleClass, initials } from '../../lib/roles.js';
import {
  TASK_STATUSES,
  TASK_PRIORITIES,
  statusMeta,
  priorityMeta
} from '../../lib/tasks.js';

function ConflictStrip({ version, onResolve }) {
  return (
    <div style={{ padding: '12px 20px 0' }}>
      <div className="conflict" role="alert">
        <b>Out of sync</b>
        <p>Your copy is v{version}. Someone else updated this task first.</p>
        <div className="row">
          <button type="button" className="btn-ghost-clean bordered" onClick={onResolve}>
            Load latest
          </button>
        </div>
      </div>
    </div>
  );
}

function formatActivityText(item) {
  const act = item.action || '';
  const ch = item.changes || {};
  if (act === 'TASK_CREATED') return ch.taskKey ? `created ${ch.taskKey}` : 'created this task';
  if (act === 'TASK_STATUS_CHANGED') {
    return ch.status
      ? `set status to ${statusMeta(ch.status).label}`
      : (ch.done ? 'marked as done' : 'reopened task');
  }
  if (act === 'TASK_UPDATED') {
    return ch.status ? `updated · ${statusMeta(ch.status).label}` : 'updated details';
  }
  if (act === 'TASK_DELETED') return 'deleted task';
  if (act === 'TASK_COMMENT_DELETED') {
    return ch.authorUsername ? `removed ${ch.authorUsername}’s comment` : 'removed a comment';
  }
  if (act === 'TASK_COMMENTED') return 'commented on this task';
  return act.replace(/_/g, ' ').toLowerCase();
}

/**
 * Renders comment text with @mentions subtly highlighted when they match a project member,
 * and highlights active search terms safely via JSX marks.
 */
function renderCommentBody(body, members, highlightQuery = '') {
  if (!body) return null;
  const knownTokens = new Set();
  for (const m of members || []) {
    if (m.username) {
      knownTokens.add(m.username.trim().toLowerCase());
      const first = m.username.trim().split(/\s+/)[0].toLowerCase();
      if (first) knownTokens.add(first);
    }
    if (m.email) {
      knownTokens.add(m.email.trim().toLowerCase());
      const local = m.email.split('@')[0].trim().toLowerCase();
      if (local) knownTokens.add(local);
    }
  }
  const parts = body.split(/(@[A-Za-z0-9._-]+(?:\s[A-Za-z0-9._-]+)?)/g);
  return parts.map((part, idx) => {
    if (part.startsWith('@')) {
      const clean = part.slice(1).trim().toLowerCase();
      const firstWord = clean.split(/\s+/)[0];
      if (knownTokens.has(clean) || knownTokens.has(firstWord)) {
        return <span key={idx} className="mention-chip">{part}</span>;
      }
    }
    return <span key={idx}>{highlightQuery ? renderHighlightedText(part, highlightQuery) : part}</span>;
  });
}

function getActiveMention(value, cursorPos) {
  const before = value.slice(0, cursorPos);
  const match = before.match(/(?:^|[\s(])@([A-Za-z0-9._-]{0,30})$/);
  if (!match) return null;
  return {
    query: match[1].toLowerCase(),
    start: before.length - match[1].length - 1,
    end: cursorPos
  };
}

export default function Inspector({
  task,
  project,
  me,
  conflict,
  searchIntent = null,
  subscribeCommentEvents,
  streamReconnectTick = 0,
  onEnsureMembers,
  onResolve,
  onClose,
  onQuickStatus,
  onQuickPriority,
  onUpdated,
  onDeleted,
  onConflict
}) {
  const canEdit = isLead(project?.role) || task.assigneeId === me?.id || me?.role === 'ADMIN';
  const canDelete = isLead(project?.role) || me?.role === 'ADMIN';

  const currentStatus = task.status || (task.done ? 'DONE' : 'TODO');
  const currentPriority = task.priority || 'NONE';

  const [title, setTitle] = useState(task.title || '');
  const [details, setDetails] = useState(task.details || '');
  const [members, setMembers] = useState([]);
  const [activity, setActivity] = useState([]);
  const [comments, setComments] = useState([]);
  const [commentsCursor, setCommentsCursor] = useState(null);
  const [commentsHasMore, setCommentsHasMore] = useState(false);
  const [loadingOlderComments, setLoadingOlderComments] = useState(false);
  const [bottomTab, setBottomTab] = useState('comments');
  const [commentQuery, setCommentQuery] = useState('');
  const [commentSearchActive, setCommentSearchActive] = useState(false);
  const [focusedCommentId, setFocusedCommentId] = useState(null);
  const [commentBody, setCommentBody] = useState('');
  const [commentBusy, setCommentBusy] = useState(false);
  const [editingCommentId, setEditingCommentId] = useState(null);
  const [editingCommentBody, setEditingCommentBody] = useState('');
  const [mentionCtx, setMentionCtx] = useState(null);
  const [mentionIdx, setMentionIdx] = useState(0);
  const [now, setNow] = useState(() => Date.now());
  const commentInputRef = useRef(null);
  const commentQueryRef = useRef('');
  commentQueryRef.current = commentQuery;
  const commentSearchWasActiveRef = useRef(false);
  const prevReconnectTickRef = useRef(streamReconnectTick);
  const prevSearchIntentSeqRef = useRef(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);

  useEffect(() => {
    setTitle(task.title || '');
    setDetails(task.details || '');
    setError(null);
  }, [task.id, task.version, task.title, task.details]);

  useEffect(() => {
    setCommentBody('');
    setEditingCommentId(null);
    setMentionCtx(null);
    setCommentQuery('');
    setCommentSearchActive(false);
    commentSearchWasActiveRef.current = false;
    setFocusedCommentId(null);
  }, [task.id]);

  // Apply search intent when jumping from Cmd+K comment search into a task.
  useEffect(() => {
    if (!searchIntent || !searchIntent.seq) return;
    if (searchIntent.seq === prevSearchIntentSeqRef.current) return;
    prevSearchIntentSeqRef.current = searchIntent.seq;
    if (searchIntent.tab) setBottomTab(searchIntent.tab);
    if (searchIntent.query) {
      setCommentQuery(searchIntent.query);
    }
    setFocusedCommentId(searchIntent.commentId || null);
  }, [searchIntent]);

  const docDirty = title !== (task.title || '') || details !== (task.details || '');

  useEffect(() => {
    const onKey = (e) => {
      if (e.key === 'Escape' && !docDirty && !mentionCtx) onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose, docDirty, mentionCtx]);

  useEffect(() => {
    if (!project?.id) return;
    let live = true;
    const memberLoader = onEnsureMembers
      ? onEnsureMembers(project.id)
      : api.listMembers(project.id);
    Promise.all([
      memberLoader.catch(() => []),
      api.listActivity(project.id).catch(() => ({ items: [] })),
      api.listComments(task.id, commentQueryRef.current.trim() ? { q: commentQueryRef.current.trim() } : undefined)
        .catch(() => ({ items: [], nextCursor: null, hasMore: false }))
    ]).then(([m, a, c]) => {
      if (!live) return;
      setMembers(m || []);
      setActivity(Array.isArray(a) ? a : (a?.items || []));
      if (Array.isArray(c)) {
        setComments(c);
        setCommentsCursor(null);
        setCommentsHasMore(false);
      } else {
        const items = c?.items || [];
        setComments(items);
        setCommentsCursor(c?.nextCursor || null);
        setCommentsHasMore(Boolean(c?.hasMore));
      }
    });
    return () => { live = false; };
  }, [project?.id, task.id, task.version, onEnsureMembers]);

  // Live SSE comment updates for this task without requiring a refresh.
  useEffect(() => {
    if (!subscribeCommentEvents || !task.id) return;
    return subscribeCommentEvents((evt) => {
      if (!evt || evt.taskId !== task.id) return;
      if (evt.action === 'CREATED' && evt.comment) {
        if (commentQueryRef.current.trim()) return;
        setComments((prev) => {
          if (prev.some((c) => c.id === evt.comment.id)) return prev;
          return [...prev, evt.comment];
        });
      } else if (evt.action === 'UPDATED' && evt.comment) {
        setComments((prev) => prev.map((c) => (c.id === evt.comment.id ? { ...c, ...evt.comment } : c)));
      } else if (evt.action === 'DELETED' && evt.commentId) {
        setComments((prev) => prev.filter((c) => c.id !== evt.commentId));
        setEditingCommentId((curr) => (curr === evt.commentId ? null : curr));
        if (project?.id) {
          api.listActivity(project.id)
            .then((a) => setActivity(Array.isArray(a) ? a : (a?.items || [])))
            .catch(() => {});
        }
      }
    });
  }, [subscribeCommentEvents, task.id, project?.id]);

  // Refresh the open task's comments whenever the live stream reconnects after a drop.
  useEffect(() => {
    if (streamReconnectTick === prevReconnectTickRef.current) return;
    prevReconnectTickRef.current = streamReconnectTick;
    if (!task?.id) return;
    let live = true;
    api.listComments(task.id, commentQueryRef.current.trim() ? { q: commentQueryRef.current.trim() } : undefined)
      .then((c) => {
      if (!live) return;
      if (Array.isArray(c)) {
        setComments(c);
        setCommentsCursor(null);
        setCommentsHasMore(false);
      } else {
        const items = c?.items || [];
        setComments(items);
        setCommentsCursor(c?.nextCursor || null);
        setCommentsHasMore(Boolean(c?.hasMore));
      }
    }).catch(() => {});
    return () => { live = false; };
  }, [streamReconnectTick, task.id]);

  // Debounced (500ms) in-task hybrid comment search with AbortController cancellation.
  useEffect(() => {
    if (!task?.id) return;
    const trimmed = commentQuery.trim();
    if (!trimmed) {
      if (!commentSearchWasActiveRef.current) return;
      commentSearchWasActiveRef.current = false;
      const abort = new AbortController();
      api.listComments(task.id, { signal: abort.signal })
        .then((c) => {
          if (abort.signal.aborted) return;
          setCommentSearchActive(false);
          if (Array.isArray(c)) {
            setComments(c);
            setCommentsCursor(null);
            setCommentsHasMore(false);
          } else {
            setComments(c?.items || []);
            setCommentsCursor(c?.nextCursor || null);
            setCommentsHasMore(Boolean(c?.hasMore));
          }
        })
        .catch(() => {});
      return () => abort.abort();
    }
    const abort = new AbortController();
    const timer = setTimeout(() => {
      api.listComments(task.id, { q: trimmed, signal: abort.signal })
        .then((c) => {
          if (abort.signal.aborted) return;
          commentSearchWasActiveRef.current = true;
          setCommentSearchActive(true);
          if (Array.isArray(c)) {
            setComments(c);
            setCommentsCursor(null);
            setCommentsHasMore(false);
          } else {
            setComments(c?.items || []);
            setCommentsCursor(c?.nextCursor || null);
            setCommentsHasMore(Boolean(c?.hasMore));
          }
        })
        .catch(() => {});
    }, 500);
    return () => {
      clearTimeout(timer);
      abort.abort();
    };
  }, [commentQuery, task.id]);

  // Keep relative timestamps fresh (5s while any item is under 1 minute old, otherwise 30s).
  const hasRecentTimestamp = [...comments, ...activity].some((item) => {
    if (!item?.createdAt) return false;
    const ms = new Date(item.createdAt).getTime();
    return !Number.isNaN(ms) && (now - ms) < 60_000;
  });
  useEffect(() => {
    const intervalMs = hasRecentTimestamp ? 5000 : 30_000;
    const timer = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [hasRecentTimestamp]);

  const mentionMatches = mentionCtx
    ? members.filter((m) => {
      const q = mentionCtx.query;
      if (!q) return true;
      return m.username?.toLowerCase().includes(q) || m.email?.toLowerCase().includes(q);
    }).slice(0, 6)
    : [];

  function insertMention(member) {
    if (!mentionCtx) return;
    const inserted = `@${member.username} `;
    const nextValue = commentBody.slice(0, mentionCtx.start) + inserted + commentBody.slice(mentionCtx.end);
    setCommentBody(nextValue);
    setMentionCtx(null);
    setMentionIdx(0);
    requestAnimationFrame(() => {
      const el = commentInputRef.current;
      if (el) {
        const pos = mentionCtx.start + inserted.length;
        el.focus();
        el.setSelectionRange(pos, pos);
      }
    });
  }

  async function submitComment(e) {
    if (e) e.preventDefault();
    const trimmed = commentBody.trim();
    if (!trimmed) return;
    setError(null);
    setCommentBusy(true);
    try {
      const created = await api.createComment(task.id, trimmed);
      setComments((prev) => {
        if (prev.some((c) => c.id === created.id)) return prev;
        return [...prev, created];
      });
      setCommentBody('');
      setMentionCtx(null);
    } catch (err) {
      setError(err.detail || 'Could not post comment.');
    } finally {
      setCommentBusy(false);
    }
  }

  async function saveEditedComment(commentId) {
    const trimmed = editingCommentBody.trim();
    if (!trimmed) return;
    setError(null);
    try {
      const updated = await api.updateComment(task.id, commentId, trimmed);
      setComments((prev) => prev.map((c) => (c.id === commentId ? { ...c, ...updated } : c)));
      setEditingCommentId(null);
      setEditingCommentBody('');
    } catch (err) {
      setError(err.detail || 'Could not update comment.');
    }
  }

  async function removeComment(commentId) {
    setError(null);
    try {
      const target = comments.find((c) => c.id === commentId);
      await api.deleteComment(task.id, commentId);
      setComments((prev) => prev.filter((c) => c.id !== commentId));
      if (target && target.authorId !== me?.id && project?.id) {
        api.listActivity(project.id)
          .then((a) => setActivity(Array.isArray(a) ? a : (a?.items || [])))
          .catch(() => {});
      }
    } catch (err) {
      setError(err.detail || 'Could not delete comment.');
    }
  }

  async function loadOlderComments() {
    if (loadingOlderComments || !commentsHasMore || !commentsCursor) return;
    setLoadingOlderComments(true);
    setError(null);
    try {
      const trimmed = commentQuery.trim();
      const next = await api.listComments(task.id, {
        cursor: commentsCursor,
        ...(trimmed ? { q: trimmed } : {})
      });
      const olderItems = Array.isArray(next) ? next : (next?.items || []);
      setComments((prev) => {
        const seen = new Set(prev.map((c) => c.id));
        const prepended = olderItems.filter((c) => !seen.has(c.id));
        return [...prepended, ...prev];
      });
      setCommentsCursor(next?.nextCursor || null);
      setCommentsHasMore(Boolean(next?.hasMore));
    } catch (err) {
      setError(err.detail || 'Could not load older comments.');
    } finally {
      setLoadingOlderComments(false);
    }
  }

  async function saveDocument(e) {
    if (e) e.preventDefault();
    if (!title.trim()) {
      setError('Title cannot be blank.');
      return;
    }
    setError(null);
    setSaving(true);
    try {
      const updated = await api.updateTask(task.id, {
        title: title.trim(),
        details: details.trim() || null,
        status: currentStatus,
        priority: currentPriority,
        done: currentStatus === 'DONE',
        dueDate: task.dueDate || null,
        assigneeId: task.assigneeId || null,
        version: task.version
      });
      onUpdated(updated);
    } catch (err) {
      if (err.conflict) onConflict(task.id);
      else setError(err.detail || 'Could not save task.');
    } finally {
      setSaving(false);
    }
  }

  async function saveProperty(patch) {
    setError(null);
    setSaving(true);
    try {
      const updated = await api.updateTask(task.id, {
        title: task.title,
        details: task.details || null,
        status: currentStatus,
        priority: currentPriority,
        done: currentStatus === 'DONE',
        dueDate: patch.dueDate !== undefined ? (patch.dueDate || null) : (task.dueDate || null),
        assigneeId: patch.assigneeId !== undefined ? (patch.assigneeId || null) : (task.assigneeId || null),
        version: task.version
      });
      onUpdated(updated);
    } catch (err) {
      if (err.conflict) onConflict(task.id);
      else setError(err.detail || 'Could not update property.');
    } finally {
      setSaving(false);
    }
  }

  const stMeta = statusMeta(currentStatus);
  const prMeta = priorityMeta(currentPriority);
  const currentAssignee = members.find((m) => m.id === task.assigneeId);
  const taskActivity = activity.filter((a) => a.entityId === task.id).slice(0, 10);
  const shownActivity = taskActivity.length > 0 ? taskActivity : activity.slice(0, 5);

  const statusItems = TASK_STATUSES.map((s) => ({
    value: s.value,
    label: s.label,
    icon: <StatusIcon status={s.value} size={14} />,
    active: s.value === currentStatus
  }));

  const priorityItems = TASK_PRIORITIES.map((p) => ({
    value: p.value,
    label: p.label,
    icon: <PriorityIcon priority={p.value} size={12} />,
    active: p.value === currentPriority
  }));

  const assigneeItems = [
    {
      value: '__unassigned__',
      label: 'Unassigned',
      icon: <UserCircleIcon size={14} />,
      active: !task.assigneeId
    },
    ...members.map((m) => ({
      value: m.id,
      label: m.username,
      sub: m.role === 'MANAGER' ? 'Manager' : undefined,
      icon: <span className="mini-avatar">{initials(m.username)}</span>,
      active: m.id === task.assigneeId
    }))
  ];

  return (
    <aside className="panel" aria-label="Task details">
      <div className="panel-head">
        <div className="panel-head-meta">
          {project && (
            <ProjectCubeIcon size={13} className={`cube-role ${roleClass(project)}`} />
          )}
          <span className="task-key">{task.taskKey || 'Task'}</span>
        </div>
        <button
          type="button"
          className="icon-btn"
          onClick={onClose}
          title="Close (Esc)"
          aria-label="Close task details"
        >
          <CloseIcon size={13} />
        </button>
      </div>

      {conflict && <ConflictStrip version={task.version} onResolve={onResolve} />}

      {error && (
        <div style={{ padding: '12px 20px 0' }}>
          <div className="banner warn" style={{ marginBottom: 0 }} role="alert">{error}</div>
        </div>
      )}

      {/* Document-style Title & Details */}
      <form className="panel-doc" onSubmit={saveDocument}>
        <input
          className="doc-title"
          value={title}
          readOnly={!canEdit}
          aria-label="Task title"
          onChange={(e) => setTitle(e.target.value)}
          onKeyDown={(e) => {
            if ((e.metaKey || e.ctrlKey) && e.key === 'Enter' && docDirty) saveDocument();
          }}
        />

        <textarea
          className="doc-details"
          value={details}
          readOnly={!canEdit}
          aria-label="Task description"
          placeholder={canEdit ? 'Add description…' : 'No description.'}
          onChange={(e) => setDetails(e.target.value)}
          onKeyDown={(e) => {
            if ((e.metaKey || e.ctrlKey) && e.key === 'Enter' && docDirty) saveDocument();
          }}
        />

        {canEdit && docDirty && (
          <div className="doc-save-bar">
            <span className="muted-copy" style={{ fontSize: '12px' }}>Unsaved edits</span>
            <div style={{ display: 'flex', gap: '6px' }}>
              <button
                type="button"
                className="btn-ghost-clean bordered"
                disabled={saving}
                onClick={() => {
                  setTitle(task.title || '');
                  setDetails(task.details || '');
                  setError(null);
                }}
              >
                Discard
              </button>
              <button type="submit" className="btn-neutral" disabled={saving}>
                {saving ? 'Saving…' : 'Save'}
              </button>
            </div>
          </div>
        )}
      </form>

      {/* Borderless property rows */}
      <div className="panel-props">
        <div className="pside-head">Properties</div>
        <div className="prop-grid">
          <span className="prop-label">Status</span>
          <div className="prop-value">
            {canEdit && onQuickStatus ? (
              <QuickMenu
                header="Set status"
                items={statusItems}
                onSelect={(val) => onQuickStatus(task, val)}
                trigger={(
                  <span className="prop-btn">
                    <StatusIcon status={currentStatus} size={13} />
                    <span>{stMeta.label}</span>
                  </span>
                )}
              />
            ) : (
              <span className="prop-static">
                <StatusIcon status={currentStatus} size={13} />
                <span>{stMeta.label}</span>
              </span>
            )}
          </div>

          <span className="prop-label">Priority</span>
          <div className="prop-value">
            {canEdit && onQuickPriority ? (
              <QuickMenu
                header="Set priority"
                items={priorityItems}
                onSelect={(val) => onQuickPriority(task, val)}
                trigger={(
                  <span className="prop-btn">
                    <PriorityIcon priority={currentPriority} size={12} />
                    <span>{prMeta.label}</span>
                  </span>
                )}
              />
            ) : (
              <span className="prop-static">
                <PriorityIcon priority={currentPriority} size={12} />
                <span>{prMeta.label}</span>
              </span>
            )}
          </div>

          <span className="prop-label">Assignee</span>
          <div className="prop-value">
            {canEdit ? (
              <QuickMenu
                header="Assign to"
                items={assigneeItems}
                onSelect={(val) => saveProperty({ assigneeId: val === '__unassigned__' ? null : val })}
                trigger={(
                  <span className="prop-btn">
                    {currentAssignee ? (
                      <>
                        <span className="mini-avatar">{initials(currentAssignee.username)}</span>
                        <span>{currentAssignee.username}</span>
                      </>
                    ) : (
                      <>
                        <UserCircleIcon size={14} />
                        <span style={{ color: 'var(--txt-mute)' }}>Unassigned</span>
                      </>
                    )}
                  </span>
                )}
              />
            ) : (
              <span className="prop-static">
                {currentAssignee ? currentAssignee.username : 'Unassigned'}
              </span>
            )}
          </div>

          <span className="prop-label">Due date</span>
          <div className="prop-value">
            {canEdit ? (
              <div className="prop-date-wrap">
                <CalendarIcon size={13} />
                <input
                  className="prop-date-input"
                  type="date"
                  aria-label="Due date"
                  value={task.dueDate || ''}
                  disabled={saving}
                  onChange={(e) => saveProperty({ dueDate: e.target.value || null })}
                />
                {task.dueDate && (
                  <button
                    type="button"
                    className="pop-reset"
                    disabled={saving}
                    onClick={() => saveProperty({ dueDate: null })}
                  >
                    Clear
                  </button>
                )}
              </div>
            ) : (
              <span className="prop-static">
                {task.dueDate ? fmtDate(task.dueDate) : 'None'}
              </span>
            )}
          </div>
        </div>
      </div>

      {/* Comments & Activity Tabs */}
      <div className="panel-sec">
        <div className="insp-tabs" role="tablist">
          <button
            type="button"
            role="tab"
            aria-selected={bottomTab === 'comments' ? 'true' : 'false'}
            className={`insp-tab${bottomTab === 'comments' ? ' active' : ''}`}
            onClick={() => setBottomTab('comments')}
          >
            <CommentIcon size={12} />
            <span>Comments</span>
            {comments.length > 0 && (
              <span className="pill-tab-count">
                {comments.length}{commentsHasMore ? '+' : ''}
              </span>
            )}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={bottomTab === 'activity' ? 'true' : 'false'}
            className={`insp-tab${bottomTab === 'activity' ? ' active' : ''}`}
            onClick={() => setBottomTab('activity')}
          >
            <ActivityIcon size={12} />
            <span>Activity</span>
          </button>
        </div>

        {bottomTab === 'comments' ? (
          <div className="comments-wrap">
            {(comments.length > 0 || commentsHasMore || commentQuery || commentSearchActive) && (
              <div className="comment-search">
                <SearchIcon size={12} />
                <input
                  value={commentQuery}
                  placeholder="Search comments…"
                  aria-label="Search comments"
                  onChange={(e) => {
                    setCommentQuery(e.target.value);
                    if (!e.target.value) setFocusedCommentId(null);
                  }}
                />
                {commentQuery && (
                  <button
                    type="button"
                    className="comment-search-clear"
                    aria-label="Clear comment search"
                    onClick={() => {
                      setCommentQuery('');
                      setFocusedCommentId(null);
                    }}
                  >
                    <CloseIcon size={11} />
                  </button>
                )}
              </div>
            )}
            {comments.length === 0 ? (
              <p className="muted-copy" style={{ margin: '2px 0 12px', fontSize: '12.5px' }}>
                {commentSearchActive && commentQuery.trim()
                  ? <>No comments match “{commentQuery.trim()}”.</>
                  : <>No comments yet. Use <code>@</code> to mention a teammate.</>}
              </p>
            ) : (
              <div className="comment-list">
                {commentsHasMore && (
                  <div className="comments-load-more">
                    <button
                      type="button"
                      className="btn-ghost-clean bordered"
                      disabled={loadingOlderComments}
                      onClick={loadOlderComments}
                    >
                      {loadingOlderComments
                        ? 'Loading…'
                        : (commentSearchActive ? 'Load older matches' : 'Load older comments')}
                    </button>
                  </div>
                )}
                {comments.map((c) => {
                  const isAuthor = c.authorId === me?.id;
                  const canEditC = isAuthor;
                  const canDelC = isAuthor || isLead(project?.role) || me?.role === 'ADMIN';
                  const isEditing = editingCommentId === c.id;
                  const isFocused = focusedCommentId === c.id;
                  return (
                    <div
                      key={c.id}
                      className={`comment-item ${isAuthor ? 'mine' : 'other'}${isEditing ? ' editing' : ''}${isFocused ? ' focused' : ''}`}
                    >
                      <div className="comment-head">
                        <span className="mini-avatar">{initials(c.authorUsername || '?')}</span>
                        <b className="comment-author">{c.authorUsername || 'Member'}</b>
                        <span className="comment-time" title={fmtDateTime(c.createdAt)}>
                          {fmtRelativeTime(c.createdAt, now)}{c.updatedAt ? ' · edited' : ''}
                        </span>
                        {(canEditC || canDelC) && !isEditing && (
                          <span className="comment-actions">
                            {canEditC && (
                              <button
                                type="button"
                                onClick={() => {
                                  setEditingCommentId(c.id);
                                  setEditingCommentBody(c.body);
                                }}
                              >
                                Edit
                              </button>
                            )}
                            {canDelC && (
                              <button type="button" className="danger" onClick={() => removeComment(c.id)}>
                                Delete
                              </button>
                            )}
                          </span>
                        )}
                      </div>

                      {isEditing ? (
                        <div className="comment-edit-box">
                          <textarea
                            value={editingCommentBody}
                            onChange={(e) => setEditingCommentBody(e.target.value)}
                            maxLength={4000}
                            autoFocus
                          />
                          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '6px', marginTop: '6px' }}>
                            <button
                              type="button"
                              className="btn-ghost-clean bordered"
                              onClick={() => setEditingCommentId(null)}
                            >
                              Cancel
                            </button>
                            <button
                              type="button"
                              className="btn-neutral"
                              onClick={() => saveEditedComment(c.id)}
                            >
                              Save
                            </button>
                          </div>
                        </div>
                      ) : (
                        <p className="comment-body">{renderCommentBody(c.body, members, commentQuery)}</p>
                      )}
                    </div>
                  );
                })}
              </div>
            )}

            <form className="comment-composer" onSubmit={submitComment}>
              {mentionCtx && mentionMatches.length > 0 && (
                <div className="mention-menu" role="listbox" aria-label="Mention a project member">
                  {mentionMatches.map((m, i) => (
                    <button
                      key={m.id}
                      type="button"
                      role="option"
                      aria-selected={i === mentionIdx ? 'true' : 'false'}
                      className={`mention-item${i === mentionIdx ? ' active' : ''}`}
                      onMouseDown={(e) => {
                        e.preventDefault();
                        insertMention(m);
                      }}
                    >
                      <span className="mini-avatar">{initials(m.username)}</span>
                      <span className="mention-name">{m.username}</span>
                      <span className="mention-email">{m.email}</span>
                    </button>
                  ))}
                </div>
              )}

              <textarea
                ref={commentInputRef}
                value={commentBody}
                maxLength={4000}
                placeholder="Write a comment… (@ to mention)"
                aria-label="New comment"
                onChange={(e) => {
                  const val = e.target.value;
                  setCommentBody(val);
                  const ctx = getActiveMention(val, e.target.selectionStart ?? val.length);
                  setMentionCtx(ctx);
                  setMentionIdx(0);
                }}
                onKeyDown={(e) => {
                  if (mentionCtx && mentionMatches.length > 0) {
                    if (e.key === 'ArrowDown') {
                      e.preventDefault();
                      setMentionIdx((i) => (i + 1) % mentionMatches.length);
                      return;
                    }
                    if (e.key === 'ArrowUp') {
                      e.preventDefault();
                      setMentionIdx((i) => (i - 1 + mentionMatches.length) % mentionMatches.length);
                      return;
                    }
                    if (e.key === 'Enter' || e.key === 'Tab') {
                      e.preventDefault();
                      insertMention(mentionMatches[mentionIdx]);
                      return;
                    }
                    if (e.key === 'Escape') {
                      e.preventDefault();
                      e.stopPropagation();
                      setMentionCtx(null);
                      return;
                    }
                  }
                  if ((e.metaKey || e.ctrlKey) && e.key === 'Enter' && commentBody.trim()) {
                    submitComment();
                  }
                }}
              />
              <div className="comment-composer-foot">
                <span className="muted-copy" style={{ fontSize: '11px' }}>Ctrl+Enter to send</span>
                <button
                  type="submit"
                  className="btn-neutral"
                  disabled={!commentBody.trim() || commentBusy}
                >
                  {commentBusy ? 'Sending…' : 'Comment'}
                </button>
              </div>
            </form>
          </div>
        ) : shownActivity.length === 0 ? (
          <p className="muted-copy" style={{ margin: 0 }}>No activity yet.</p>
        ) : (
          <ol className="timeline">
            {shownActivity.map((item) => {
              const actor = members.find((m) => m.id === item.actorId);
              return (
                <li key={item.id} className="timeline-item">
                  <i className="timeline-dot" aria-hidden="true" />
                  <div className="timeline-copy">
                    <b>{actor ? actor.username : 'Member'}</b>{' '}
                    <span>{formatActivityText(item)}</span>
                    <div className="timeline-time" title={fmtDateTime(item.createdAt)}>
                      {fmtRelativeTime(item.createdAt, now)}
                    </div>
                  </div>
                </li>
              );
            })}
          </ol>
        )}
      </div>

      <div className="panel-foot">
        <span className="muted-copy" style={{ fontSize: '11.5px', fontFamily: 'var(--mono)' }}>
          {fmtDate(task.createdAt)} · v{task.version}
        </span>
        {canDelete && (
          <button
            type="button"
            className="btn-delete-quiet"
            disabled={saving}
            onClick={() => onDeleted(task)}
          >
            <TrashIcon size={13} />
            <span>Delete</span>
          </button>
        )}
      </div>
    </aside>
  );
}

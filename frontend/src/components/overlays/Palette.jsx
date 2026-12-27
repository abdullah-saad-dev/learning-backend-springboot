import { useState, useEffect, useMemo, useRef } from 'react';
import * as api from '../../api/index.js';
import { isLead, roleClass } from '../../lib/roles.js';
import { renderHighlightedText } from '../../lib/highlight.jsx';

export default function Palette({
  projects,
  tasks = [],
  onClose,
  onView,
  onSelectTask,
  onSelectComment,
  onNewTask,
  onNewProject,
  onLogout
}) {
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const [remoteState, setRemoteState] = useState({ query: '', tasks: [], comments: [] });
  const input = useRef(null);

  useEffect(() => { input.current?.focus(); }, []);

  // Debounced (500ms) server-side hybrid search for both tasks and comments with
  // AbortController cancellation so stale requests never overwrite newer typing.
  useEffect(() => {
    const needle = query.trim();
    if (!needle || (!onSelectTask && !onSelectComment)) {
      setRemoteState({ query: '', tasks: [], comments: [] });
      return;
    }
    const abort = new AbortController();
    const timer = setTimeout(() => {
      Promise.all([
        onSelectTask
          ? api.listTasksPage({ q: needle, page: 0, size: 6, signal: abort.signal })
              .then((res) => (Array.isArray(res) ? res : (res?.content || [])))
              .catch((err) => {
                if (err?.name === 'AbortError') throw err;
                return [];
              })
          : Promise.resolve([]),
        onSelectComment
          ? api.searchComments({ q: needle, size: 5, signal: abort.signal })
              .then((res) => (Array.isArray(res) ? res : (res?.items || [])))
              .catch((err) => {
                if (err?.name === 'AbortError') throw err;
                return [];
              })
          : Promise.resolve([])
      ])
        .then(([nextTasks, nextComments]) => {
          if (abort.signal.aborted) return;
          setRemoteState({ query: needle, tasks: nextTasks, comments: nextComments });
        })
        .catch(() => {
          // Ignore aborted/failed search requests cleanly.
        });
    }, 500);
    return () => {
      clearTimeout(timer);
      abort.abort();
    };
  }, [query, onSelectTask, onSelectComment]);

  const items = useMemo(() => {
    const base = [
      { key: 'new-task', group: 'base', label: 'Create new task', cat: 'Action', run: () => onNewTask?.() },
      { key: 'new-project', group: 'base', label: 'Create new project', cat: 'Action', run: () => onNewProject?.() },
      { key: 'mine', group: 'base', label: 'My tasks', cat: 'Go', run: () => onView({ type: 'mine' }) },
      { key: 'all', group: 'base', label: 'Everything', cat: 'Go', run: () => onView({ type: 'all' }) },
      ...projects.map((p) => ({
        key: p.id,
        group: 'base',
        label: p.keyPrefix ? `${p.keyPrefix} · ${p.name}` : p.name,
        searchText: `${p.keyPrefix || ''} ${p.name}`,
        cat: isLead(p.role) ? 'Lead' : 'Member',
        role: roleClass(p),
        run: () => onView({ type: 'project', id: p.id })
      })),
      { key: 'out', group: 'base', label: 'Log out of this device', cat: 'Account', run: () => onLogout('this') },
      { key: 'outall', group: 'base', label: 'Log out of all devices', cat: 'Account', run: () => onLogout('all') }
    ];
    const trimmed = query.trim();
    const needle = trimmed.toLowerCase();
    const matchedBase = needle
      ? base.filter((x) => (x.searchText || x.label).toLowerCase().includes(needle))
      : base;
    if (!needle) return matchedBase;

    const hasFreshRemote = remoteState.query === trimmed;
    const matchedTasks = [];
    if (onSelectTask) {
      const seen = new Set();
      // Trust ranked server hits without re-filtering by title/key so details, stemming,
      // and typo matches stay visible; merge local matches behind them for 0ms preview.
      if (hasFreshRemote) {
        for (const t of remoteState.tasks) {
          if (!t || seen.has(t.id)) continue;
          seen.add(t.id);
          matchedTasks.push(t);
          if (matchedTasks.length >= 6) break;
        }
      }
      if (matchedTasks.length < 6) {
        for (const t of tasks) {
          if (!t || seen.has(t.id)) continue;
          if (
            t.title?.toLowerCase().includes(needle)
            || t.taskKey?.toLowerCase().includes(needle)
            || t.details?.toLowerCase().includes(needle)
          ) {
            seen.add(t.id);
            matchedTasks.push(t);
          }
          if (matchedTasks.length >= 6) break;
        }
      }
    }

    const taskItems = matchedTasks.map((t) => ({
      key: `task-${t.id}`,
      group: 'tasks',
      label: t.taskKey ? `${t.taskKey} — ${t.title}` : t.title,
      cat: 'Task',
      run: () => onSelectTask(t)
    }));

    const commentItems = (hasFreshRemote && onSelectComment ? remoteState.comments : [])
      .slice(0, 5)
      .map((c) => ({
        key: `comment-${c.commentId}`,
        group: 'comments',
        comment: c,
        query: trimmed,
        label: c.taskTitle || c.taskKey || 'Comment',
        cat: 'Comment',
        run: () => onSelectComment(c, trimmed)
      }));

    return [...taskItems, ...commentItems, ...matchedBase];
  }, [query, projects, tasks, remoteState, onView, onSelectTask, onSelectComment, onNewTask, onNewProject, onLogout]);

  useEffect(() => { setActive(0); }, [query]);

  function onKeyDown(e) {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActive((n) => Math.min(n + 1, items.length - 1));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActive((n) => Math.max(n - 1, 0));
    } else if (e.key === 'Enter' && items[active]) {
      e.preventDefault();
      items[active].run();
      onClose();
    } else if (e.key === 'Escape') {
      onClose();
    }
  }

  return (
    <div className="scrim top" onClick={onClose}>
      <div className="sheet palette" role="dialog" aria-modal="true" aria-label="Command palette"
           onClick={(e) => e.stopPropagation()}>
        <input ref={input} value={query} aria-label="Command"
               placeholder="Search tasks, comments, projects, or commands…"
               onChange={(e) => setQuery(e.target.value)} onKeyDown={onKeyDown} />

        {items.length === 0 ? (
          <p className="none">Nothing matches “{query}”.</p>
        ) : (
          <ul>
            {items.map((item, i) => {
              const prevGroup = i > 0 ? items[i - 1].group : null;
              const showGroupLabel = Boolean(query.trim()) && item.group !== prevGroup;
              const groupTitle = item.group === 'tasks'
                ? 'Tasks'
                : item.group === 'comments'
                  ? 'Comments'
                  : 'Projects & Actions';
              return (
                <li key={item.key}>
                  {showGroupLabel && (
                    <div className="palette-section-label" role="presentation">{groupTitle}</div>
                  )}
                  {item.comment ? (
                    <button
                      className="palette-comment"
                      data-active={i === active ? 'true' : 'false'}
                      onMouseEnter={() => setActive(i)}
                      onClick={() => { item.run(); onClose(); }}
                    >
                      <i />
                      <div className="palette-comment-body">
                        <div className="palette-comment-meta">
                          {item.comment.taskKey && (
                            <span className="task-key">{item.comment.taskKey}</span>
                          )}
                          <span className="palette-comment-author">
                            {item.comment.authorUsername || 'Member'}
                          </span>
                        </div>
                        <div className="palette-comment-snippet">
                          {renderHighlightedText(item.comment.snippet, item.query)}
                        </div>
                      </div>
                      <span className="cat">{item.cat}</span>
                    </button>
                  ) : (
                    <button
                      data-active={i === active ? 'true' : 'false'}
                      onMouseEnter={() => setActive(i)}
                      onClick={() => { item.run(); onClose(); }}
                    >
                      <i className={item.role || ''} />
                      {item.label}
                      <span className="cat">{item.cat}</span>
                    </button>
                  )}
                </li>
              );
            })}
          </ul>
        )}
      </div>
    </div>
  );
}

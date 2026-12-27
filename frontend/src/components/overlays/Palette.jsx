import { useState, useEffect, useMemo, useRef } from 'react';
import * as api from '../../api/index.js';
import { isLead, roleClass } from '../../lib/roles.js';
import { renderHighlightedText } from '../../lib/highlight.jsx';
import { ProjectCubeIcon, StatusIcon, CommentIcon } from '../Icon.jsx';

const GROUP_TITLES = {
  projects: 'Projects',
  tasks: 'Tasks',
  comments: 'Comments',
  actions: 'Actions'
};

function hasDirectTextMatch(text, query) {
  if (!text || !query) return false;
  const hay = text.toLowerCase();
  const words = query.toLowerCase().split(/\s+/).filter((w) => w.length >= 2);
  if (words.length === 0) return hay.includes(query.toLowerCase());
  return words.some((w) => hay.includes(w));
}

function detailsExcerpt(details, query) {
  if (!details) return '';
  const flat = details.replace(/\s+/g, ' ').trim();
  if (!flat) return '';
  const lower = flat.toLowerCase();
  const words = query.toLowerCase().split(/\s+/).filter((w) => w.length >= 2);
  let idx = -1;
  for (const w of words) {
    const found = lower.indexOf(w);
    if (found !== -1 && (idx === -1 || found < idx)) idx = found;
  }
  if (idx <= 30) return flat.slice(0, 140);
  const start = Math.max(0, idx - 24);
  return `…${flat.slice(start, start + 130)}`;
}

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
  const [remoteState, setRemoteState] = useState({ query: '', projects: [], tasks: [], comments: [] });
  const input = useRef(null);

  useEffect(() => { input.current?.focus(); }, []);

  // Debounced (500ms) server-side hybrid search across projects, tasks, and comments
  // with AbortController cancellation so stale requests never overwrite newer typing.
  useEffect(() => {
    const needle = query.trim();
    if (!needle) {
      setRemoteState({ query: '', projects: [], tasks: [], comments: [] });
      return;
    }
    const abort = new AbortController();
    const timer = setTimeout(() => {
      Promise.all([
        api.listProjectsPage({ name: needle, page: 0, size: 5, signal: abort.signal })
          .then((res) => (Array.isArray(res) ? res : (res?.content || [])))
          .catch((err) => {
            if (err?.name === 'AbortError') throw err;
            return [];
          }),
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
        .then(([nextProjects, nextTasks, nextComments]) => {
          if (abort.signal.aborted) return;
          setRemoteState({
            query: needle,
            projects: nextProjects,
            tasks: nextTasks,
            comments: nextComments
          });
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
    const trimmed = query.trim();
    const needle = trimmed.toLowerCase();
    const hasFreshRemote = Boolean(trimmed && remoteState.query === trimmed);

    // 1. Projects (always first)
    const matchedProjects = [];
    const seenProjects = new Set();
    if (needle) {
      if (hasFreshRemote) {
        for (const p of remoteState.projects) {
          if (!p || seenProjects.has(p.id)) continue;
          seenProjects.add(p.id);
          matchedProjects.push(p);
          if (matchedProjects.length >= 6) break;
        }
      }
      if (matchedProjects.length < 6) {
        for (const p of projects) {
          if (!p || seenProjects.has(p.id)) continue;
          if (
            p.name?.toLowerCase().includes(needle)
            || p.keyPrefix?.toLowerCase().includes(needle)
            || p.description?.toLowerCase().includes(needle)
          ) {
            seenProjects.add(p.id);
            matchedProjects.push(p);
          }
          if (matchedProjects.length >= 6) break;
        }
      }
    } else {
      for (const p of projects) {
        if (!p || seenProjects.has(p.id)) continue;
        seenProjects.add(p.id);
        matchedProjects.push(p);
      }
    }

    const projectItems = matchedProjects.map((p) => ({
      key: `project-${p.id}`,
      group: 'projects',
      project: p,
      query: trimmed,
      cat: isLead(p.role) ? 'Lead' : 'Member',
      run: () => onView({ type: 'project', id: p.id })
    }));

    // 2. Tasks (second, when searching)
    const taskItems = [];
    if (needle && onSelectTask) {
      const matchedTasks = [];
      const seenTasks = new Set();
      // Trust ranked server hits without re-filtering by title/key so details, stemming,
      // and typo matches stay visible; merge local matches behind them for 0ms preview.
      if (hasFreshRemote) {
        for (const t of remoteState.tasks) {
          if (!t || seenTasks.has(t.id)) continue;
          seenTasks.add(t.id);
          matchedTasks.push(t);
          if (matchedTasks.length >= 6) break;
        }
      }
      if (matchedTasks.length < 6) {
        for (const t of tasks) {
          if (!t || seenTasks.has(t.id)) continue;
          if (
            t.title?.toLowerCase().includes(needle)
            || t.taskKey?.toLowerCase().includes(needle)
            || t.details?.toLowerCase().includes(needle)
          ) {
            seenTasks.add(t.id);
            matchedTasks.push(t);
          }
          if (matchedTasks.length >= 6) break;
        }
      }
      for (const t of matchedTasks) {
        const showDetails = Boolean(
          t.details
          && !hasDirectTextMatch(t.title, trimmed)
          && !hasDirectTextMatch(t.taskKey, trimmed)
        );
        taskItems.push({
          key: `task-${t.id}`,
          group: 'tasks',
          task: t,
          query: trimmed,
          sub: showDetails ? detailsExcerpt(t.details, trimmed) : '',
          cat: 'Task',
          run: () => onSelectTask(t)
        });
      }
    }

    // 3. Comments (third, when searching and fresh server hits arrive)
    const commentItems = (hasFreshRemote && onSelectComment ? remoteState.comments : [])
      .slice(0, 5)
      .map((c) => ({
        key: `comment-${c.commentId}`,
        group: 'comments',
        comment: c,
        query: trimmed,
        cat: 'Comment',
        run: () => onSelectComment(c, trimmed)
      }));

    // 4. Actions (always last, separated cleanly from Projects)
    const actionsBase = [
      { key: 'new-task', group: 'actions', label: 'Create new task', cat: 'Action', run: () => onNewTask?.() },
      { key: 'new-project', group: 'actions', label: 'Create new project', cat: 'Action', run: () => onNewProject?.() },
      { key: 'mine', group: 'actions', label: 'My tasks', cat: 'Go', run: () => onView({ type: 'mine' }) },
      { key: 'all', group: 'actions', label: 'Everything', cat: 'Go', run: () => onView({ type: 'all' }) },
      { key: 'out', group: 'actions', label: 'Log out of this device', cat: 'Account', run: () => onLogout('this') },
      { key: 'outall', group: 'actions', label: 'Log out of all devices', cat: 'Account', run: () => onLogout('all') }
    ];
    const actionItems = needle
      ? actionsBase.filter((x) => x.label.toLowerCase().includes(needle))
      : actionsBase;

    return [...projectItems, ...taskItems, ...commentItems, ...actionItems];
  }, [query, projects, tasks, remoteState, onView, onSelectTask, onSelectComment, onNewTask, onNewProject, onLogout]);

  const groupCounts = useMemo(() => {
    const counts = { projects: 0, tasks: 0, comments: 0, actions: 0 };
    for (const item of items) {
      if (counts[item.group] !== undefined) counts[item.group] += 1;
    }
    return counts;
  }, [items]);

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
               placeholder="Search projects, tasks, comments, or commands…"
               onChange={(e) => setQuery(e.target.value)} onKeyDown={onKeyDown} />

        {items.length === 0 ? (
          <p className="none">Nothing matches “{query}”.</p>
        ) : (
          <ul>
            {items.map((item, i) => {
              const prevGroup = i > 0 ? items[i - 1].group : null;
              const isGroupStart = item.group !== prevGroup;
              const trimmed = query.trim();

              return (
                <li
                  key={item.key}
                  className={isGroupStart && i > 0 ? 'palette-group-start' : undefined}
                >
                  {isGroupStart && (
                    <div className="palette-section-label" role="presentation">
                      <span>{GROUP_TITLES[item.group]}</span>
                      <span className="palette-section-count">{groupCounts[item.group]}</span>
                    </div>
                  )}

                  {item.project ? (
                    <button
                      data-active={i === active ? 'true' : 'false'}
                      onMouseEnter={() => setActive(i)}
                      onClick={() => { item.run(); onClose(); }}
                    >
                      <span className="palette-icon">
                        <ProjectCubeIcon size={13} className={`cube-role ${roleClass(item.project)}`} />
                      </span>
                      <span className="palette-row-main">
                        {item.project.keyPrefix && (
                          <span className="palette-key">
                            {renderHighlightedText(item.project.keyPrefix, item.query)}
                          </span>
                        )}
                        <span className="palette-title">
                          {renderHighlightedText(item.project.name, item.query)}
                        </span>
                      </span>
                      <span className="cat">{item.cat}</span>
                    </button>
                  ) : item.task ? (
                    <button
                      className={item.sub ? 'palette-task-detail' : undefined}
                      data-active={i === active ? 'true' : 'false'}
                      onMouseEnter={() => setActive(i)}
                      onClick={() => { item.run(); onClose(); }}
                    >
                      <span className="palette-icon">
                        <StatusIcon status={item.task.status || (item.task.done ? 'DONE' : 'TODO')} size={13} />
                      </span>
                      <span className="palette-row-body">
                        <span className="palette-row-main">
                          {item.task.taskKey && (
                            <span className="palette-key">
                              {renderHighlightedText(item.task.taskKey, item.query)}
                            </span>
                          )}
                          <span className="palette-title">
                            {renderHighlightedText(item.task.title, item.query)}
                          </span>
                        </span>
                        {item.sub && (
                          <span className="palette-sub">
                            {renderHighlightedText(item.sub, item.query)}
                          </span>
                        )}
                      </span>
                      <span className="cat">{item.cat}</span>
                    </button>
                  ) : item.comment ? (
                    <button
                      className="palette-comment"
                      data-active={i === active ? 'true' : 'false'}
                      onMouseEnter={() => setActive(i)}
                      onClick={() => { item.run(); onClose(); }}
                    >
                      <span className="palette-icon">
                        <CommentIcon size={13} />
                      </span>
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
                      <i />
                      <span className="palette-title">
                        {renderHighlightedText(item.label, trimmed)}
                      </span>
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

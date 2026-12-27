import { useState, useEffect, useMemo, useRef } from 'react';
import * as api from '../../api/index.js';
import { isLead, roleClass } from '../../lib/roles.js';
import { statusMeta } from '../../lib/tasks.js';
import { dueLabel, isOverdue } from '../../lib/dates.js';
import {
  renderHighlightedText,
  hasMatchInText,
  excerptAroundMatch
} from '../../lib/highlight.jsx';
import {
  SearchIcon,
  CloseIcon,
  ProjectCubeIcon,
  StatusIcon,
  CommentIcon
} from '../Icon.jsx';

const TABS = [
  { key: 'all', label: 'All' },
  { key: 'projects', label: 'Projects' },
  { key: 'tasks', label: 'Tasks' },
  { key: 'comments', label: 'Comments' }
];

const GROUP_TITLES = {
  projects: 'Projects',
  tasks: 'Tasks',
  comments: 'Comments',
  actions: 'Actions'
};

const PREFIX_RE = /^(projects?|tasks?|comments?):\s*(.*)$/i;

function parseInput(raw, activeTab) {
  const match = raw.match(PREFIX_RE);
  if (match) {
    const token = match[1].toLowerCase();
    const prefixTab = token.startsWith('project')
      ? 'projects'
      : token.startsWith('task')
        ? 'tasks'
        : 'comments';
    return {
      effectiveTab: prefixTab,
      effectiveQuery: match[2].trim(),
      hasPrefix: true
    };
  }
  return {
    effectiveTab: activeTab,
    effectiveQuery: raw.trim(),
    hasPrefix: false
  };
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
  const [tab, setTab] = useState('all');
  const [active, setActive] = useState(0);
  const [remoteState, setRemoteState] = useState({ query: '', projects: [], tasks: [], comments: [] });
  const inputRef = useRef(null);
  const activeBtnRef = useRef(null);

  useEffect(() => { inputRef.current?.focus(); }, []);

  const { effectiveTab, effectiveQuery, hasPrefix } = useMemo(
    () => parseInput(query, tab),
    [query, tab]
  );

  // Debounced (500ms) server-side hybrid search across projects, tasks, and comments
  // with AbortController cancellation so stale requests never overwrite newer typing.
  useEffect(() => {
    if (!effectiveQuery) {
      setRemoteState({ query: '', projects: [], tasks: [], comments: [] });
      return;
    }
    const abort = new AbortController();
    const timer = setTimeout(() => {
      Promise.all([
        api.listProjectsPage({ name: effectiveQuery, page: 0, size: 6, signal: abort.signal })
          .then((res) => (Array.isArray(res) ? res : (res?.content || [])))
          .catch((err) => {
            if (err?.name === 'AbortError') throw err;
            return [];
          }),
        onSelectTask
          ? api.listTasksPage({ q: effectiveQuery, page: 0, size: 8, signal: abort.signal })
              .then((res) => (Array.isArray(res) ? res : (res?.content || [])))
              .catch((err) => {
                if (err?.name === 'AbortError') throw err;
                return [];
              })
          : Promise.resolve([]),
        onSelectComment
          ? api.searchComments({ q: effectiveQuery, size: 6, signal: abort.signal })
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
            query: effectiveQuery,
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
  }, [effectiveQuery, onSelectTask, onSelectComment]);

  const { allItemsByGroup, tabCounts } = useMemo(() => {
    const needle = effectiveQuery.toLowerCase();
    const hasFreshRemote = Boolean(effectiveQuery && remoteState.query === effectiveQuery);

    const projectLookup = {};
    for (const p of projects) {
      if (p?.id) projectLookup[p.id] = p;
    }
    if (hasFreshRemote) {
      for (const p of remoteState.projects) {
        if (p?.id && !projectLookup[p.id]) projectLookup[p.id] = p;
      }
    }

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
      const cap = effectiveTab === 'projects' ? projects.length : 6;
      for (const p of projects) {
        if (!p || seenProjects.has(p.id)) continue;
        seenProjects.add(p.id);
        matchedProjects.push(p);
        if (matchedProjects.length >= cap) break;
      }
    }

    const projectItems = matchedProjects.map((p) => {
      const descMatched = Boolean(
        effectiveQuery
        && p.description
        && (
          hasMatchInText(p.description, effectiveQuery)
          || (!hasMatchInText(p.name, effectiveQuery) && !hasMatchInText(p.keyPrefix, effectiveQuery))
        )
      );
      return {
        key: `project-${p.id}`,
        group: 'projects',
        project: p,
        query: effectiveQuery,
        descExcerpt: descMatched ? excerptAroundMatch(p.description, effectiveQuery, 140) : '',
        pill: 'Project',
        run: () => onView({ type: 'project', id: p.id })
      };
    });

    // 2. Tasks (second)
    const taskItems = [];
    if (onSelectTask) {
      const matchedTasks = [];
      const seenTasks = new Set();
      if (needle) {
        // Keep all ranked server hits without client re-filtering so details, stemming,
        // and typo matches stay visible; merge local matches behind them for 0ms preview.
        if (hasFreshRemote) {
          for (const t of remoteState.tasks) {
            if (!t || seenTasks.has(t.id)) continue;
            seenTasks.add(t.id);
            matchedTasks.push(t);
            if (matchedTasks.length >= 8) break;
          }
        }
        if (matchedTasks.length < 8) {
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
            if (matchedTasks.length >= 8) break;
          }
        }
      } else if (effectiveTab === 'tasks') {
        for (const t of tasks) {
          if (!t || seenTasks.has(t.id)) continue;
          seenTasks.add(t.id);
          matchedTasks.push(t);
          if (matchedTasks.length >= 8) break;
        }
      }

      for (const t of matchedTasks) {
        const descMatched = Boolean(
          effectiveQuery
          && t.details
          && (
            hasMatchInText(t.details, effectiveQuery)
            || (!hasMatchInText(t.title, effectiveQuery) && !hasMatchInText(t.taskKey, effectiveQuery))
          )
        );
        const parentProject = projectLookup[t.projectId];
        taskItems.push({
          key: `task-${t.id}`,
          group: 'tasks',
          task: t,
          parentProjectName: parentProject?.name || '',
          query: effectiveQuery,
          descExcerpt: descMatched ? excerptAroundMatch(t.details, effectiveQuery, 150) : '',
          pill: 'Task',
          run: () => onSelectTask(t)
        });
      }
    }

    // 3. Comments (third)
    const commentItems = (hasFreshRemote && onSelectComment ? remoteState.comments : [])
      .slice(0, 6)
      .map((c) => ({
        key: `comment-${c.commentId}`,
        group: 'comments',
        comment: c,
        query: effectiveQuery,
        pill: 'Comment',
        run: () => onSelectComment(c, effectiveQuery)
      }));

    // 4. Actions (last, shown only on All tab)
    const actionsBase = [
      { key: 'new-task', group: 'actions', label: 'Create new task', pill: 'Action', run: () => onNewTask?.() },
      { key: 'new-project', group: 'actions', label: 'Create new project', pill: 'Action', run: () => onNewProject?.() },
      { key: 'mine', group: 'actions', label: 'My tasks', pill: 'Go', run: () => onView({ type: 'mine' }) },
      { key: 'all', group: 'actions', label: 'Everything', pill: 'Go', run: () => onView({ type: 'all' }) },
      { key: 'out', group: 'actions', label: 'Log out of this device', pill: 'Account', run: () => onLogout('this') },
      { key: 'outall', group: 'actions', label: 'Log out of all devices', pill: 'Account', run: () => onLogout('all') }
    ];
    const actionItems = needle
      ? actionsBase.filter((x) => x.label.toLowerCase().includes(needle))
      : actionsBase;

    const counts = {
      projects: projectItems.length,
      tasks: taskItems.length,
      comments: commentItems.length,
      all: projectItems.length + taskItems.length + commentItems.length + actionItems.length
    };

    return {
      allItemsByGroup: {
        projects: projectItems,
        tasks: taskItems,
        comments: commentItems,
        actions: actionItems
      },
      tabCounts: counts
    };
  }, [effectiveQuery, effectiveTab, projects, tasks, remoteState, onView, onSelectTask, onSelectComment, onNewTask, onNewProject, onLogout]);

  const items = useMemo(() => {
    if (effectiveTab === 'projects') return allItemsByGroup.projects;
    if (effectiveTab === 'tasks') return allItemsByGroup.tasks;
    if (effectiveTab === 'comments') return allItemsByGroup.comments;
    return [
      ...allItemsByGroup.projects,
      ...allItemsByGroup.tasks,
      ...allItemsByGroup.comments,
      ...allItemsByGroup.actions
    ];
  }, [effectiveTab, allItemsByGroup]);

  const groupCounts = useMemo(() => {
    const counts = { projects: 0, tasks: 0, comments: 0, actions: 0 };
    for (const item of items) {
      if (counts[item.group] !== undefined) counts[item.group] += 1;
    }
    return counts;
  }, [items]);

  useEffect(() => { setActive(0); }, [effectiveQuery, effectiveTab]);

  useEffect(() => {
    activeBtnRef.current?.scrollIntoView({ block: 'nearest' });
  }, [active]);

  function selectTab(nextTab) {
    setTab(nextTab);
    if (hasPrefix) {
      setQuery(effectiveQuery);
    }
    inputRef.current?.focus();
  }

  const onKeyDownRef = useRef(null);
  onKeyDownRef.current = (e) => {
    if (e.key === 'Tab') {
      e.preventDefault();
      const idx = TABS.findIndex((t) => t.key === effectiveTab);
      const step = e.shiftKey ? -1 : 1;
      const next = TABS[(idx + step + TABS.length) % TABS.length];
      selectTab(next.key);
      return;
    }
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActive((n) => Math.min(n + 1, Math.max(0, items.length - 1)));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActive((n) => Math.max(n - 1, 0));
    } else if (e.key === 'Enter' && items[active]) {
      e.preventDefault();
      items[active].run();
      onClose();
    } else if (e.key === 'Escape') {
      e.preventDefault();
      onClose();
    }
  };

  useEffect(() => {
    const handleKey = (e) => onKeyDownRef.current?.(e);
    window.addEventListener('keydown', handleKey);
    return () => window.removeEventListener('keydown', handleKey);
  }, []);

  const emptyMessage = effectiveQuery
    ? `No ${effectiveTab === 'all' ? 'results' : effectiveTab} match “${effectiveQuery}”.`
    : (effectiveTab === 'comments'
      ? 'Type to search across task comments.'
      : `No ${effectiveTab === 'all' ? 'items' : effectiveTab} to show yet.`);

  return (
    <div className="scrim top" onClick={onClose}>
      <div className="sheet palette" role="dialog" aria-modal="true" aria-label="Search workspace"
           onClick={(e) => e.stopPropagation()}>
        <div className="palette-input-wrap">
          <SearchIcon size={15} />
          <input
            ref={inputRef}
            value={query}
            aria-label="Search workspace"
            placeholder="Search projects, tasks, comments, or commands…"
            onChange={(e) => setQuery(e.target.value)}
          />
          {query && (
            <button
              type="button"
              className="palette-clear"
              aria-label="Clear search"
              onClick={() => { setQuery(''); inputRef.current?.focus(); }}
            >
              Clear
            </button>
          )}
          <button
            type="button"
            className="palette-close"
            title="Close (Esc)"
            aria-label="Close search"
            onClick={onClose}
          >
            <CloseIcon size={13} />
          </button>
        </div>

        <div className="palette-tabs" role="tablist" aria-label="Search categories">
          {TABS.map((t) => {
            const isSelected = effectiveTab === t.key;
            const count = tabCounts[t.key] ?? 0;
            return (
              <button
                key={t.key}
                type="button"
                role="tab"
                aria-selected={isSelected ? 'true' : 'false'}
                className={`palette-tab${isSelected ? ' active' : ''}`}
                onClick={() => selectTab(t.key)}
              >
                {t.key !== 'all' && (
                  <span className={`palette-cat-dot cat-${t.key}`} aria-hidden="true" />
                )}
                <span>{t.label}</span>
                {effectiveQuery && count > 0 && (
                  <span className="palette-tab-count">{count}</span>
                )}
              </button>
            );
          })}
        </div>

        {items.length === 0 ? (
          <p className="none">{emptyMessage}</p>
        ) : (
          <ul>
            {items.map((item, i) => {
              const prevGroup = i > 0 ? items[i - 1].group : null;
              const isGroupStart = item.group !== prevGroup;
              const isActive = i === active;

              return (
                <li
                  key={item.key}
                  className={isGroupStart && i > 0 ? 'palette-group-start' : undefined}
                >
                  {isGroupStart && (
                    <div className={`palette-section-label cat-${item.group}`} role="presentation">
                      <span className="palette-section-title">
                        <span className={`palette-cat-dot cat-${item.group}`} aria-hidden="true" />
                        <span>{GROUP_TITLES[item.group]}</span>
                      </span>
                      <span className="palette-section-count">{groupCounts[item.group]}</span>
                    </div>
                  )}

                  {item.project ? (() => {
                    const p = item.project;
                    const taskCount = typeof p.totalTaskCount === 'number' ? p.totalTaskCount : null;
                    return (
                      <button
                        ref={isActive ? activeBtnRef : null}
                        className="palette-row"
                        data-active={isActive ? 'true' : 'false'}
                        onMouseEnter={() => setActive(i)}
                        onClick={() => { item.run(); onClose(); }}
                      >
                        <span className="palette-icon">
                          <ProjectCubeIcon size={14} className={`cube-role ${roleClass(p)}`} />
                        </span>
                        <div className="palette-item-body">
                          <div className="palette-item-title">
                            {renderHighlightedText(p.name, item.query)}
                          </div>
                          <div className="palette-item-meta">
                            {p.keyPrefix && (
                              <>
                                <span className="palette-meta-key">
                                  {renderHighlightedText(p.keyPrefix, item.query)}
                                </span>
                                <span className="palette-meta-sep" aria-hidden="true">·</span>
                              </>
                            )}
                            <span>{isLead(p.role) ? 'Lead' : 'Member'}</span>
                            {taskCount !== null && (
                              <>
                                <span className="palette-meta-sep" aria-hidden="true">·</span>
                                <span>{taskCount} {taskCount === 1 ? 'task' : 'tasks'}</span>
                              </>
                            )}
                          </div>
                          {item.descExcerpt && (
                            <div className="palette-item-desc">
                              {renderHighlightedText(item.descExcerpt, item.query)}
                            </div>
                          )}
                        </div>
                        <span className={`palette-type-pill cat-${item.group}`}>{item.pill}</span>
                      </button>
                    );
                  })() : item.task ? (() => {
                    const t = item.task;
                    const st = statusMeta(t.status || (t.done ? 'DONE' : 'TODO'));
                    const over = isOverdue(t);
                    return (
                      <button
                        ref={isActive ? activeBtnRef : null}
                        className="palette-row"
                        data-active={isActive ? 'true' : 'false'}
                        onMouseEnter={() => setActive(i)}
                        onClick={() => { item.run(); onClose(); }}
                      >
                        <span className="palette-icon">
                          <StatusIcon status={st.value} size={14} />
                        </span>
                        <div className="palette-item-body">
                          <div className="palette-item-title">
                            {renderHighlightedText(t.title, item.query)}
                          </div>
                          <div className="palette-item-meta">
                            {t.taskKey && (
                              <>
                                <span className="palette-meta-key">
                                  {renderHighlightedText(t.taskKey, item.query)}
                                </span>
                                <span className="palette-meta-sep" aria-hidden="true">·</span>
                              </>
                            )}
                            {item.parentProjectName && (
                              <>
                                <span>{item.parentProjectName}</span>
                                <span className="palette-meta-sep" aria-hidden="true">·</span>
                              </>
                            )}
                            <span>{st.label}</span>
                            {t.dueDate && (
                              <>
                                <span className="palette-meta-sep" aria-hidden="true">·</span>
                                <span className={over ? 'palette-meta-over' : undefined}>
                                  {dueLabel(t.dueDate)}
                                </span>
                              </>
                            )}
                          </div>
                          {item.descExcerpt && (
                            <div className="palette-item-desc">
                              {renderHighlightedText(item.descExcerpt, item.query)}
                            </div>
                          )}
                        </div>
                        <span className={`palette-type-pill cat-${item.group}`}>{item.pill}</span>
                      </button>
                    );
                  })() : item.comment ? (
                    <button
                      ref={isActive ? activeBtnRef : null}
                      className="palette-row"
                      data-active={isActive ? 'true' : 'false'}
                      onMouseEnter={() => setActive(i)}
                      onClick={() => { item.run(); onClose(); }}
                    >
                      <span className="palette-icon">
                        <CommentIcon size={13} />
                      </span>
                      <div className="palette-item-body">
                        <div className="palette-comment-lead">
                          {renderHighlightedText(item.comment.snippet, item.query)}
                        </div>
                        <div className="palette-item-meta">
                          {item.comment.taskKey && (
                            <>
                              <span className="palette-meta-key">{item.comment.taskKey}</span>
                              <span className="palette-meta-sep" aria-hidden="true">·</span>
                            </>
                          )}
                          {item.comment.taskTitle && (
                            <>
                              <span>{item.comment.taskTitle}</span>
                              <span className="palette-meta-sep" aria-hidden="true">·</span>
                            </>
                          )}
                          <span>{item.comment.authorUsername || 'Member'}</span>
                        </div>
                      </div>
                      <span className={`palette-type-pill cat-${item.group}`}>{item.pill}</span>
                    </button>
                  ) : (
                    <button
                      ref={isActive ? activeBtnRef : null}
                      data-active={isActive ? 'true' : 'false'}
                      onMouseEnter={() => setActive(i)}
                      onClick={() => { item.run(); onClose(); }}
                    >
                      <i />
                      <span className="palette-title">
                        {renderHighlightedText(item.label, effectiveQuery)}
                      </span>
                      <span className={`palette-type-pill cat-${item.group}`}>{item.pill}</span>
                    </button>
                  )}
                </li>
              );
            })}
          </ul>
        )}

        <div className="palette-foot">
          <span><kbd>↑↓</kbd> move</span>
          <span><kbd>↵</kbd> open</span>
          <span><kbd>Tab</kbd> category</span>
          <span><kbd>Esc</kbd> close</span>
        </div>
      </div>
    </div>
  );
}

import { useState, useEffect } from 'react';
import * as api from '../../api/index.js';
import QuickMenu from '../ui/QuickMenu.jsx';
import {
  ProjectCubeIcon,
  StatusIcon,
  PriorityIcon,
  UsersIcon,
  CalendarIcon,
  SlidersIcon,
  ActivityIcon,
  ComposeIcon
} from '../Icon.jsx';
import { fmtDate } from '../../lib/dates.js';
import { isLead, roleClass, initials } from '../../lib/roles.js';
import { statusMeta } from '../../lib/tasks.js';

const PROJECT_STATUSES = [
  { value: 'BACKLOG', label: 'Backlog' },
  { value: 'PLANNED', label: 'Planned' },
  { value: 'IN_PROGRESS', label: 'In Progress' },
  { value: 'COMPLETED', label: 'Completed' },
  { value: 'CANCELLED', label: 'Cancelled' }
];

const PROJECT_PRIORITIES = [
  { value: 'URGENT', label: 'Urgent' },
  { value: 'HIGH', label: 'High' },
  { value: 'MEDIUM', label: 'Medium' },
  { value: 'LOW', label: 'Low' }
];

function formatProjectStatus(status) {
  return PROJECT_STATUSES.find((s) => s.value === status)?.label || 'In Progress';
}

function formatProjectPriority(priority) {
  return PROJECT_PRIORITIES.find((p) => p.value === priority)?.label || 'Medium';
}

function formatActivityMessage(item) {
  const act = item.action || '';
  const ch = item.changes || {};
  switch (act) {
    case 'PROJECT_CREATED': return `created project ${ch.name ? `“${ch.name}”` : ''}`;
    case 'PROJECT_UPDATED': return 'updated project settings';
    case 'MEMBER_ADDED': return `added ${ch.username || 'a member'} as ${(ch.role || 'member').toLowerCase()}`;
    case 'MEMBER_REMOVED': return 'removed a member';
    case 'MEMBER_ROLE_CHANGED': return `changed ${ch.username || 'member'}’s role to ${(ch.role || '').toLowerCase()}`;
    case 'TASK_CREATED': return `created ${ch.taskKey || 'a task'}${ch.title ? ` — ${ch.title}` : ''}`;
    case 'TASK_UPDATED': return `updated ${ch.taskKey || ch.title || 'a task'}`;
    case 'TASK_STATUS_CHANGED': return `moved ${ch.taskKey || ch.title || 'a task'} to ${statusMeta(ch.status).label}`;
    case 'TASK_DELETED': return `deleted ${ch.taskKey || ch.title || 'a task'}`;
    case 'TASK_COMMENT_DELETED': return `removed a comment on ${ch.taskKey || ch.title || 'a task'}`;
    case 'TASK_COMMENTED': return `commented on ${ch.taskKey || ch.title || 'a task'}`;
    default: return act.replace(/_/g, ' ').toLowerCase();
  }
}

export default function ProjectOverview({
  project,
  tasks,
  members = [],
  onEnsureMembers,
  tab = 'overview',
  showSidebar = true,
  onSwitchTab,
  onQuickUpdate,
  onOpenMembers,
  onEditProject
}) {
  const canManage = isLead(project.role);
  const rCls = roleClass(project);

  const [description, setDescription] = useState(project.description || '');
  const [editingDesc, setEditingDesc] = useState(false);
  const [activity, setActivity] = useState([]);
  const [activityCursor, setActivityCursor] = useState(null);
  const [activityHasMore, setActivityHasMore] = useState(false);
  const [loadingMoreActivity, setLoadingMoreActivity] = useState(false);
  const [savingDesc, setSavingDesc] = useState(false);

  useEffect(() => {
    setEditingDesc(false);
  }, [project.id]);

  useEffect(() => {
    if (!editingDesc) {
      setDescription(project.description || '');
    }
  }, [project.id, project.description, project.version, editingDesc]);

  useEffect(() => {
    if (project?.id && onEnsureMembers) {
      onEnsureMembers(project.id);
    }
  }, [project?.id, onEnsureMembers]);

  useEffect(() => {
    let live = true;
    api.listActivity(project.id)
      .then((a) => {
        if (!live) return;
        const items = Array.isArray(a) ? a : (a?.items || []);
        setActivity(items);
        setActivityCursor(a?.nextCursor || null);
        setActivityHasMore(Boolean(a?.hasMore));
      })
      .catch(() => {
        if (!live) return;
        setActivity([]);
        setActivityCursor(null);
        setActivityHasMore(false);
      });
    return () => { live = false; };
  }, [project.id, project.version]);

  async function loadOlderActivity() {
    if (loadingMoreActivity || !activityHasMore || !activityCursor) return;
    setLoadingMoreActivity(true);
    try {
      const next = await api.listActivity(project.id, { cursor: activityCursor });
      const older = Array.isArray(next) ? next : (next?.items || []);
      setActivity((prev) => {
        const seen = new Set(prev.map((x) => x.id));
        return [...prev, ...older.filter((x) => !seen.has(x.id))];
      });
      setActivityCursor(next?.nextCursor || null);
      setActivityHasMore(Boolean(next?.hasMore));
    } finally {
      setLoadingMoreActivity(false);
    }
  }

  const hasServerCounts = typeof project.totalTaskCount === 'number';
  const projectTasks = hasServerCounts ? [] : tasks.filter((t) => t.projectId === project.id);
  const scopeCount = hasServerCounts ? project.totalTaskCount : projectTasks.length;
  const startedCount = hasServerCounts
    ? (project.startedTaskCount ?? 0)
    : projectTasks.filter((t) => t.status === 'IN_PROGRESS' || t.status === 'IN_REVIEW').length;
  const doneCount = hasServerCounts
    ? (project.doneTaskCount ?? 0)
    : projectTasks.filter((t) => t.status === 'DONE' || (t.status == null && t.done)).length;
  const pctDone = scopeCount > 0 ? Math.round((doneCount / scopeCount) * 100) : 0;
  const pctStarted = scopeCount > 0 ? Math.round((startedCount / scopeCount) * 100) : 0;

  const descDirty = description !== (project.description || '');

  function cancelDescriptionEdit() {
    setDescription(project.description || '');
    setEditingDesc(false);
  }

  async function saveDescription() {
    if (!canManage || !descDirty) return;
    setSavingDesc(true);
    try {
      const ok = await onQuickUpdate(project, { description: description.trim() });
      if (ok !== false) {
        setEditingDesc(false);
      }
    } finally {
      setSavingDesc(false);
    }
  }

  const statusMenuItems = PROJECT_STATUSES.map((s) => ({
    value: s.value,
    label: s.label,
    icon: <StatusIcon status={s.value} size={14} />,
    active: s.value === project.status
  }));

  const priorityMenuItems = PROJECT_PRIORITIES.map((p) => ({
    value: p.value,
    label: p.label,
    icon: <PriorityIcon priority={p.value} size={12} />,
    active: p.value === project.priority
  }));

  if (tab === 'activity') {
    return (
      <div className="proj-activity-page">
        <div className="proj-activity-inner">
          <div className="proj-section-label">
            <ActivityIcon size={13} />
            <span>Project activity</span>
          </div>
          {activity.length === 0 ? (
            <p className="muted-copy">No activity recorded for this project yet.</p>
          ) : (
            <>
              <ol className="timeline wide">
                {activity.map((item) => {
                  const actor = members.find((m) => m.id === item.actorId);
                  return (
                    <li key={item.id} className="timeline-item">
                      <i className="timeline-dot" aria-hidden="true" />
                      <div className="timeline-copy">
                        <b>{actor ? actor.username : 'Member'}</b>{' '}
                        <span>{formatActivityMessage(item)}</span>
                        <div className="timeline-time">{fmtDate(item.createdAt)}</div>
                      </div>
                    </li>
                  );
                })}
              </ol>
              {activityHasMore && (
                <div className="list-load-more">
                  <button
                    type="button"
                    className="btn-ghost-clean bordered"
                    disabled={loadingMoreActivity}
                    onClick={loadOlderActivity}
                  >
                    {loadingMoreActivity ? 'Loading…' : 'Load older activity'}
                  </button>
                </div>
              )}
            </>
          )}
        </div>
      </div>
    );
  }

  return (
    <div className={`proj-overview${showSidebar ? ' with-sidebar' : ''}`}>
      {/* ── Main Centered Editorial Column ── */}
      <div className="proj-main">
        <div className="proj-main-inner">
          <div className={`proj-tile ${rCls}`}>
            <ProjectCubeIcon size={20} className={`cube-role ${rCls}`} />
          </div>

          <h1 className="proj-heading">{project.name}</h1>

          <p className="proj-subtitle">
            {project.keyPrefix ? `${project.keyPrefix} · ` : ''}
            {canManage ? 'You lead this project' : 'You are a member of this project'}
          </p>

          {/* Horizontal Properties Pill Bar */}
          <div className="proj-pillbar">
            {canManage ? (
              <QuickMenu
                header="Project status"
                items={statusMenuItems}
                onSelect={(status) => onQuickUpdate(project, { status })}
                trigger={(
                  <span className="meta-pill interactive">
                    <StatusIcon status={project.status || 'IN_PROGRESS'} size={13} />
                    <span>{formatProjectStatus(project.status)}</span>
                  </span>
                )}
              />
            ) : (
              <span className="meta-pill">
                <StatusIcon status={project.status || 'IN_PROGRESS'} size={13} />
                <span>{formatProjectStatus(project.status)}</span>
              </span>
            )}

            {canManage ? (
              <QuickMenu
                header="Project priority"
                items={priorityMenuItems}
                onSelect={(priority) => onQuickUpdate(project, { priority })}
                trigger={(
                  <span className="meta-pill interactive">
                    <PriorityIcon priority={project.priority || 'MEDIUM'} size={11} />
                    <span>{formatProjectPriority(project.priority)}</span>
                  </span>
                )}
              />
            ) : (
              <span className="meta-pill">
                <PriorityIcon priority={project.priority || 'MEDIUM'} size={11} />
                <span>{formatProjectPriority(project.priority)}</span>
              </span>
            )}

            <button
              type="button"
              className="meta-pill interactive"
              onClick={() => onOpenMembers(project)}
            >
              <UsersIcon size={13} />
              <span>{members.length || project.memberCount || 1} members</span>
            </button>

            <button
              type="button"
              className={`meta-pill${canManage ? ' interactive' : ''}`}
              onClick={() => { if (canManage) onEditProject(project); }}
            >
              <CalendarIcon size={13} />
              <span>
                {project.startDate ? fmtDate(project.startDate) : 'Start'}
                {' → '}
                {project.dueDate ? fmtDate(project.dueDate) : 'Target date'}
              </span>
            </button>

            {canManage && (
              <button
                type="button"
                className="meta-pill interactive"
                onClick={() => onEditProject(project)}
                title="Edit project settings"
              >
                <SlidersIcon size={13} />
                <span>Edit</span>
              </button>
            )}
          </div>

          {/* Latest Activity Card */}
          <div className="proj-card-box">
            <div className="proj-card-box-head">
              <span>Latest activity</span>
              <button
                type="button"
                className="link-subtle"
                onClick={() => onSwitchTab('activity')}
              >
                View all
              </button>
            </div>

            {activity.length === 0 ? (
              <p className="muted-copy" style={{ margin: 0 }}>No updates recorded yet.</p>
            ) : (
              <div className="proj-latest-list">
                {activity.slice(0, 4).map((item) => {
                  const actor = members.find((m) => m.id === item.actorId);
                  return (
                    <div key={item.id} className="proj-latest-row">
                      <span className="proj-latest-copy">
                        <b>{actor ? actor.username : 'Member'}</b> {formatActivityMessage(item)}
                      </span>
                      <span className="proj-latest-time">{fmtDate(item.createdAt)}</span>
                    </div>
                  );
                })}
              </div>
            )}
          </div>

          {/* Description */}
          <div className="proj-desc-section">
            <div className="proj-desc-head">
              <div className="proj-section-label">Description</div>
              {canManage && !editingDesc && (
                <button
                  type="button"
                  className="btn-ghost-clean bordered proj-desc-edit-btn"
                  onClick={() => {
                    setDescription(project.description || '');
                    setEditingDesc(true);
                  }}
                >
                  <ComposeIcon size={12} />
                  <span>Edit</span>
                </button>
              )}
            </div>
            {canManage && editingDesc ? (
              <>
                <textarea
                  className="proj-desc-editor editing"
                  value={description}
                  placeholder="Write a project description, goals, or scope…"
                  autoFocus
                  onChange={(e) => setDescription(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === 'Escape' && !savingDesc) {
                      e.preventDefault();
                      cancelDescriptionEdit();
                    } else if ((e.metaKey || e.ctrlKey) && e.key === 'Enter' && descDirty && !savingDesc) {
                      e.preventDefault();
                      saveDescription();
                    }
                  }}
                />
                <div className="doc-save-bar">
                  <span className="muted-copy" style={{ fontSize: '12px' }}>
                    {descDirty ? 'Unsaved changes' : 'Editing description'}
                  </span>
                  <div style={{ display: 'flex', gap: '8px' }}>
                    <button
                      type="button"
                      className="btn-ghost-clean bordered"
                      disabled={savingDesc}
                      onClick={cancelDescriptionEdit}
                    >
                      Cancel
                    </button>
                    <button
                      type="button"
                      className="btn-neutral"
                      disabled={savingDesc || !descDirty}
                      onClick={saveDescription}
                    >
                      {savingDesc ? 'Saving…' : 'Save'}
                    </button>
                  </div>
                </div>
              </>
            ) : (
              <div className={`proj-desc-readonly${project.description ? '' : ' empty'}`}>
                {project.description || 'No description added yet.'}
              </div>
            )}
          </div>
        </div>
      </div>

      {/* ── Right Properties & Progress Sidebar (300px) ── */}
      {showSidebar && (
        <aside className="proj-sidebar" aria-label="Project properties">
          <div className="pside-sec">
            <div className="pside-head">Properties</div>
            <div className="prop-grid">
              <span className="prop-label">Status</span>
              <div className="prop-value">
                {canManage ? (
                  <QuickMenu
                    header="Project status"
                    items={statusMenuItems}
                    onSelect={(status) => onQuickUpdate(project, { status })}
                    trigger={(
                      <span className="prop-btn">
                        <StatusIcon status={project.status || 'IN_PROGRESS'} size={13} />
                        <span>{formatProjectStatus(project.status)}</span>
                      </span>
                    )}
                  />
                ) : (
                  <span className="prop-static">
                    <StatusIcon status={project.status || 'IN_PROGRESS'} size={13} />
                    <span>{formatProjectStatus(project.status)}</span>
                  </span>
                )}
              </div>

              <span className="prop-label">Priority</span>
              <div className="prop-value">
                {canManage ? (
                  <QuickMenu
                    header="Project priority"
                    items={priorityMenuItems}
                    onSelect={(priority) => onQuickUpdate(project, { priority })}
                    trigger={(
                      <span className="prop-btn">
                        <PriorityIcon priority={project.priority || 'MEDIUM'} size={12} />
                        <span>{formatProjectPriority(project.priority)}</span>
                      </span>
                    )}
                  />
                ) : (
                  <span className="prop-static">
                    <PriorityIcon priority={project.priority || 'MEDIUM'} size={12} />
                    <span>{formatProjectPriority(project.priority)}</span>
                  </span>
                )}
              </div>

              <span className="prop-label">Key prefix</span>
              <div className="prop-value">
                <span className="task-key">{project.keyPrefix || 'PRJ'}</span>
              </div>

              <span className="prop-label">Members</span>
              <div className="prop-value">
                <button
                  type="button"
                  className="prop-btn"
                  onClick={() => onOpenMembers(project)}
                >
                  <span className="avatar-stack">
                    {members.slice(0, 3).map((m) => (
                      <span key={m.id} className="mini-avatar" title={m.username}>
                        {initials(m.username)}
                      </span>
                    ))}
                  </span>
                  <span>{members.length || project.memberCount || 1} total</span>
                </button>
              </div>

              <span className="prop-label">Dates</span>
              <div className="prop-value">
                <button
                  type="button"
                  className={`prop-btn${canManage ? '' : ' static'}`}
                  onClick={() => { if (canManage) onEditProject(project); }}
                >
                  <CalendarIcon size={12} />
                  <span>
                    {project.startDate ? fmtDate(project.startDate) : '—'}
                    {' → '}
                    {project.dueDate ? fmtDate(project.dueDate) : '—'}
                  </span>
                </button>
              </div>
            </div>
          </div>

          <div className="pside-sec">
            <div className="pside-head">Progress</div>
            <div className="pside-kpis">
              <div className="kpi">
                <span className="kpi-label"><i style={{ background: '#6B7280' }} />Scope</span>
                <b>{scopeCount}</b>
              </div>
              <div className="kpi">
                <span className="kpi-label"><i style={{ background: '#EAB308' }} />Started</span>
                <b>{startedCount}</b>
              </div>
              <div className="kpi">
                <span className="kpi-label"><i style={{ background: '#4FA97B' }} />Completed</span>
                <b>{doneCount}</b>
              </div>
            </div>

            <div className="pside-bar" title={`${pctDone}% completed · ${pctStarted}% started`}>
              <span className="seg-done" style={{ width: `${pctDone}%` }} />
              <span className="seg-progress" style={{ width: `${pctStarted}%` }} />
            </div>
          </div>
        </aside>
      )}
    </div>
  );
}

import { useState, useEffect } from 'react';
import * as api from '../../api/index.js';
import QuickMenu from '../ui/QuickMenu.jsx';
import {
  LockIcon,
  CloseIcon,
  StatusIcon,
  PriorityIcon,
  ProjectCubeIcon,
  UserCircleIcon,
  TrashIcon,
  CalendarIcon
} from '../Icon.jsx';
import { fmtDate } from '../../lib/dates.js';
import { isLead, roleClass, isSolo, initials } from '../../lib/roles.js';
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
  return act.replace(/_/g, ' ').toLowerCase();
}

export default function Inspector({
  task,
  project,
  me,
  conflict,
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
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);

  useEffect(() => {
    setTitle(task.title || '');
    setDetails(task.details || '');
    setError(null);
  }, [task.id, task.version, task.title, task.details]);

  const docDirty = title !== (task.title || '') || details !== (task.details || '');

  useEffect(() => {
    const onKey = (e) => {
      if (e.key === 'Escape' && !docDirty) onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose, docDirty]);

  useEffect(() => {
    if (!project?.id) return;
    let live = true;
    Promise.all([
      api.listMembers(project.id).catch(() => []),
      api.listActivity(project.id).catch(() => [])
    ]).then(([m, a]) => {
      if (!live) return;
      setMembers(m || []);
      setActivity(a || []);
    });
    return () => { live = false; };
  }, [project?.id, task.version]);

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
            {isSolo(project) ? (
              <span className="prop-static" title="Solo project — add a member to reassign">
                <LockIcon />
                <span>{currentAssignee ? currentAssignee.username : 'You'}</span>
              </span>
            ) : canEdit ? (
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

      {/* Activity */}
      <div className="panel-sec">
        <div className="pside-head">Activity</div>
        {shownActivity.length === 0 ? (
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
                    <div className="timeline-time">{fmtDate(item.createdAt)}</div>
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

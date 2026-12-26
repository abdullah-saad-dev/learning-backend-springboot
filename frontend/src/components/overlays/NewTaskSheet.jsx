import { useState, useEffect, useMemo } from 'react';
import * as api from '../../api/index.js';
import QuickMenu from '../ui/QuickMenu.jsx';
import {
  ProjectCubeIcon,
  StatusIcon,
  PriorityIcon,
  ChevronDownIcon,
  UserCircleIcon
} from '../Icon.jsx';
import { roleClass, initials } from '../../lib/roles.js';
import {
  TASK_STATUSES,
  TASK_PRIORITIES,
  statusMeta,
  priorityMeta
} from '../../lib/tasks.js';

export default function NewTaskSheet({
  projects,
  membersByProject = {},
  onEnsureMembers,
  me,
  defaultProjectId,
  defaultStatus = 'TODO',
  onClose,
  onCreated
}) {
  const initialProject = defaultProjectId || projects[0]?.id || '';
  const initialMembers = membersByProject[initialProject] || (me ? [me] : []);

  const [form, setForm] = useState({
    projectId: initialProject,
    title: '',
    details: '',
    status: defaultStatus || 'TODO',
    priority: 'NONE',
    dueDate: '',
    assigneeId: ''
  });
  const [members, setMembers] = useState(initialMembers);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  useEffect(() => {
    if (!form.projectId) {
      setMembers([]);
      return;
    }
    const cached = membersByProject[form.projectId];
    if (cached && cached.length > 0) {
      setMembers(cached);
      setForm((f) => {
        const nextAssigneeId = cached.some((m) => m.id === f.assigneeId) ? f.assigneeId : '';
        return nextAssigneeId === f.assigneeId ? f : { ...f, assigneeId: nextAssigneeId };
      });
    }

    let live = true;
    const loader = onEnsureMembers
      ? onEnsureMembers(form.projectId)
      : api.listMembers(form.projectId);
    loader
      .then((m) => {
        if (!live || !Array.isArray(m) || m.length === 0) return;
        setMembers(m);
        setForm((f) => {
          const nextAssigneeId = m.some((x) => x.id === f.assigneeId) ? f.assigneeId : '';
          return nextAssigneeId === f.assigneeId ? f : { ...f, assigneeId: nextAssigneeId };
        });
      })
      .catch(() => {
        // Keep cached members visible if a transient network error occurs.
      });
    return () => { live = false; };
  }, [form.projectId, membersByProject, onEnsureMembers]);

  const setField = (key, value) => setForm((f) => ({ ...f, [key]: value }));

  const selectedProject = useMemo(
    () => projects.find((p) => p.id === form.projectId) || null,
    [projects, form.projectId]
  );

  const selectedAssignee = useMemo(
    () => members.find((m) => m.id === form.assigneeId) || null,
    [members, form.assigneeId]
  );

  const projectItems = projects.map((p) => ({
    value: p.id,
    label: p.name,
    sub: p.keyPrefix || undefined,
    icon: <ProjectCubeIcon size={14} className={`cube-role ${roleClass(p)}`} />,
    active: p.id === form.projectId
  }));

  const statusItems = TASK_STATUSES.map((s) => ({
    value: s.value,
    label: s.label,
    icon: <StatusIcon status={s.value} size={14} />,
    active: s.value === form.status
  }));

  const priorityItems = TASK_PRIORITIES.map((p) => ({
    value: p.value,
    label: p.label,
    icon: <PriorityIcon priority={p.value} size={12} />,
    active: p.value === form.priority
  }));

  const assigneeItems = [
    {
      value: '__unassigned__',
      label: 'Unassigned',
      icon: <UserCircleIcon size={14} />,
      active: !form.assigneeId
    },
    ...members.map((m) => ({
      value: m.id,
      label: m.username,
      sub: m.role === 'MANAGER' ? 'Manager' : (m.email || undefined),
      icon: <span className="mini-avatar">{initials(m.username)}</span>,
      active: m.id === form.assigneeId
    }))
  ];

  async function submit(e) {
    e.preventDefault();
    if (!form.projectId || !form.title.trim()) {
      setError('Project and title are required.');
      return;
    }
    setError(null);
    setBusy(true);
    try {
      const created = await api.createTask({
        projectId: form.projectId,
        title: form.title.trim(),
        details: form.details.trim() || null,
        status: form.status,
        priority: form.priority,
        done: form.status === 'DONE',
        dueDate: form.dueDate || null,
        assigneeId: form.assigneeId || null
      });
      onCreated(created);
    } catch (err) {
      setError(
        !err.status
          ? 'Could not reach the server. Check that Spring Boot is running on port 8080.'
          : (err.detail || 'Could not create task.')
      );
      setBusy(false);
    }
  }

  return (
    <div className="scrim center" onClick={onClose}>
      <div
        className="sheet"
        role="dialog"
        aria-modal="true"
        aria-label="New task"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="sheet-head">
          <h2>New task</h2>
          <p>Assign it to a project and optionally set a due date or assignee.</p>
        </div>

        <form onSubmit={submit}>
          <div className="sheet-body">
            {error && <div className="banner warn" role="alert">{error}</div>}

            <div className="field">
              <label>Project</label>
              <QuickMenu
                matchTriggerWidth
                ariaLabel="Select project"
                items={projectItems}
                onSelect={(val) => setField('projectId', val)}
                trigger={(
                  <span className="field-menu-btn">
                    <span className="field-menu-left">
                      {selectedProject && (
                        <ProjectCubeIcon size={14} className={`cube-role ${roleClass(selectedProject)}`} />
                      )}
                      <span>{selectedProject ? selectedProject.name : 'Select project'}</span>
                    </span>
                    <ChevronDownIcon size={11} />
                  </span>
                )}
              />
            </div>

            <div className="field">
              <label htmlFor="nt-title">Title</label>
              <input
                id="nt-title"
                value={form.title}
                onChange={(e) => setField('title', e.target.value)}
                placeholder="What needs to be done?"
                autoFocus
                required
              />
            </div>

            <div className="field">
              <label htmlFor="nt-details">Details</label>
              <textarea
                id="nt-details"
                value={form.details}
                onChange={(e) => setField('details', e.target.value)}
                placeholder="Context, acceptance criteria, or notes…"
              />
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '12px', marginBottom: '14px' }}>
              <div className="field" style={{ marginBottom: 0 }}>
                <label>Status</label>
                <QuickMenu
                  matchTriggerWidth
                  ariaLabel="Select status"
                  items={statusItems}
                  onSelect={(val) => setField('status', val)}
                  trigger={(
                    <span className="field-menu-btn">
                      <span className="field-menu-left">
                        <StatusIcon status={form.status} size={14} />
                        <span>{statusMeta(form.status).label}</span>
                      </span>
                      <ChevronDownIcon size={11} />
                    </span>
                  )}
                />
              </div>

              <div className="field" style={{ marginBottom: 0 }}>
                <label>Priority</label>
                <QuickMenu
                  matchTriggerWidth
                  ariaLabel="Select priority"
                  items={priorityItems}
                  onSelect={(val) => setField('priority', val)}
                  trigger={(
                    <span className="field-menu-btn">
                      <span className="field-menu-left">
                        <PriorityIcon priority={form.priority} size={12} />
                        <span>{priorityMeta(form.priority).label}</span>
                      </span>
                      <ChevronDownIcon size={11} />
                    </span>
                  )}
                />
              </div>
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '12px' }}>
              <div className="field" style={{ marginBottom: 0 }}>
                <label htmlFor="nt-due">Due date</label>
                <input
                  id="nt-due"
                  type="date"
                  value={form.dueDate}
                  onChange={(e) => setField('dueDate', e.target.value)}
                />
              </div>

              <div className="field" style={{ marginBottom: 0 }}>
                <label>Assignee</label>
                <QuickMenu
                  matchTriggerWidth
                  align="right"
                  ariaLabel="Select assignee"
                  items={assigneeItems}
                  onSelect={(val) => setField('assigneeId', val === '__unassigned__' ? '' : val)}
                  trigger={(
                    <span className="field-menu-btn">
                      <span className="field-menu-left">
                        {selectedAssignee ? (
                          <>
                            <span className="mini-avatar">{initials(selectedAssignee.username)}</span>
                            <span className="field-menu-ellipsis">{selectedAssignee.username}</span>
                          </>
                        ) : (
                          <>
                            <UserCircleIcon size={14} />
                            <span className="field-menu-ellipsis" style={{ color: 'var(--txt-mute)' }}>
                              Unassigned
                            </span>
                          </>
                        )}
                      </span>
                      <ChevronDownIcon size={11} />
                    </span>
                  )}
                />
              </div>
            </div>
          </div>

          <div className="sheet-foot">
            <button type="button" className="btn btn-ghost" onClick={onClose}>Cancel</button>
            <button
              type="submit"
              className="btn btn-primary"
              style={{ width: 'auto', marginTop: 0 }}
              disabled={busy || projects.length === 0}
            >
              {busy ? 'Creating…' : 'Create task'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}

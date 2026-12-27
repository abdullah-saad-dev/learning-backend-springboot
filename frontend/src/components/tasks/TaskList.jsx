import { useState, useEffect, useMemo } from 'react';
import TaskRow from './TaskRow.jsx';
import {
  ChevronIcon,
  PlusIcon,
  StatusIcon,
  PriorityIcon,
  ProjectCubeIcon
} from '../Icon.jsx';
import { isLead, roleClass } from '../../lib/roles.js';
import { TASK_PRIORITIES } from '../../lib/tasks.js';

const PAGE_SIZE = 25;

const STATUS_GROUP_ORDER = [
  { key: 'IN_PROGRESS', label: 'In Progress' },
  { key: 'IN_REVIEW', label: 'In Review' },
  { key: 'TODO', label: 'Todo' },
  { key: 'BACKLOG', label: 'Backlog' },
  { key: 'DONE', label: 'Done' },
  { key: 'CANCELLED', label: 'Cancelled' }
];

function EmptyState({ title, body, hasProjects, onNewTask, onNewProject }) {
  return (
    <div className="empty">
      <h3>{title}</h3>
      <p>{body}</p>
      <div style={{ display: 'flex', justifyContent: 'center', gap: '10px', flexWrap: 'wrap' }}>
        {hasProjects ? (
          onNewTask && (
            <button type="button" className="btn-ghost-clean bordered" onClick={() => onNewTask('TODO')}>
              <PlusIcon size={13} />
              <span>New task</span>
            </button>
          )
        ) : (
          onNewProject && (
            <button type="button" className="btn-ghost-clean bordered" onClick={onNewProject}>
              <PlusIcon size={13} />
              <span>New project</span>
            </button>
          )
        )}
      </div>
    </div>
  );
}

export default function TaskList({
  tasks,
  projects,
  membersByProject = {},
  me,
  groupBy = 'status',
  showProject = true,
  selected,
  onSelect,
  onQuickStatus,
  onQuickPriority,
  onNewTask,
  onNewProject,
  hasMore = false,
  loadingMore = false,
  onLoadMore,
  highlightQuery = '',
  emptyFor
}) {
  const [page, setPage] = useState(0);
  const [collapsed, setCollapsed] = useState(() => new Set());

  const projectsById = useMemo(
    () => Object.fromEntries(projects.map((p) => [p.id, p])),
    [projects]
  );

  const memberLookup = useMemo(() => {
    const map = {};
    for (const [projId, list] of Object.entries(membersByProject)) {
      map[projId] = Object.fromEntries((list || []).map((m) => [m.id, m]));
    }
    return map;
  }, [membersByProject]);

  const canEditTask = (task) => {
    const proj = projectsById[task.projectId];
    return isLead(proj?.role) || task.assigneeId === me?.id || me?.role === 'ADMIN';
  };

  const toggleGroup = (key) => {
    setCollapsed((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const groups = useMemo(() => {
    if (groupBy === 'none') return [];
    const buckets = new Map();

    if (groupBy === 'status') {
      for (const s of STATUS_GROUP_ORDER) buckets.set(s.key, []);
      for (const t of tasks) {
        const key = t.status || (t.done ? 'DONE' : 'TODO');
        if (!buckets.has(key)) buckets.set(key, []);
        buckets.get(key).push(t);
      }
      return STATUS_GROUP_ORDER
        .map((s) => ({
          key: s.key,
          label: s.label,
          kind: 'status',
          items: buckets.get(s.key) || []
        }))
        .filter((g) => g.items.length > 0);
    }

    if (groupBy === 'priority') {
      for (const p of TASK_PRIORITIES) buckets.set(p.value, []);
      for (const t of tasks) {
        const key = t.priority || 'NONE';
        if (!buckets.has(key)) buckets.set(key, []);
        buckets.get(key).push(t);
      }
      return TASK_PRIORITIES
        .map((p) => ({
          key: p.value,
          label: p.label,
          kind: 'priority',
          priority: p.value,
          items: buckets.get(p.value) || []
        }))
        .filter((g) => g.items.length > 0);
    }

    if (groupBy === 'project') {
      for (const t of tasks) {
        const key = t.projectId || 'none';
        if (!buckets.has(key)) buckets.set(key, []);
        buckets.get(key).push(t);
      }
      return Array.from(buckets.entries()).map(([projId, items]) => {
        const proj = projectsById[projId];
        return {
          key: projId,
          label: proj ? proj.name : 'No project',
          kind: 'project',
          prefix: proj?.keyPrefix,
          roleCls: proj ? roleClass(proj) : '',
          items
        };
      });
    }

    return [];
  }, [tasks, groupBy, projectsById]);

  const totalPages = Math.max(1, Math.ceil(tasks.length / PAGE_SIZE));

  useEffect(() => {
    if (page >= totalPages) setPage(Math.max(0, totalPages - 1));
  }, [page, totalPages]);

  const pagedTasks = useMemo(() => {
    const start = page * PAGE_SIZE;
    return tasks.slice(start, start + PAGE_SIZE);
  }, [tasks, page]);

  if (tasks.length === 0) {
    return (
      <div className="list">
        <EmptyState
          title={emptyFor.title}
          body={emptyFor.body}
          hasProjects={projects.length > 0}
          onNewTask={onNewTask}
          onNewProject={onNewProject}
        />
      </div>
    );
  }

  const renderRow = (task) => {
    const memberAssignee = task.assigneeId ? memberLookup[task.projectId]?.[task.assigneeId] : null;
    const assignee = memberAssignee || (task.assigneeId && task.assigneeUsername
      ? { id: task.assigneeId, username: task.assigneeUsername }
      : null);
    return (
      <TaskRow
        key={task.id}
        task={task}
        project={projectsById[task.projectId]}
        showProject={showProject && groupBy !== 'project'}
        assignee={assignee}
        canEdit={canEditTask(task)}
        selected={!!selected && selected.id === task.id}
        onSelect={onSelect}
        onQuickStatus={onQuickStatus}
        onQuickPriority={onQuickPriority}
        highlightQuery={highlightQuery}
      />
    );
  };

  if (groupBy !== 'none') {
    return (
      <div className="list flat-list">
        {groups.map((group) => {
          const isCollapsed = collapsed.has(group.key);
          return (
            <section key={group.key} className="group-band">
              <div className="group-band-head">
                <button
                  type="button"
                  className="group-band-toggle"
                  aria-expanded={!isCollapsed}
                  onClick={() => toggleGroup(group.key)}
                >
                  <ChevronIcon rotated={!isCollapsed} size={10} />
                  {group.kind === 'status' && <StatusIcon status={group.key} size={14} />}
                  {group.kind === 'priority' && <PriorityIcon priority={group.priority} size={12} />}
                  {group.kind === 'project' && (
                    <ProjectCubeIcon size={13} className={`cube-role ${group.roleCls}`} />
                  )}
                  <span className="gb-label">{group.label}</span>
                  <span className="gb-count">{group.items.length}</span>
                </button>

                {group.kind === 'status' && onNewTask && (
                  <button
                    type="button"
                    className="gb-add"
                    title={`Add task to ${group.label}`}
                    aria-label={`Add task to ${group.label}`}
                    onClick={() => onNewTask(group.key)}
                  >
                    <PlusIcon size={13} />
                  </button>
                )}
              </div>

              {!isCollapsed && (
                <div className="group-band-rows">
                  {group.items.map(renderRow)}
                </div>
              )}
            </section>
          );
        })}

        {hasMore && onLoadMore && (
          <div className="list-load-more">
            <button
              type="button"
              className="btn-ghost-clean bordered"
              disabled={loadingMore}
              onClick={onLoadMore}
            >
              {loadingMore ? 'Loading…' : 'Load more tasks'}
            </button>
          </div>
        )}
      </div>
    );
  }

  return (
    <div className="list flat-list">
      {pagedTasks.map(renderRow)}

      {totalPages > 1 && (
        <div className="pager">
          <span className="mono">
            {page * PAGE_SIZE + 1}–{Math.min((page + 1) * PAGE_SIZE, tasks.length)} of {tasks.length}
          </span>
          <div style={{ display: 'flex', alignItems: 'center', gap: '8px' }}>
            <button
              type="button"
              className="btn-ghost-clean bordered"
              disabled={page === 0}
              onClick={() => setPage((p) => Math.max(0, p - 1))}
            >
              Prev
            </button>
            <button
              type="button"
              className="btn-ghost-clean bordered"
              disabled={page >= totalPages - 1}
              onClick={() => setPage((p) => Math.min(totalPages - 1, p + 1))}
            >
              Next
            </button>
          </div>
        </div>
      )}

      {hasMore && onLoadMore && (
        <div className="list-load-more">
          <button
            type="button"
            className="btn-ghost-clean bordered"
            disabled={loadingMore}
            onClick={onLoadMore}
          >
            {loadingMore ? 'Loading…' : 'Load more tasks'}
          </button>
        </div>
      )}
    </div>
  );
}

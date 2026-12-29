import { useState } from 'react';
import { roleClass, isLead } from '../../lib/roles.js';
import { isTaskClosed } from '../../lib/tasks.js';
import { fmtDate } from '../../lib/dates.js';
import ProjectActionsMenu from './ProjectActionsMenu.jsx';
import {
  ProjectCubeIcon,
  PriorityIcon,
  StatusIcon,
  UsersIcon,
  PlusIcon
} from '../Icon.jsx';

function priorityLabel(p) {
  if (!p) return '—';
  const s = p.toLowerCase();
  return s[0].toUpperCase() + s.slice(1);
}

export default function ProjectsView({
  projects,
  tasks,
  roleFilter,
  onOpenProject,
  onOpenMembers,
  onNewProject,
  onAddTask,
  onOpenOverview,
  onEditProject,
  onDeleteProject
}) {
  const [openMenuId, setOpenMenuId] = useState(null);

  const filtered = projects.filter((p) => {
    const lead = isLead(p.role);
    if (roleFilter === 'lead' && !lead) return false;
    if (roleFilter === 'member' && lead) return false;
    return true;
  });

  if (projects.length === 0) {
    return (
      <div className="list">
        <div className="empty">
          <h3>No projects yet</h3>
          <p>Create your first project to organize tasks and collaborate with your team.</p>
          <button type="button" className="btn-ghost-clean bordered" onClick={onNewProject}>
            <PlusIcon size={13} />
            <span>New project</span>
          </button>
        </div>
      </div>
    );
  }

  if (filtered.length === 0) {
    return (
      <div className="list">
        <div className="empty">
          <h3>No matching projects</h3>
          <p>Try a different filter or search query.</p>
        </div>
      </div>
    );
  }

  return (
    <div className="list flat-list">
      <div className="ptable" role="table" aria-label="Projects">
        <div className="ptable-head" role="row">
          <span role="columnheader" className="col-name">Name</span>
          <span role="columnheader" className="col-role">Role</span>
          <span role="columnheader" className="col-prio">Priority</span>
          <span role="columnheader" className="col-members">Members</span>
          <span role="columnheader" className="col-date">Target date</span>
          <span role="columnheader" className="col-count">Tasks</span>
          <span role="columnheader" className="col-status">Status</span>
          <span role="columnheader" className="col-actions"><span className="sr">Actions</span></span>
        </div>

        <div className="ptable-body" role="rowgroup">
          {filtered.map((project) => {
            const hasServerCounts = typeof project.totalTaskCount === 'number';
            const projectTasks = hasServerCounts ? [] : tasks.filter((t) => t.projectId === project.id);
            const total = hasServerCounts ? project.totalTaskCount : projectTasks.length;
            const done = hasServerCounts
              ? (project.doneTaskCount ?? 0)
              : projectTasks.filter((t) => isTaskClosed(t)).length;
            const pct = total > 0 ? Math.round((done / total) * 100) : 0;
            const rCls = roleClass(project);

            return (
              <div
                key={project.id}
                role="row"
                className={`ptable-row${openMenuId === project.id ? ' menu-open' : ''}`}
                onClick={() => onOpenProject(project.id)}
              >
                <div role="cell" className="col-name">
                  <ProjectCubeIcon size={15} className={`cube-role ${rCls}`} />
                  <span className="ptable-name">{project.name}</span>
                  {project.keyPrefix && (
                    <span className="task-key">{project.keyPrefix}</span>
                  )}
                </div>

                <div role="cell" className="col-role">
                  <span className={`role-text ${rCls}`}>
                    <i />
                    {isLead(project.role) ? 'Lead' : 'Member'}
                  </span>
                </div>

                <div role="cell" className="col-prio">
                  <PriorityIcon priority={project.priority || 'NONE'} size={12} />
                  <span>{priorityLabel(project.priority)}</span>
                </div>

                <div role="cell" className="col-members">
                  <button
                    type="button"
                    className="ptable-members-btn"
                    title="View project members"
                    onClick={(e) => {
                      e.stopPropagation();
                      onOpenMembers(project);
                    }}
                  >
                    <UsersIcon size={13} />
                    <span>{project.memberCount || 1}</span>
                  </button>
                </div>

                <div role="cell" className="col-date">
                  {project.dueDate ? fmtDate(project.dueDate) : '—'}
                </div>

                <div role="cell" className="col-count">
                  {total}
                </div>

                <div role="cell" className="col-status">
                  <StatusIcon status={project.status || 'IN_PROGRESS'} size={14} />
                  <span className="ptable-pct">{pct}%</span>
                  <span className="ptable-bar" aria-hidden="true">
                    <span style={{ width: `${pct}%` }} />
                  </span>
                </div>

                <div role="cell" className="col-actions" onClick={(e) => e.stopPropagation()}>
                  <ProjectActionsMenu
                    project={project}
                    align="right"
                    onAddTask={onAddTask}
                    onOpenMembers={onOpenMembers}
                    onOpenOverview={onOpenOverview}
                    onEditProject={onEditProject}
                    onDeleteProject={onDeleteProject}
                    onMenuOpenChange={(isOpen) => setOpenMenuId((prev) => (isOpen ? project.id : (prev === project.id ? null : prev)))}
                  />
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}

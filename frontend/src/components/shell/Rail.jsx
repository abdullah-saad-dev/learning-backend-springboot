import { useState } from 'react';
import { isTaskClosed } from '../../lib/tasks.js';
import {
  InboxIcon,
  UserCheckIcon,
  LayersIcon,
  ProjectCubeIcon,
  SearchIcon,
  ComposeIcon,
  ChevronDownIcon
} from '../Icon.jsx';
import ProjectGroup from './ProjectGroup.jsx';
import AccountMenu from './AccountMenu.jsx';

export default function Rail({
  me,
  projects,
  tasks,
  taskSummary,
  unreadCount = 0,
  view,
  onView,
  onOpenPalette,
  onNewTask,
  onNewProject,
  onAddTaskForProject,
  onOpenMembers,
  onOpenProjectOverview,
  onEditProject,
  onDeleteProject,
  onOpenProfile,
  onLogout
}) {
  const [workspaceOpen, setWorkspaceOpen] = useState(true);

  const led = projects.filter((p) => p.role === 'LEADER' || p.role === 'MANAGER');
  const joined = projects.filter((p) => p.role !== 'LEADER' && p.role !== 'MANAGER');

  const openMine = typeof taskSummary?.openMine === 'number'
    ? taskSummary.openMine
    : tasks.filter((t) => t.assigneeId === me.id && !isTaskClosed(t)).length;
  const openAll = typeof taskSummary?.openAll === 'number'
    ? taskSummary.openAll
    : tasks.filter((t) => !isTaskClosed(t)).length;
  const openCountFor = (p) => (typeof p.openTaskCount === 'number'
    ? p.openTaskCount
    : tasks.filter((t) => t.projectId === p.id && !isTaskClosed(t)).length);

  return (
    <nav className="rail" aria-label="Workspace navigation">
      {/* ── Top Switcher + Search / Compose ── */}
      <div className="rail-top">
        <AccountMenu me={me} onOpenProfile={onOpenProfile} onLogout={onLogout} />

        <div className="rail-top-actions">
          <button
            type="button"
            className="icon-btn"
            onClick={onOpenPalette}
            title="Search & commands (Ctrl+K)"
            aria-label="Search and commands"
          >
            <SearchIcon size={14} />
          </button>

          <button
            type="button"
            className="icon-btn compose-btn"
            onClick={onNewTask}
            title="New task"
            aria-label="New task"
          >
            <ComposeIcon size={14} />
          </button>
        </div>
      </div>

      {/* ── Scrollable Navigation ── */}
      <div className="rail-scroll">
        <div className="rail-section-list">
          <button
            type="button"
            className="rail-item"
            aria-current={view.type === 'inbox' ? 'true' : 'false'}
            onClick={() => onView({ type: 'inbox' })}
          >
            <InboxIcon />
            <span className="rail-item-label">Inbox</span>
            {unreadCount > 0 && <span className="rail-badge">{unreadCount > 99 ? '99+' : unreadCount}</span>}
          </button>

          <button
            type="button"
            className="rail-item"
            aria-current={view.type === 'mine' ? 'true' : 'false'}
            onClick={() => onView({ type: 'mine' })}
          >
            <UserCheckIcon />
            <span className="rail-item-label">My tasks</span>
            {openMine > 0 && <span className="rail-count">{openMine}</span>}
          </button>

          <button
            type="button"
            className="rail-item"
            aria-current={view.type === 'all' ? 'true' : 'false'}
            onClick={() => onView({ type: 'all' })}
          >
            <LayersIcon />
            <span className="rail-item-label">All tasks</span>
            {openAll > 0 && <span className="rail-count">{openAll}</span>}
          </button>
        </div>

        <div className="rail-group">
          <div className="rail-group-head">
            <button
              type="button"
              className="rail-group-toggle"
              aria-expanded={workspaceOpen}
              onClick={() => setWorkspaceOpen((v) => !v)}
            >
              <span>Workspace</span>
              <span className={`rail-caret${workspaceOpen ? '' : ' closed'}`}>
                <ChevronDownIcon size={10} />
              </span>
            </button>
          </div>

          {workspaceOpen && (
            <div className="rail-group-list">
              <button
                type="button"
                className="rail-item"
                aria-current={view.type === 'projects' ? 'true' : 'false'}
                onClick={() => onView({ type: 'projects' })}
              >
                <ProjectCubeIcon size={14} />
                <span className="rail-item-label">Projects</span>
                {projects.length > 0 && <span className="rail-count">{projects.length}</span>}
              </button>
            </div>
          )}
        </div>

        <ProjectGroup
          label="You lead"
          projects={led}
          view={view}
          openCountFor={openCountFor}
          onView={onView}
          onNewProject={onNewProject}
          onAddTask={onAddTaskForProject}
          onOpenMembers={onOpenMembers}
          onOpenOverview={onOpenProjectOverview}
          onEditProject={onEditProject}
          onDeleteProject={onDeleteProject}
        />

        <ProjectGroup
          label="You are in"
          projects={joined}
          view={view}
          openCountFor={openCountFor}
          onView={onView}
          onAddTask={onAddTaskForProject}
          onOpenMembers={onOpenMembers}
          onOpenOverview={onOpenProjectOverview}
          onEditProject={onEditProject}
          onDeleteProject={onDeleteProject}
        />
      </div>
    </nav>
  );
}

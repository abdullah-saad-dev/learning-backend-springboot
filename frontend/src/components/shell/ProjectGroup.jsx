import { useState } from 'react';
import { roleClass, isSolo } from '../../lib/roles.js';
import { ProjectCubeIcon, ChevronDownIcon, PlusIcon } from '../Icon.jsx';
import ProjectActionsMenu from '../projects/ProjectActionsMenu.jsx';

export default function ProjectGroup({
  label,
  projects,
  view,
  openCountFor,
  onView,
  onNewProject,
  onAddTask,
  onOpenMembers,
  onOpenOverview,
  onEditProject,
  onDeleteProject
}) {
  const [open, setOpen] = useState(true);
  const [openMenuId, setOpenMenuId] = useState(null);

  if (projects.length === 0) return null;

  return (
    <div className="rail-group">
      <div className="rail-group-head">
        <button
          type="button"
          className="rail-group-toggle"
          aria-expanded={open}
          onClick={() => setOpen((v) => !v)}
        >
          <span>{label}</span>
          <span className={`rail-caret${open ? '' : ' closed'}`}>
            <ChevronDownIcon size={10} />
          </span>
        </button>

        {onNewProject && (
          <button
            type="button"
            className="rail-group-add"
            title="Create project"
            aria-label="Create project"
            onClick={onNewProject}
          >
            <PlusIcon size={12} />
          </button>
        )}
      </div>

      {open && (
        <div className="rail-group-list">
          {projects.map((p) => {
            const active = view.type === 'project' && view.id === p.id;
            const rCls = roleClass(p);
            const count = openCountFor(p);
            return (
              <div
                key={p.id}
                className={`rail-item-wrap${active ? ' active' : ''}${openMenuId === p.id ? ' menu-open' : ''}`}
              >
                <button
                  type="button"
                  className="rail-item"
                  aria-current={active ? 'true' : 'false'}
                  onClick={() => onView({ type: 'project', id: p.id })}
                >
                  <ProjectCubeIcon size={14} className={`cube-role ${rCls}`} />
                  <span className="rail-item-label">{p.name}</span>
                  <span className="rail-count">
                    {isSolo(p) ? 'solo' : (count > 0 ? count : '')}
                  </span>
                </button>

                <div className="rail-item-actions">
                  <ProjectActionsMenu
                    project={p}
                    align="left"
                    onAddTask={onAddTask}
                    onOpenMembers={onOpenMembers}
                    onOpenOverview={onOpenOverview}
                    onEditProject={onEditProject}
                    onDeleteProject={onDeleteProject}
                    onMenuOpenChange={(isOpen) => setOpenMenuId((prev) => (isOpen ? p.id : (prev === p.id ? null : prev)))}
                  />
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

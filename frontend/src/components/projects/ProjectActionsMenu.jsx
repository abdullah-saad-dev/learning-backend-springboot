import Popover from '../ui/Popover.jsx';
import {
  PlusIcon,
  MoreHorizontalIcon,
  UsersIcon,
  ProjectCubeIcon,
  SlidersIcon,
  TrashIcon
} from '../Icon.jsx';
import { isLead } from '../../lib/roles.js';

/**
 * Compact hover actions shared between the sidebar project rows and the
 * Projects table: a 1-click '+' (Add task) button plus a portaled '...' menu.
 */
export default function ProjectActionsMenu({
  project,
  onAddTask,
  onOpenMembers,
  onOpenOverview,
  onEditProject,
  onDeleteProject,
  onMenuOpenChange,
  align = 'left'
}) {
  const canManage = isLead(project?.role);

  return (
    <div className="proj-hover-actions" onClick={(e) => e.stopPropagation()}>
      <button
        type="button"
        className="proj-action-btn"
        title="Add task"
        aria-label={`Add task to ${project.name}`}
        onClick={() => onAddTask?.(project)}
      >
        <PlusIcon size={12} />
      </button>

      <Popover
        align={align}
        width={196}
        ariaLabel={`Actions for ${project.name}`}
        onOpenChange={onMenuOpenChange}
        trigger={(open) => (
          <span
            className={`proj-action-btn${open ? ' active' : ''}`}
            title="Project options"
          >
            <MoreHorizontalIcon size={13} />
          </span>
        )}
      >
        {(close) => (
          <div className="pop-sections">
            <div className="pop-head" title={project.name}>
              <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                {project.name}
              </span>
            </div>
            <div className="pop-sec">
              <button
                type="button"
                className="pop-row"
                onClick={() => { close(); onAddTask?.(project); }}
              >
                <span className="pop-row-left">
                  <PlusIcon size={13} />
                  <span>Add task</span>
                </span>
              </button>

              <button
                type="button"
                className="pop-row"
                onClick={() => { close(); onOpenMembers?.(project); }}
              >
                <span className="pop-row-left">
                  <UsersIcon size={13} />
                  <span>{canManage ? 'Add / manage members' : 'View members'}</span>
                </span>
              </button>

              <button
                type="button"
                className="pop-row"
                onClick={() => { close(); onOpenOverview?.(project); }}
              >
                <span className="pop-row-left">
                  <ProjectCubeIcon size={13} />
                  <span>Open overview</span>
                </span>
              </button>

              {canManage && (
                <>
                  <button
                    type="button"
                    className="pop-row"
                    onClick={() => { close(); onEditProject?.(project); }}
                  >
                    <span className="pop-row-left">
                      <SlidersIcon size={13} />
                      <span>Edit project</span>
                    </span>
                  </button>

                  <hr className="pop-div" />

                  <button
                    type="button"
                    className="pop-row danger"
                    onClick={() => { close(); onDeleteProject?.(project); }}
                  >
                    <span className="pop-row-left">
                      <TrashIcon size={13} />
                      <span>Delete project</span>
                    </span>
                  </button>
                </>
              )}
            </div>
          </div>
        )}
      </Popover>
    </div>
  );
}

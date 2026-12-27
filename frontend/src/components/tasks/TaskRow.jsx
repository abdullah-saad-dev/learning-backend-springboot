import {
  StatusIcon,
  PriorityIcon,
  ProjectCubeIcon,
  UserCircleIcon
} from '../Icon.jsx';
import QuickMenu from '../ui/QuickMenu.jsx';
import { fmtDate, dueLabel, isOverdue } from '../../lib/dates.js';
import { roleClass, initials } from '../../lib/roles.js';
import {
  TASK_STATUSES,
  TASK_PRIORITIES,
  statusMeta,
  priorityMeta
} from '../../lib/tasks.js';
import { renderHighlightedText } from '../../lib/highlight.jsx';

const STATUS_MENU_ITEMS = (current) =>
  TASK_STATUSES.map((s) => ({
    value: s.value,
    label: s.label,
    icon: <StatusIcon status={s.value} size={14} />,
    active: s.value === current
  }));

const PRIORITY_MENU_ITEMS = (current) =>
  TASK_PRIORITIES.map((p) => ({
    value: p.value,
    label: p.label,
    icon: <PriorityIcon priority={p.value} size={12} />,
    active: p.value === current
  }));

export default function TaskRow({
  task,
  project,
  showProject = true,
  assignee,
  canEdit = false,
  selected,
  onSelect,
  onQuickStatus,
  onQuickPriority,
  highlightQuery = ''
}) {
  const over = isOverdue(task);
  const currentStatus = task.status || (task.done ? 'DONE' : 'TODO');
  const currentPriority = task.priority || 'NONE';
  const st = statusMeta(currentStatus);
  const pr = priorityMeta(currentPriority);
  const closed = st.value === 'DONE' || st.value === 'CANCELLED';

  const dateText = task.dueDate ? dueLabel(task.dueDate) : fmtDate(task.createdAt);
  const dateTitle = task.dueDate ? `Due ${fmtDate(task.dueDate)}` : `Created ${fmtDate(task.createdAt)}`;

  return (
    <div
      className="trow"
      data-done={String(closed)}
      aria-current={selected ? 'true' : 'false'}
      onClick={() => onSelect(task)}
    >
      {/* 1. Priority icon */}
      <span className="trow-slot">
        {canEdit && onQuickPriority ? (
          <QuickMenu
            header="Set priority"
            ariaLabel={`Change priority for ${task.title}`}
            items={PRIORITY_MENU_ITEMS(currentPriority)}
            onSelect={(val) => onQuickPriority(task, val)}
            trigger={(
              <span className="slot-btn" title={`Priority: ${pr.label}`}>
                <PriorityIcon priority={pr.value} size={12} />
              </span>
            )}
          />
        ) : (
          <span className="slot-static" title={`Priority: ${pr.label}`}>
            <PriorityIcon priority={pr.value} size={12} />
          </span>
        )}
      </span>

      {/* 2. Monospace task key */}
      <span className="task-key">
        {task.taskKey ? renderHighlightedText(task.taskKey, highlightQuery) : '—'}
      </span>

      {/* 3. Status ring */}
      <span className="trow-slot">
        {canEdit && onQuickStatus ? (
          <QuickMenu
            header="Set status"
            ariaLabel={`Change status for ${task.title}`}
            items={STATUS_MENU_ITEMS(currentStatus)}
            onSelect={(val) => onQuickStatus(task, val)}
            trigger={(
              <span className="slot-btn" title={`Status: ${st.label}`}>
                <StatusIcon status={currentStatus} size={14} />
              </span>
            )}
          />
        ) : (
          <span className="slot-static" title={`Status: ${st.label}`}>
            <StatusIcon status={currentStatus} size={14} />
          </span>
        )}
      </span>

      {/* 4. Single-line title */}
      <span className="ttitle">{renderHighlightedText(task.title, highlightQuery)}</span>

      {/* 5. Quiet right-aligned metadata */}
      <div className="trow-meta">
        {showProject && project && (
          <span className="tproject" title={project.name}>
            <ProjectCubeIcon size={12} className={`cube-role ${roleClass(project)}`} />
            <span>{project.name}</span>
          </span>
        )}

        <span
          className="tassignee"
          title={assignee ? `Assigned to ${assignee.username}` : 'Unassigned'}
        >
          {assignee ? (
            <span className="tavatar">{initials(assignee.username)}</span>
          ) : (
            <UserCircleIcon size={15} />
          )}
        </span>

        <span className={`tdate${over ? ' over' : ''}`} title={dateTitle}>
          {dateText}
        </span>
      </div>
    </div>
  );
}

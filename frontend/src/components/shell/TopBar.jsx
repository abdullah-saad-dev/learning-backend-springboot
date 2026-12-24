import { roleClass, isLead } from '../../lib/roles.js';
import { TASK_STATUSES, TASK_PRIORITIES } from '../../lib/tasks.js';
import Popover from '../ui/Popover.jsx';
import {
  InboxIcon,
  CheckDoubleIcon,
  UserCheckIcon,
  LayersIcon,
  ProjectCubeIcon,
  SearchIcon,
  PlusIcon,
  FilterIcon,
  SlidersIcon,
  PanelRightIcon,
  CloseIcon,
  StatusIcon,
  PriorityIcon,
  CheckIcon
} from '../Icon.jsx';

const TASK_SCOPES = [
  ['open', 'Active'],
  ['backlog', 'Backlog'],
  ['all', 'All tasks'],
  ['done', 'Closed']
];

const PROJECT_SCOPES = [
  ['all', 'All projects'],
  ['lead', 'Leading'],
  ['member', 'Member']
];

const PROJECT_TABS = [
  ['overview', 'Overview'],
  ['activity', 'Activity'],
  ['tasks', 'Tasks']
];

const INBOX_SCOPES = [
  ['all', 'All'],
  ['unread', 'Unread']
];

export default function TopBar({
  view,
  heading,
  isProjectsView,
  isInboxView = false,
  inboxFilter = 'all',
  onInboxFilter,
  unreadCount = 0,
  onMarkAllRead,
  project,
  projectTab = 'tasks',
  onProjectTab,
  projectTaskCount = 0,
  showProjectSidebar = true,
  onToggleProjectSidebar,
  query,
  onQuery,
  filter,
  onFilter,
  statusFilter,
  onStatusFilter,
  priorityFilter,
  onPriorityFilter,
  groupBy,
  onGroupBy,
  sortBy,
  onSortBy,
  projectRoleFilter,
  onProjectRoleFilter,
  onResetFilters,
  onNavigateProjects,
  onNewTask,
  onNewProject
}) {
  const showTaskControls = !isProjectsView && !isInboxView && (!project || projectTab === 'tasks');
  const activeFilterCount = (statusFilter !== 'all' ? 1 : 0) + (priorityFilter !== 'all' ? 1 : 0);
  const rCls = project ? roleClass(project) : '';

  return (
    <header className="canvas-header">
      {/* ── Row 1: Breadcrumb Bar (44px) ── */}
      <div className="canvas-bar">
        <div className="crumbs">
          {isInboxView && (
            <>
              <InboxIcon />
              <span className="crumb-current">Inbox</span>
            </>
          )}

          {isProjectsView && (
            <>
              <ProjectCubeIcon size={14} className="crumb-icon" />
              <span className="crumb-current">Projects</span>
            </>
          )}

          {view.type === 'mine' && (
            <>
              <UserCheckIcon />
              <span className="crumb-current">My tasks</span>
            </>
          )}

          {view.type === 'all' && (
            <>
              <LayersIcon />
              <span className="crumb-current">All tasks</span>
            </>
          )}

          {project && (
            <>
              <button
                type="button"
                className="crumb-link"
                onClick={onNavigateProjects}
              >
                Projects
              </button>
              <span className="crumb-sep" aria-hidden="true">›</span>
              <ProjectCubeIcon size={14} className={`cube-role ${rCls}`} />
              <span className="crumb-current">{heading}</span>
              {project.keyPrefix && (
                <span className="crumb-key">{project.keyPrefix}</span>
              )}
              <span className={`crumb-role ${rCls}`}>
                {isLead(project.role) ? 'Lead' : 'Member'}
              </span>
            </>
          )}
        </div>

        <div className="canvas-bar-actions">
          {isInboxView ? (
            unreadCount > 0 && onMarkAllRead && (
              <button type="button" className="btn-ghost-clean" onClick={onMarkAllRead}>
                <CheckDoubleIcon size={13} />
                <span>Mark all read</span>
              </button>
            )
          ) : isProjectsView ? (
            onNewProject && (
              <button type="button" className="btn-ghost-clean" onClick={onNewProject}>
                <PlusIcon size={13} />
                <span>New project</span>
              </button>
            )
          ) : (
            onNewTask && (
              <button type="button" className="btn-ghost-clean" onClick={onNewTask}>
                <PlusIcon size={13} />
                <span>New task</span>
              </button>
            )
          )}

          {project && projectTab === 'overview' && onToggleProjectSidebar && (
            <button
              type="button"
              className={`icon-btn${showProjectSidebar ? ' active' : ''}`}
              onClick={onToggleProjectSidebar}
              title={showProjectSidebar ? 'Hide properties sidebar' : 'Show properties sidebar'}
              aria-label="Toggle properties sidebar"
            >
              <PanelRightIcon size={14} />
            </button>
          )}
        </div>
      </div>

      {/* ── Row 2: Pill Tabs & Controls (40px) ── */}
      <div className="canvas-subbar">
        <div className="pill-tabs" role="tablist">
          {isInboxView && INBOX_SCOPES.map(([key, label]) => (
            <button
              key={key}
              type="button"
              role="tab"
              aria-selected={inboxFilter === key ? 'true' : 'false'}
              className={`pill-tab${inboxFilter === key ? ' active' : ''}`}
              onClick={() => onInboxFilter?.(key)}
            >
              <span>{label}</span>
              {key === 'unread' && unreadCount > 0 && (
                <span className="pill-tab-count">{unreadCount}</span>
              )}
            </button>
          ))}

          {isProjectsView && PROJECT_SCOPES.map(([key, label]) => (
            <button
              key={key}
              type="button"
              role="tab"
              aria-selected={projectRoleFilter === key ? 'true' : 'false'}
              className={`pill-tab${projectRoleFilter === key ? ' active' : ''}`}
              onClick={() => onProjectRoleFilter(key)}
            >
              {label}
            </button>
          ))}

          {!isProjectsView && !isInboxView && !project && TASK_SCOPES.map(([key, label]) => (
            <button
              key={key}
              type="button"
              role="tab"
              aria-selected={filter === key ? 'true' : 'false'}
              className={`pill-tab${filter === key ? ' active' : ''}`}
              onClick={() => onFilter(key)}
            >
              {label}
            </button>
          ))}

          {project && (
            <>
              {PROJECT_TABS.map(([key, label]) => (
                <button
                  key={key}
                  type="button"
                  role="tab"
                  aria-selected={projectTab === key ? 'true' : 'false'}
                  className={`pill-tab${projectTab === key ? ' active' : ''}`}
                  onClick={() => onProjectTab(key)}
                >
                  <span>{label}</span>
                  {key === 'tasks' && projectTaskCount > 0 && (
                    <span className="pill-tab-count">{projectTaskCount}</span>
                  )}
                </button>
              ))}

              {projectTab === 'tasks' && (
                <>
                  <span className="pill-sep" aria-hidden="true" />
                  {TASK_SCOPES.map(([key, label]) => (
                    <button
                      key={key}
                      type="button"
                      className={`pill-tab subtle${filter === key ? ' active' : ''}`}
                      onClick={() => onFilter(key)}
                    >
                      {label}
                    </button>
                  ))}
                </>
              )}
            </>
          )}
        </div>

        <div className="subbar-right">
          {(isProjectsView || showTaskControls) && (
            <div className="inline-search">
              <SearchIcon size={13} />
              <input
                value={query}
                placeholder={isProjectsView ? 'Filter projects…' : 'Search…'}
                onChange={(e) => onQuery(e.target.value)}
                aria-label={isProjectsView ? 'Search projects' : 'Search tasks'}
              />
              {query && (
                <button
                  type="button"
                  className="inline-search-clear"
                  aria-label="Clear search"
                  onClick={() => onQuery('')}
                >
                  <CloseIcon size={11} />
                </button>
              )}
            </div>
          )}

          {showTaskControls && (
            <>
              <Popover
                ariaLabel="Filter tasks"
                width={236}
                trigger={(
                  <span className={`icon-btn bordered${activeFilterCount > 0 ? ' active' : ''}`} title="Filter">
                    <FilterIcon size={14} />
                    {activeFilterCount > 0 && <span className="active-dot" aria-hidden="true" />}
                  </span>
                )}
              >
                {(close) => (
                  <div className="pop-sections">
                    <div className="pop-sec">
                      <div className="pop-head">
                        <span>Status</span>
                        {statusFilter !== 'all' && (
                          <button type="button" className="pop-reset" onClick={() => onStatusFilter('all')}>
                            Clear
                          </button>
                        )}
                      </div>
                      <button
                        type="button"
                        className={`pop-row${statusFilter === 'all' ? ' active' : ''}`}
                        onClick={() => onStatusFilter('all')}
                      >
                        <span>All statuses</span>
                        {statusFilter === 'all' && <CheckIcon color="var(--txt)" />}
                      </button>
                      {TASK_STATUSES.map((s) => (
                        <button
                          key={s.value}
                          type="button"
                          className={`pop-row${statusFilter === s.value ? ' active' : ''}`}
                          onClick={() => onStatusFilter(s.value)}
                        >
                          <span className="pop-row-left">
                            <StatusIcon status={s.value} size={13} />
                            <span>{s.label}</span>
                          </span>
                          {statusFilter === s.value && <CheckIcon color="var(--txt)" />}
                        </button>
                      ))}
                    </div>

                    <hr className="pop-div" />

                    <div className="pop-sec">
                      <div className="pop-head">
                        <span>Priority</span>
                        {priorityFilter !== 'all' && (
                          <button type="button" className="pop-reset" onClick={() => onPriorityFilter('all')}>
                            Clear
                          </button>
                        )}
                      </div>
                      <button
                        type="button"
                        className={`pop-row${priorityFilter === 'all' ? ' active' : ''}`}
                        onClick={() => onPriorityFilter('all')}
                      >
                        <span>All priorities</span>
                        {priorityFilter === 'all' && <CheckIcon color="var(--txt)" />}
                      </button>
                      {TASK_PRIORITIES.map((p) => (
                        <button
                          key={p.value}
                          type="button"
                          className={`pop-row${priorityFilter === p.value ? ' active' : ''}`}
                          onClick={() => onPriorityFilter(p.value)}
                        >
                          <span className="pop-row-left">
                            <PriorityIcon priority={p.value} size={12} />
                            <span>{p.label}</span>
                          </span>
                          {priorityFilter === p.value && <CheckIcon color="var(--txt)" />}
                        </button>
                      ))}
                    </div>

                    {(activeFilterCount > 0 || query) && (
                      <>
                        <hr className="pop-div" />
                        <div className="pop-sec" style={{ paddingTop: '4px' }}>
                          <button
                            type="button"
                            className="pop-row danger"
                            onClick={() => { onResetFilters?.(); close(); }}
                          >
                            <span>Reset all filters</span>
                          </button>
                        </div>
                      </>
                    )}
                  </div>
                )}
              </Popover>

              <Popover
                ariaLabel="Display options"
                width={220}
                trigger={(
                  <span className="icon-btn bordered" title="Display">
                    <SlidersIcon size={14} />
                  </span>
                )}
              >
                <div className="pop-sections">
                  <div className="pop-sec">
                    <div className="pop-head"><span>Grouping</span></div>
                    {[
                      ['status', 'Status'],
                      ['priority', 'Priority'],
                      ...(!project ? [['project', 'Project']] : []),
                      ['none', 'No grouping']
                    ].map(([val, label]) => (
                      <button
                        key={val}
                        type="button"
                        className={`pop-row${groupBy === val ? ' active' : ''}`}
                        onClick={() => onGroupBy(val)}
                      >
                        <span>{label}</span>
                        {groupBy === val && <CheckIcon color="var(--txt)" />}
                      </button>
                    ))}
                  </div>

                  <hr className="pop-div" />

                  <div className="pop-sec">
                    <div className="pop-head"><span>Ordering</span></div>
                    {[
                      ['priority', 'Priority'],
                      ['dueDate', 'Due date'],
                      ['newest', 'Newest']
                    ].map(([val, label]) => (
                      <button
                        key={val}
                        type="button"
                        className={`pop-row${sortBy === val ? ' active' : ''}`}
                        onClick={() => onSortBy(val)}
                      >
                        <span>{label}</span>
                        {sortBy === val && <CheckIcon color="var(--txt)" />}
                      </button>
                    ))}
                  </div>
                </div>
              </Popover>
            </>
          )}
        </div>
      </div>
    </header>
  );
}

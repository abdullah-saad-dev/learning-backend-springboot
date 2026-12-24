import { useState, useEffect } from 'react';
import {
  AtSignIcon,
  CommentIcon,
  UserCheckIcon,
  ProjectCubeIcon,
  ArchiveIcon,
  MailOpenIcon,
  CheckIcon
} from '../Icon.jsx';
import { fmtDateTime, fmtRelativeTime } from '../../lib/dates.js';

function TypeIcon({ type }) {
  switch (type) {
    case 'TASK_MENTIONED': return <AtSignIcon size={13} />;
    case 'TASK_COMMENTED': return <CommentIcon size={13} />;
    case 'TASK_ASSIGNED': return <UserCheckIcon />;
    case 'PROJECT_MANAGER_PROMOTED': return <ProjectCubeIcon size={13} />;
    default: return <CommentIcon size={13} />;
  }
}

export default function InboxView({
  notifications,
  filter = 'all',
  hasMore = false,
  loadingMore = false,
  onLoadMore,
  onOpen,
  onToggleRead,
  onArchive
}) {
  const [now, setNow] = useState(() => Date.now());
  const visible = filter === 'unread'
    ? notifications.filter((n) => !n.read)
    : notifications;

  const hasRecent = visible.some((item) => {
    if (!item?.createdAt) return false;
    const ms = new Date(item.createdAt).getTime();
    return !Number.isNaN(ms) && (now - ms) < 60_000;
  });
  useEffect(() => {
    if (visible.length === 0) return;
    const intervalMs = hasRecent ? 5000 : 30_000;
    const timer = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [hasRecent, visible.length]);

  if (visible.length === 0) {
    return (
      <div className="list">
        <div className="empty">
          <h3>{filter === 'unread' ? 'All caught up' : 'Inbox is empty'}</h3>
          <p>
            {filter === 'unread'
              ? 'No unread mentions, comments, or assignments right now.'
              : 'Mentions, task assignments, and comments will appear here in real time.'}
          </p>
        </div>
      </div>
    );
  }

  return (
    <div className="list flat-list">
      {visible.map((item) => (
        <div
          key={item.id}
          className={`inbox-row${item.read ? ' read' : ' unread'}`}
          onClick={() => onOpen(item)}
        >
          <span className="unread-dot-slot" aria-hidden="true">
            {!item.read && <i className="unread-dot" />}
          </span>

          <span className={`inbox-type ${item.type.toLowerCase()}`}>
            <TypeIcon type={item.type} />
          </span>

          <div className="inbox-content">
            <div className="inbox-head">
              <span className="inbox-title">
                {item.actorUsername && <b>{item.actorUsername}</b>}
                {item.actorUsername ? ' · ' : ''}
                {item.title}
              </span>
              <span className="inbox-time" title={fmtDateTime(item.createdAt)}>
                {fmtRelativeTime(item.createdAt, now)}
              </span>
            </div>
            {item.body && <div className="inbox-body">{item.body}</div>}
          </div>

          <div className="inbox-actions" onClick={(e) => e.stopPropagation()}>
            <button
              type="button"
              className="icon-btn"
              title={item.read ? 'Mark as unread' : 'Mark as read'}
              aria-label={item.read ? 'Mark as unread' : 'Mark as read'}
              onClick={() => onToggleRead(item)}
            >
              {item.read ? <MailOpenIcon size={13} /> : <CheckIcon />}
            </button>
            <button
              type="button"
              className="icon-btn"
              title="Archive"
              aria-label="Archive notification"
              onClick={() => onArchive(item)}
            >
              <ArchiveIcon size={13} />
            </button>
          </div>
        </div>
      ))}

      {hasMore && onLoadMore && (
        <div className="list-load-more">
          <button
            type="button"
            className="btn-ghost-clean bordered"
            disabled={loadingMore}
            onClick={onLoadMore}
          >
            {loadingMore ? 'Loading…' : 'Load older notifications'}
          </button>
        </div>
      )}
    </div>
  );
}

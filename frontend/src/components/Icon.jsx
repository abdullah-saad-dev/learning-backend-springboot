export function CheckIcon({ color = 'currentColor' }) {
  return (
    <svg width="11" height="11" viewBox="0 0 12 12" fill="none" aria-hidden="true">
      <path d="M2.5 6.2l2.3 2.3L9.5 3.8" stroke={color} strokeWidth="1.9"
            strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function LockIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 14 14" fill="none" aria-hidden="true">
      <rect x="3" y="6.2" width="8" height="6" rx="1.4" stroke="currentColor" strokeWidth="1.25" />
      <path d="M5 6.2V4.6a2 2 0 014 0v1.6" stroke="currentColor" strokeWidth="1.25" />
    </svg>
  );
}

export function InboxIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path
        d="M2 9.5h3l1 2h4l1-2h3M2 9.5L3.6 3.4A1 1 0 014.57 2.7h6.86a1 1 0 01.97.7L14 9.5v3a1 1 0 01-1 1H3a1 1 0 01-1-1v-3z"
        stroke="currentColor" strokeWidth="1.25" strokeLinejoin="round" />
    </svg>
  );
}

export function UserCheckIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="6.2" cy="5.2" r="2.5" stroke="currentColor" strokeWidth="1.25" />
      <path d="M2 13c0-2.1 1.9-3.6 4.2-3.6 1 0 1.9.3 2.6.8" stroke="currentColor" strokeWidth="1.25" strokeLinecap="round" />
      <path d="M9.7 11.4l1.5 1.5 3-3" stroke="currentColor" strokeWidth="1.35" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function LayersIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="2.2" y="2.8" width="11.6" height="10.4" rx="2" stroke="currentColor" strokeWidth="1.25" />
      <circle cx="8" cy="8" r="2.2" stroke="currentColor" strokeWidth="1.25" />
    </svg>
  );
}

export function GridIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="2.2" y="2.2" width="4.8" height="4.8" rx="1" stroke="currentColor" strokeWidth="1.25" />
      <rect x="9" y="2.2" width="4.8" height="4.8" rx="1" stroke="currentColor" strokeWidth="1.25" />
      <rect x="2.2" y="9" width="4.8" height="4.8" rx="1" stroke="currentColor" strokeWidth="1.25" />
      <rect x="9" y="9" width="4.8" height="4.8" rx="1" stroke="currentColor" strokeWidth="1.25" />
    </svg>
  );
}

export function ProjectCubeIcon({ size = 14, className = '' }) {
  return (
    <svg className={className} width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M8 1.9L13.4 5v6L8 14.1 2.6 11V5L8 1.9z" stroke="currentColor" strokeWidth="1.3" strokeLinejoin="round" />
      <path d="M2.6 5L8 8.1 13.4 5M8 8.1v6" stroke="currentColor" strokeWidth="1.2" strokeLinejoin="round" />
    </svg>
  );
}

export function ComposeIcon({ size = 14 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M11.6 2.4l2 2L6.8 11.2 4 12l.8-2.8 6.8-6.8z" stroke="currentColor" strokeWidth="1.25" strokeLinejoin="round" />
      <path d="M7.5 2.5H4.2A1.7 1.7 0 002.5 4.2v7.6a1.7 1.7 0 001.7 1.7h7.6a1.7 1.7 0 001.7-1.7V8.5" stroke="currentColor" strokeWidth="1.25" strokeLinecap="round" />
    </svg>
  );
}

export function SearchIcon({ size = 14 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="7.1" cy="7.1" r="4.6" stroke="currentColor" strokeWidth="1.35" />
      <path d="M10.7 10.7L13.8 13.8" stroke="currentColor" strokeWidth="1.35" strokeLinecap="round" />
    </svg>
  );
}

export function PlusIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M8 3v10M3 8h10" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" />
    </svg>
  );
}

export function FilterIcon({ size = 14 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M2.5 4.5h11M4.5 8h7M6.5 11.5h3" stroke="currentColor" strokeWidth="1.35" strokeLinecap="round" />
    </svg>
  );
}

export function SlidersIcon({ size = 14 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M2.5 4h6.8M12.3 4h1.2M2.5 8h2M7.5 8h6M2.5 12h6M11.5 12h2" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />
      <circle cx="10.8" cy="4" r="1.4" stroke="currentColor" strokeWidth="1.25" />
      <circle cx="6" cy="8" r="1.4" stroke="currentColor" strokeWidth="1.25" />
      <circle cx="10" cy="12" r="1.4" stroke="currentColor" strokeWidth="1.25" />
    </svg>
  );
}

export function PanelRightIcon({ size = 14 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="2" y="2.5" width="12" height="11" rx="2" stroke="currentColor" strokeWidth="1.25" />
      <path d="M9.8 2.5v11" stroke="currentColor" strokeWidth="1.25" />
    </svg>
  );
}

export function UsersIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="6" cy="5.5" r="2.2" stroke="currentColor" strokeWidth="1.25" />
      <path d="M1.8 12.8c0-2 1.8-3.4 4.2-3.4s4.2 1.4 4.2 3.4" stroke="currentColor" strokeWidth="1.25" strokeLinecap="round" />
      <circle cx="11.2" cy="5.8" r="1.6" stroke="currentColor" strokeWidth="1.2" />
      <path d="M11.4 9.5c1.6.2 2.9 1.2 2.9 2.9" stroke="currentColor" strokeWidth="1.2" strokeLinecap="round" />
    </svg>
  );
}

export function UserCircleIcon({ size = 15 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="8" cy="8" r="6" stroke="currentColor" strokeWidth="1.15" strokeDasharray="2 1.9" />
      <circle cx="8" cy="6.4" r="1.8" stroke="currentColor" strokeWidth="1.15" />
      <path d="M4.8 12c.6-1.4 1.8-2.2 3.2-2.2s2.6.8 3.2 2.2" stroke="currentColor" strokeWidth="1.15" strokeLinecap="round" />
    </svg>
  );
}

export function CalendarIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="2.2" y="3.2" width="11.6" height="10.6" rx="1.8" stroke="currentColor" strokeWidth="1.2" />
      <path d="M2.2 6.5h11.6M5.4 1.8v2.4M10.6 1.8v2.4" stroke="currentColor" strokeWidth="1.2" strokeLinecap="round" />
    </svg>
  );
}

export function TrashIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M2.8 4.4h10.4M6 4.4V3a1 1 0 011-1h2a1 1 0 011 1v1.4M4.2 4.4l.6 8.4a1.2 1.2 0 001.2 1.1h4a1.2 1.2 0 001.2-1.1l.6-8.4" stroke="currentColor" strokeWidth="1.2" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function ActivityIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M1.8 8h2.6l1.7-4.5 2.7 9 1.9-4.5h3.5" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function CommentIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M2.5 3.8A1.5 1.5 0 014 2.3h8a1.5 1.5 0 011.5 1.5v5.9a1.5 1.5 0 01-1.5 1.5H7l-3.3 2.5v-2.5H4a1.5 1.5 0 01-1.5-1.5V3.8z"
            stroke="currentColor" strokeWidth="1.25" strokeLinejoin="round" />
    </svg>
  );
}

export function AtSignIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="8" cy="8" r="2.6" stroke="currentColor" strokeWidth="1.25" />
      <path d="M10.6 6.2v2.7a1.7 1.7 0 003.4 0V8a6 6 0 10-2.6 4.9" stroke="currentColor" strokeWidth="1.25" strokeLinecap="round" />
    </svg>
  );
}

export function ArchiveIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="2" y="2.5" width="12" height="3" rx="1" stroke="currentColor" strokeWidth="1.2" />
      <path d="M3.2 5.5v6.8a1.2 1.2 0 001.2 1.2h7.2a1.2 1.2 0 001.2-1.2V5.5M6.3 8.8h3.4" stroke="currentColor" strokeWidth="1.2" strokeLinecap="round" />
    </svg>
  );
}

export function MailOpenIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M2.2 6.5L8 2.4l5.8 4.1v5.8a1.2 1.2 0 01-1.2 1.2H3.4a1.2 1.2 0 01-1.2-1.2V6.5z" stroke="currentColor" strokeWidth="1.2" strokeLinejoin="round" />
      <path d="M2.2 6.5L8 10.2l5.8-3.7" stroke="currentColor" strokeWidth="1.2" strokeLinejoin="round" />
    </svg>
  );
}

export function CheckDoubleIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M1.8 8.6l2.6 2.6L9.8 5.2M6.8 11.2l1.2 1.2L14 5.2" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function ChevronIcon({ rotated = false, size = 11 }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 14 14"
      fill="none"
      aria-hidden="true"
      style={{
        transform: rotated ? 'rotate(90deg)' : 'rotate(0deg)',
        transition: 'transform .14s var(--ease)',
        flexShrink: 0
      }}
    >
      <path d="M5 3.2L9 7l-4 3.8" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function ChevronDownIcon({ size = 10 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 12 12" fill="none" aria-hidden="true">
      <path d="M3 4.5l3 3 3-3" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

export function CloseIcon({ size = 13 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 14 14" fill="none" aria-hidden="true">
      <path d="M3.2 3.2l7.6 7.6M10.8 3.2l-7.6 7.6" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
    </svg>
  );
}

export function MoreHorizontalIcon({ size = 14 }) {
  return (
    <svg width={size} height={size} viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="3.5" cy="8" r="1.25" fill="currentColor" />
      <circle cx="8" cy="8" r="1.25" fill="currentColor" />
      <circle cx="12.5" cy="8" r="1.25" fill="currentColor" />
    </svg>
  );
}

/**
 * Vector workflow status ring — shared across task rows, group headers,
 * quick menus, projects table, and inspector properties.
 */
export function StatusIcon({ status = 'TODO', size = 14 }) {
  const s = (status || 'TODO').toUpperCase();
  if (s === 'BACKLOG') {
    return (
      <svg className="st-icon backlog" width={size} height={size} viewBox="0 0 14 14" fill="none" aria-hidden="true">
        <circle cx="7" cy="7" r="5.1" stroke="#6B7280" strokeWidth="1.35" strokeDasharray="1.8 2.1" />
      </svg>
    );
  }
  if (s === 'IN_PROGRESS') {
    return (
      <svg className="st-icon in-progress" width={size} height={size} viewBox="0 0 14 14" fill="none" aria-hidden="true">
        <circle cx="7" cy="7" r="5.1" stroke="#EAB308" strokeWidth="1.35" />
        <path d="M7 3.6A3.4 3.4 0 017 10.4V3.6z" fill="#EAB308" />
      </svg>
    );
  }
  if (s === 'IN_REVIEW') {
    return (
      <svg className="st-icon in-review" width={size} height={size} viewBox="0 0 14 14" fill="none" aria-hidden="true">
        <circle cx="7" cy="7" r="5.1" stroke="#38BDF8" strokeWidth="1.35" />
        <path d="M7 3.6A3.4 3.4 0 113.6 7H7V3.6z" fill="#38BDF8" />
      </svg>
    );
  }
  if (s === 'DONE' || s === 'COMPLETED') {
    return (
      <svg className="st-icon done" width={size} height={size} viewBox="0 0 14 14" fill="none" aria-hidden="true">
        <circle cx="7" cy="7" r="5.6" fill="#4FA97B" />
        <path d="M4.5 7.2l1.7 1.7 3.4-3.6" stroke="#08090A" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
    );
  }
  if (s === 'CANCELLED') {
    return (
      <svg className="st-icon cancelled" width={size} height={size} viewBox="0 0 14 14" fill="none" aria-hidden="true">
        <circle cx="7" cy="7" r="5.1" stroke="#6B7280" strokeWidth="1.3" />
        <path d="M5.1 5.1l3.8 3.8M8.9 5.1L5.1 8.9" stroke="#6B7280" strokeWidth="1.25" strokeLinecap="round" />
      </svg>
    );
  }
  // TODO / PLANNED
  return (
    <svg className="st-icon todo" width={size} height={size} viewBox="0 0 14 14" fill="none" aria-hidden="true">
      <circle cx="7" cy="7" r="5.1" stroke="#A1A7B3" strokeWidth="1.35" />
    </svg>
  );
}

export function PriorityIcon({ priority = 'NONE', size = 12 }) {
  const p = (priority || 'NONE').toUpperCase();
  if (p === 'URGENT') {
    return (
      <svg className="prio-icon urgent" width={size} height={size} viewBox="0 0 12 12" fill="none" aria-hidden="true">
        <rect x="0.9" y="0.9" width="10.2" height="10.2" rx="2.2" fill="currentColor" fillOpacity="0.16" stroke="currentColor" strokeWidth="1.15" />
        <path d="M6 3.1v3.3" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
        <circle cx="6" cy="8.5" r=".75" fill="currentColor" />
      </svg>
    );
  }
  const active = p === 'HIGH' ? 3 : p === 'MEDIUM' ? 2 : p === 'LOW' ? 1 : 0;
  if (active === 0) {
    return (
      <svg className="prio-icon none" width={size} height={size} viewBox="0 0 12 12" fill="none" aria-hidden="true">
        <path d="M1.6 6h1.9M5 6h2M8.5 6h1.9" stroke="currentColor" strokeWidth="1.35" strokeLinecap="round" />
      </svg>
    );
  }
  return (
    <svg className={`prio-icon ${p.toLowerCase()}`} width={size} height={size} viewBox="0 0 12 12" fill="none" aria-hidden="true">
      <rect x="1.3" y="7.1" width="2.1" height="3.5" rx=".5" fill="currentColor" opacity={active >= 1 ? 1 : 0.24} />
      <rect x="4.9" y="4.7" width="2.1" height="5.9" rx=".5" fill="currentColor" opacity={active >= 2 ? 1 : 0.24} />
      <rect x="8.5" y="1.9" width="2.1" height="8.7" rx=".5" fill="currentColor" opacity={active >= 3 ? 1 : 0.24} />
    </svg>
  );
}

import { USE_LIVE_API } from '../config.js';

/**
 * In mock mode, dates are read against a fixed anchor so the fixture data
 * keeps its intended relationships ("today", "tomorrow", overdue). In live
 * mode, we compare against today's UTC midnight.
 */
const MOCK_TODAY = new Date('2026-09-09T00:00:00Z');

function startOfToday() {
  if (!USE_LIVE_API) return MOCK_TODAY;
  const now = new Date();
  return new Date(Date.UTC(now.getFullYear(), now.getMonth(), now.getDate()));
}

function parseDate(iso) {
  if (!iso) return null;
  if (/^\d{4}-\d{2}-\d{2}$/.test(iso)) {
    return new Date(`${iso}T00:00:00Z`);
  }
  return new Date(iso);
}

export function fmtDate(iso) {
  const d = parseDate(iso);
  if (!d || Number.isNaN(d.getTime())) return '—';
  return d.toLocaleDateString('en-GB', { day: 'numeric', month: 'short' });
}

export function fmtDateTime(iso) {
  const d = parseDate(iso);
  if (!d || Number.isNaN(d.getTime())) return '—';
  return d.toLocaleString('en-GB', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit'
  });
}

const RELATIVE_THRESHOLD_DAYS = 14;

export function fmtRelativeTime(iso, nowMs = Date.now()) {
  const d = parseDate(iso);
  if (!d || Number.isNaN(d.getTime())) return '—';
  const diffSec = Math.max(0, Math.floor((nowMs - d.getTime()) / 1000));
  if (diffSec < 5) return 'just now';
  if (diffSec < 60) return `${diffSec}s ago`;
  if (diffSec < 3600) return `${Math.floor(diffSec / 60)}m ago`;
  if (diffSec < 86400) return `${Math.floor(diffSec / 3600)}h ago`;
  const days = Math.floor(diffSec / 86400);
  if (days < RELATIVE_THRESHOLD_DAYS) return `${days}d ago`;
  const sameYear = d.getFullYear() === new Date(nowMs).getFullYear();
  return d.toLocaleDateString('en-GB', sameYear
    ? { day: 'numeric', month: 'short' }
    : { day: 'numeric', month: 'short', year: 'numeric' });
}

export function daysFrom(iso) {
  const d = parseDate(iso);
  if (!d || Number.isNaN(d.getTime())) return null;
  return Math.round((d - startOfToday()) / 86400000);
}

export function dueLabel(iso) {
  const d = daysFrom(iso);
  if (d === null) return '—';
  if (d < 0) return `${Math.abs(d)}d over`;
  if (d === 0) return 'today';
  if (d === 1) return 'tomorrow';
  return fmtDate(iso);
}

export const isOverdue = (task) =>
  !task.done
  && task.status !== 'DONE'
  && task.status !== 'CANCELLED'
  && daysFrom(task.dueDate) !== null
  && daysFrom(task.dueDate) < 0;

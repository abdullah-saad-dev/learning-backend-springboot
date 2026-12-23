export const TASK_STATUSES = [
  { value: 'BACKLOG', label: 'Backlog', shortLabel: 'Backlog', closed: false },
  { value: 'TODO', label: 'Todo', shortLabel: 'Todo', closed: false },
  { value: 'IN_PROGRESS', label: 'In progress', shortLabel: 'In progress', closed: false },
  { value: 'IN_REVIEW', label: 'In review', shortLabel: 'In review', closed: false },
  { value: 'DONE', label: 'Done', shortLabel: 'Done', closed: true },
  { value: 'CANCELLED', label: 'Cancelled', shortLabel: 'Cancelled', closed: true }
];

export const TASK_PRIORITIES = [
  { value: 'URGENT', label: 'Urgent', weight: 4 },
  { value: 'HIGH', label: 'High', weight: 3 },
  { value: 'MEDIUM', label: 'Medium', weight: 2 },
  { value: 'LOW', label: 'Low', weight: 1 },
  { value: 'NONE', label: 'None', weight: 0 }
];

const STATUS_BY_VALUE = Object.fromEntries(TASK_STATUSES.map((s) => [s.value, s]));
const PRIORITY_BY_VALUE = Object.fromEntries(TASK_PRIORITIES.map((p) => [p.value, p]));

export function statusMeta(status) {
  return STATUS_BY_VALUE[status] || STATUS_BY_VALUE.TODO;
}

export function priorityMeta(priority) {
  return PRIORITY_BY_VALUE[priority] || PRIORITY_BY_VALUE.NONE;
}

export function isTaskClosed(task) {
  if (!task) return false;
  if (task.status) {
    return task.status === 'DONE' || task.status === 'CANCELLED';
  }
  return !!task.done;
}

export function statusClass(status) {
  return (status || 'TODO').toLowerCase().replace(/_/g, '-');
}

export function priorityClass(priority) {
  return (priority || 'NONE').toLowerCase();
}

const KEY_PREFIX_RE = /^[A-Z][A-Z0-9]{1,9}$/;

/**
 * Mirrors ProjectService.normalizeOrDeriveKeyPrefix for live preview inside NewProjectSheet.
 */
export function deriveKeyPrefix(name) {
  if (!name || !name.trim()) return 'PRJ';
  const words = name.trim().split(/[^A-Za-z0-9]+/).filter(Boolean);
  if (words.length >= 2) {
    const initials = words.slice(0, 4).map((w) => w[0].toUpperCase()).join('');
    if (KEY_PREFIX_RE.test(initials)) return initials;
  }
  const cleaned = name.replace(/[^A-Za-z0-9]/g, '').toUpperCase().slice(0, 4);
  if (KEY_PREFIX_RE.test(cleaned)) return cleaned;
  return 'PRJ';
}

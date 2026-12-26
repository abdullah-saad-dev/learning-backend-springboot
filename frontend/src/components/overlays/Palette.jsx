import { useState, useEffect, useMemo, useRef } from 'react';
import * as api from '../../api/index.js';
import { isLead, roleClass } from '../../lib/roles.js';

export default function Palette({
  projects,
  tasks = [],
  onClose,
  onView,
  onSelectTask,
  onNewTask,
  onNewProject,
  onLogout
}) {
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const [remoteTasks, setRemoteTasks] = useState([]);
  const input = useRef(null);

  useEffect(() => { input.current?.focus(); }, []);

  // Debounced server-side task search so Ctrl+K finds any workspace task without
  // eagerly downloading every task on login.
  useEffect(() => {
    const needle = query.trim();
    if (!needle || !onSelectTask) {
      setRemoteTasks([]);
      return;
    }
    let live = true;
    const timer = setTimeout(() => {
      api.listTasksPage({ q: needle, page: 0, size: 8 })
        .then((res) => {
          if (!live) return;
          setRemoteTasks(Array.isArray(res) ? res : (res?.content || []));
        })
        .catch(() => {
          if (live) setRemoteTasks([]);
        });
    }, 200);
    return () => {
      live = false;
      clearTimeout(timer);
    };
  }, [query, onSelectTask]);

  const items = useMemo(() => {
    const base = [
      { key: 'new-task', label: 'Create new task', cat: 'Action', run: () => onNewTask?.() },
      { key: 'new-project', label: 'Create new project', cat: 'Action', run: () => onNewProject?.() },
      { key: 'mine', label: 'My tasks', cat: 'Go', run: () => onView({ type: 'mine' }) },
      { key: 'all', label: 'Everything', cat: 'Go', run: () => onView({ type: 'all' }) },
      ...projects.map((p) => ({
        key: p.id,
        label: p.keyPrefix ? `${p.keyPrefix} · ${p.name}` : p.name,
        searchText: `${p.keyPrefix || ''} ${p.name}`,
        cat: isLead(p.role) ? 'Lead' : 'Member',
        role: roleClass(p),
        run: () => onView({ type: 'project', id: p.id })
      })),
      { key: 'out', label: 'Log out of this device', cat: 'Account', run: () => onLogout('this') },
      { key: 'outall', label: 'Log out of all devices', cat: 'Account', run: () => onLogout('all') }
    ];
    const needle = query.trim().toLowerCase();
    const matchedBase = needle
      ? base.filter((x) => (x.searchText || x.label).toLowerCase().includes(needle))
      : base;
    if (!needle || !onSelectTask) return matchedBase;
    const seen = new Set();
    const combined = [];
    for (const t of [...remoteTasks, ...tasks]) {
      if (!t || seen.has(t.id)) continue;
      if (
        t.title?.toLowerCase().includes(needle)
        || t.taskKey?.toLowerCase().includes(needle)
      ) {
        seen.add(t.id);
        combined.push(t);
      }
      if (combined.length >= 8) break;
    }
    const matchedTasks = combined.map((t) => ({
      key: `task-${t.id}`,
      label: t.taskKey ? `${t.taskKey} — ${t.title}` : t.title,
      cat: 'Task',
      run: () => onSelectTask(t)
    }));
    return [...matchedTasks, ...matchedBase];
  }, [query, projects, tasks, remoteTasks, onView, onSelectTask, onNewTask, onNewProject, onLogout]);

  useEffect(() => { setActive(0); }, [query]);

  function onKeyDown(e) {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActive((n) => Math.min(n + 1, items.length - 1));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActive((n) => Math.max(n - 1, 0));
    } else if (e.key === 'Enter' && items[active]) {
      e.preventDefault();
      items[active].run();
      onClose();
    } else if (e.key === 'Escape') {
      onClose();
    }
  }

  return (
    <div className="scrim top" onClick={onClose}>
      <div className="sheet palette" role="dialog" aria-modal="true" aria-label="Command palette"
           onClick={(e) => e.stopPropagation()}>
        <input ref={input} value={query} aria-label="Command"
               placeholder="Jump to a project or run a command…"
               onChange={(e) => setQuery(e.target.value)} onKeyDown={onKeyDown} />

        {items.length === 0 ? (
          <p className="none">Nothing matches “{query}”.</p>
        ) : (
          <ul>
            {items.map((item, i) => (
              <li key={item.key}>
                <button data-active={i === active ? 'true' : 'false'}
                        onMouseEnter={() => setActive(i)}
                        onClick={() => { item.run(); onClose(); }}>
                  <i className={item.role || ''} />
                  {item.label}
                  <span className="cat">{item.cat}</span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </div>
    </div>
  );
}

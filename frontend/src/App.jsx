import { useState, useEffect, useMemo, useCallback, useRef } from 'react';
import { USE_LIVE_API } from './config.js';
import * as api from './api/index.js';
import { isTaskClosed, priorityMeta } from './lib/tasks.js';
import { playNotificationSound } from './lib/sound.js';

import AuthScreen from './components/auth/AuthScreen.jsx';
import Rail from './components/shell/Rail.jsx';
import TopBar from './components/shell/TopBar.jsx';
import TaskList from './components/tasks/TaskList.jsx';
import ProjectsView from './components/projects/ProjectsView.jsx';
import ProjectOverview from './components/projects/ProjectOverview.jsx';
import InboxView from './components/inbox/InboxView.jsx';
import Inspector from './components/tasks/Inspector.jsx';
import Palette from './components/overlays/Palette.jsx';
import ConfirmSheet from './components/overlays/ConfirmSheet.jsx';
import NewTaskSheet from './components/overlays/NewTaskSheet.jsx';
import NewProjectSheet from './components/overlays/NewProjectSheet.jsx';
import EditProjectSheet from './components/overlays/EditProjectSheet.jsx';
import MembersSheet from './components/overlays/MembersSheet.jsx';
import ProfileSheet from './components/overlays/ProfileSheet.jsx';

const DELETE_GRACE_SECONDS = 5;
const TASKS_PAGE_SIZE = 50;

function emptyCopyFor({ query, filter, view, hasProjects }) {
  if (!hasProjects) {
    return {
      title: 'No projects yet',
      body: 'Create your first project to start organizing and assigning tasks.'
    };
  }
  if (query) {
    return { title: 'No task matches that search',
             body: 'Try a shorter word, or clear the search to see the whole list.' };
  }
  if (filter === 'backlog') {
    return { title: 'No backlog tasks',
             body: 'Unscheduled or parked work lands here.' };
  }
  if (filter === 'done') {
    return { title: 'Nothing closed here yet',
             body: 'Completed and cancelled tasks collect here.' };
  }
  if (view.type === 'mine') {
    return { title: 'No open tasks assigned to you',
             body: 'Tasks you are assigned across every project land here.' };
  }
  return { title: 'No open tasks', body: 'Nothing in this project is waiting on anyone.' };
}

export default function App() {
  const [me, setMe] = useState(null);
  const [booting, setBooting] = useState(USE_LIVE_API);
  const [mode, setMode] = useState('login');

  const [projects, setProjects] = useState([]);
  const [tasks, setTasks] = useState([]);
  const [taskSummary, setTaskSummary] = useState(null);
  const [tasksPage, setTasksPage] = useState(0);
  const [tasksHasMore, setTasksHasMore] = useState(false);
  const [tasksLoadingMore, setTasksLoadingMore] = useState(false);
  const [membersByProject, setMembersByProject] = useState({});
  const [notifications, setNotifications] = useState([]);
  const [unreadCount, setUnreadCount] = useState(0);
  const [notifCursor, setNotifCursor] = useState(null);
  const [notifHasMore, setNotifHasMore] = useState(false);
  const [notifLoadingMore, setNotifLoadingMore] = useState(false);
  const [inboxFilter, setInboxFilter] = useState('all');
  const [streamReconnectTick, setStreamReconnectTick] = useState(0);

  const [view, setView] = useState({ type: 'mine' });
  const [projectTab, setProjectTab] = useState('tasks');
  const [showProjectSidebar, setShowProjectSidebar] = useState(true);
  const [filter, setFilter] = useState('open');
  const [statusFilter, setStatusFilter] = useState('all');
  const [priorityFilter, setPriorityFilter] = useState('all');
  const [groupBy, setGroupBy] = useState(() => localStorage.getItem('managable.groupBy') || 'status');
  const [sortBy, setSortBy] = useState(() => localStorage.getItem('managable.sortBy') || 'priority');
  const [projectRoleFilter, setProjectRoleFilter] = useState('all');
  const [query, setQuery] = useState('');
  const [serverSearchTasks, setServerSearchTasks] = useState(null);
  const [serverSearchKey, setServerSearchKey] = useState('');
  const [searchPage, setSearchPage] = useState(0);
  const [searchHasMore, setSearchHasMore] = useState(false);
  const [inspectorSearchIntent, setInspectorSearchIntent] = useState(null);
  const [selectedId, setSelectedId] = useState(null);
  const [conflictOn, setConflictOn] = useState(null);

  /**
   * Tasks whose done/status state was changed during the current view/filter session stay
   * visible in place so an accidental press can be immediately undone in-place.
   */
  const [stickyTaskIds, setStickyTaskIds] = useState(() => new Set());

  const [paletteOpen, setPaletteOpen] = useState(false);
  const [newTaskOpen, setNewTaskOpen] = useState(false);
  const [newTaskProjectId, setNewTaskProjectId] = useState(null);
  const [newTaskDefaultStatus, setNewTaskDefaultStatus] = useState('TODO');
  const [newProjectOpen, setNewProjectOpen] = useState(false);
  const [editProject, setEditProject] = useState(null);
  const [membersOpen, setMembersOpen] = useState(false);
  const [membersProjectId, setMembersProjectId] = useState(null);
  const [profileOpen, setProfileOpen] = useState(false);
  const [confirmScope, setConfirmScope] = useState(null);
  const [toast, setToast] = useState(null);
  const [pendingDelete, setPendingDelete] = useState(null);

  const toastTimerRef = useRef(null);
  const pendingDeleteRef = useRef(null);
  const tasksRef = useRef(tasks);
  tasksRef.current = tasks;
  const membersByProjectRef = useRef(membersByProject);
  membersByProjectRef.current = membersByProject;
  const memberRequestsRef = useRef(new Map());
  const viewRef = useRef(view);
  viewRef.current = view;
  const tasksReqSeqRef = useRef(0);
  const meRef = useRef(me);
  meRef.current = me;
  const toggleChainsRef = useRef(new Map());
  const commentListenersRef = useRef(new Set());
  const handleOpenNotificationRef = useRef(null);
  const lastNotificationIdRef = useRef(null);
  const inboxFilterRef = useRef(inboxFilter);
  inboxFilterRef.current = inboxFilter;

  const subscribeCommentEvents = useCallback((listener) => {
    commentListenersRef.current.add(listener);
    return () => {
      commentListenersRef.current.delete(listener);
    };
  }, []);

  const notify = useCallback((msg, options = {}) => {
    const { duration = 2600, actionLabel, onAction } = options;
    if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
    setToast(actionLabel && onAction ? { msg, actionLabel, onAction } : msg);
    toastTimerRef.current = setTimeout(() => setToast(null), duration);
  }, []);

  const clearPendingTimers = useCallback(() => {
    const current = pendingDeleteRef.current;
    if (current) {
      if (current.timeoutId) clearTimeout(current.timeoutId);
      if (current.intervalId) clearInterval(current.intervalId);
    }
  }, []);

  const executeDelete = useCallback(async (entry) => {
    if (!entry) return;
    if (entry.type === 'task') {
      const task = entry.item;
      try {
        await api.deleteTask(task.id, task.version);
        refreshCounts();
        notify('Task deleted.');
      } catch (err) {
        setTasks((all) => (all.some((t) => t.id === task.id) ? all : [task, ...all]));
        if (err.conflict) {
          setSelectedId(task.id);
          setConflictOn(task.id);
        } else {
          notify(err.detail || 'Could not delete task.');
        }
      }
    } else if (entry.type === 'project') {
      const project = entry.item;
      try {
        await api.deleteProject(project.id, project.version ?? 0);
        refreshCounts();
        notify('Project deleted.');
      } catch (err) {
        setProjects((all) => (all.some((p) => p.id === project.id) ? all : [project, ...all]));
        if (entry.removedTasks?.length) {
          setTasks((all) => {
            const existingIds = new Set(all.map((t) => t.id));
            const restored = entry.removedTasks.filter((t) => !existingIds.has(t.id));
            return [...restored, ...all];
          });
        }
        setView({ type: 'project', id: project.id });
        notify(err.detail || 'Could not delete project.');
      }
    }
  }, [notify]);

  const scheduleDeleteTask = useCallback((task) => {
    if (pendingDeleteRef.current) {
      const prev = pendingDeleteRef.current;
      clearPendingTimers();
      pendingDeleteRef.current = null;
      setPendingDelete(null);
      executeDelete(prev);
    }

    setTasks((all) => all.filter((t) => t.id !== task.id));
    setSelectedId(null);

    const entry = {
      type: 'task',
      item: task,
      secondsLeft: DELETE_GRACE_SECONDS,
      timeoutId: null,
      intervalId: null
    };

    entry.intervalId = setInterval(() => {
      setPendingDelete((curr) =>
        curr && curr.item.id === task.id && curr.secondsLeft > 1
          ? { ...curr, secondsLeft: curr.secondsLeft - 1 }
          : curr
      );
    }, 1000);

    entry.timeoutId = setTimeout(() => {
      if (entry.intervalId) clearInterval(entry.intervalId);
      pendingDeleteRef.current = null;
      setPendingDelete(null);
      executeDelete(entry);
    }, DELETE_GRACE_SECONDS * 1000);

    pendingDeleteRef.current = entry;
    setPendingDelete({
      type: 'task',
      item: task,
      secondsLeft: DELETE_GRACE_SECONDS
    });
  }, [clearPendingTimers, executeDelete]);

  const scheduleDeleteProject = useCallback((project) => {
    if (pendingDeleteRef.current) {
      const prev = pendingDeleteRef.current;
      clearPendingTimers();
      pendingDeleteRef.current = null;
      setPendingDelete(null);
      executeDelete(prev);
    }

    const removedTasks = tasks.filter((t) => t.projectId === project.id);
    setMembersOpen(false);
    setProjects((all) => all.filter((p) => p.id !== project.id));
    setTasks((all) => all.filter((t) => t.projectId !== project.id));
    setView({ type: 'mine' });
    setSelectedId(null);

    const entry = {
      type: 'project',
      item: project,
      removedTasks,
      secondsLeft: DELETE_GRACE_SECONDS,
      timeoutId: null,
      intervalId: null
    };

    entry.intervalId = setInterval(() => {
      setPendingDelete((curr) =>
        curr && curr.item.id === project.id && curr.secondsLeft > 1
          ? { ...curr, secondsLeft: curr.secondsLeft - 1 }
          : curr
      );
    }, 1000);

    entry.timeoutId = setTimeout(() => {
      if (entry.intervalId) clearInterval(entry.intervalId);
      pendingDeleteRef.current = null;
      setPendingDelete(null);
      executeDelete(entry);
    }, DELETE_GRACE_SECONDS * 1000);

    pendingDeleteRef.current = entry;
    setPendingDelete({
      type: 'project',
      item: project,
      secondsLeft: DELETE_GRACE_SECONDS
    });
  }, [tasks, clearPendingTimers, executeDelete]);

  const undoPendingDelete = useCallback(() => {
    const entry = pendingDeleteRef.current;
    if (!entry) return;
    clearPendingTimers();
    pendingDeleteRef.current = null;
    setPendingDelete(null);

    if (entry.type === 'task') {
      const task = entry.item;
      setTasks((all) => (all.some((t) => t.id === task.id) ? all : [task, ...all]));
      setSelectedId(task.id);
      notify('Task deletion undone.');
    } else if (entry.type === 'project') {
      const project = entry.item;
      setProjects((all) => (all.some((p) => p.id === project.id) ? all : [project, ...all]));
      if (entry.removedTasks?.length) {
        setTasks((all) => {
          const existingIds = new Set(all.map((t) => t.id));
          const restored = entry.removedTasks.filter((t) => !existingIds.has(t.id));
          return [...restored, ...all];
        });
      }
      setView({ type: 'project', id: project.id });
      notify('Project deletion undone.');
    }
  }, [clearPendingTimers, notify]);

  // Attempt silent session restoration from the HttpOnly refresh cookie on initial load
  useEffect(() => {
    if (!USE_LIVE_API) return;
    let live = true;
    api.refresh()
      .then((user) => { if (live) setMe(user); })
      .catch(() => {})
      .finally(() => { if (live) setBooting(false); });
    return () => { live = false; };
  }, []);

  const ensureProjectMembers = useCallback(async (projectId, { force = false } = {}) => {
    if (!projectId) return [];
    const cached = membersByProjectRef.current[projectId];
    if (!force && Array.isArray(cached) && cached.length > 0) {
      return cached;
    }
    const existing = memberRequestsRef.current.get(projectId);
    if (!force && existing) {
      return existing;
    }
    const promise = api.listMembers(projectId)
      .then((list) => {
        const items = Array.isArray(list) ? list : [];
        setMembersByProject((prev) => ({ ...prev, [projectId]: items }));
        return items;
      })
      .catch(() => cached || [])
      .finally(() => {
        memberRequestsRef.current.delete(projectId);
      });
    memberRequestsRef.current.set(projectId, promise);
    return promise;
  }, []);

  const refreshCounts = useCallback(async () => {
    try {
      const [projPage, summary] = await Promise.all([
        api.listProjectsPage({ page: 0, size: 100 }),
        api.getTaskSummary().catch(() => null)
      ]);
      const pList = Array.isArray(projPage) ? projPage : (projPage?.content || []);
      setProjects(pList);
      if (summary) setTaskSummary(summary);
      return pList;
    } catch {
      return null;
    }
  }, []);

  const fetchTasksForView = useCallback(async (targetView, { page = 0, append = false, userId } = {}) => {
    const reqSeq = ++tasksReqSeqRef.current;
    const effectiveUserId = userId || meRef.current?.id;
    const params = { page, size: TASKS_PAGE_SIZE };
    if (targetView?.type === 'mine' && effectiveUserId) {
      params.assigneeId = effectiveUserId;
    } else if (targetView?.type === 'project' && targetView.id) {
      params.projectId = targetView.id;
    }
    const res = await api.listTasksPage(params);
    if (reqSeq !== tasksReqSeqRef.current) return null;
    const content = Array.isArray(res) ? res : (res?.content || []);
    const pageMeta = res?.page;
    const totalPages = pageMeta?.totalPages ?? 1;
    setTasksPage(pageMeta?.number ?? page);
    setTasksHasMore((pageMeta?.number ?? page) + 1 < totalPages);
    setTasks((prev) => {
      if (!append) return content;
      const seen = new Set(prev.map((t) => t.id));
      return [...prev, ...content.filter((t) => !seen.has(t.id))];
    });
    return content;
  }, []);

  const handleLoadMoreTasks = useCallback(async () => {
    if (tasksLoadingMore) return;
    const trimmedQuery = query.trim();
    const isTaskView = view.type === 'mine' || view.type === 'all' || (view.type === 'project' && projectTab === 'tasks');
    const activeSearchKey = isTaskView && trimmedQuery
      ? `${view.type}:${view.id || ''}:${trimmedQuery}`
      : '';
    const usingServerSearch = Boolean(activeSearchKey && serverSearchTasks !== null && serverSearchKey === activeSearchKey);
    if (usingServerSearch) {
      if (!searchHasMore) return;
      setTasksLoadingMore(true);
      try {
        const params = { q: trimmedQuery, page: searchPage + 1, size: TASKS_PAGE_SIZE };
        if (view.type === 'mine' && meRef.current?.id) params.assigneeId = meRef.current.id;
        else if (view.type === 'project' && view.id) params.projectId = view.id;
        const res = await api.listTasksPage(params);
        const content = Array.isArray(res) ? res : (res?.content || []);
        const pageMeta = res?.page;
        const totalPages = pageMeta?.totalPages ?? 1;
        setSearchPage(pageMeta?.number ?? (searchPage + 1));
        setSearchHasMore((pageMeta?.number ?? (searchPage + 1)) + 1 < totalPages);
        setServerSearchTasks((prev) => {
          const base = prev || [];
          const seen = new Set(base.map((t) => t.id));
          return [...base, ...content.filter((t) => !seen.has(t.id))];
        });
      } catch {
        notify('Could not load more tasks.');
      } finally {
        setTasksLoadingMore(false);
      }
      return;
    }
    if (!tasksHasMore) return;
    setTasksLoadingMore(true);
    try {
      await fetchTasksForView(viewRef.current, { page: tasksPage + 1, append: true });
    } catch {
      notify('Could not load more tasks.');
    } finally {
      setTasksLoadingMore(false);
    }
  }, [tasksLoadingMore, tasksHasMore, tasksPage, fetchTasksForView, notify, query, view, projectTab, serverSearchTasks, serverSearchKey, searchHasMore, searchPage]);

  const reloadData = useCallback(async () => {
    const [p, t] = await Promise.all([
      refreshCounts(),
      fetchTasksForView(viewRef.current, { page: 0, append: false })
    ]);
    return { projects: p || [], tasks: t || [] };
  }, [refreshCounts, fetchTasksForView]);

  const resyncNotifications = useCallback(async () => {
    try {
      const inbox = await api.listNotifications({
        unreadOnly: inboxFilterRef.current === 'unread'
      });
      const items = inbox?.items || [];
      setNotifications(items);
      setUnreadCount(inbox?.unreadCount ?? 0);
      setNotifCursor(inbox?.nextCursor || null);
      setNotifHasMore(Boolean(inbox?.hasMore));
      if (items[0]?.id) {
        lastNotificationIdRef.current = items[0].id;
      }
    } catch {
      // Non-fatal: keep existing inbox state until the next refresh.
    }
  }, []);

  useEffect(() => {
    if (!me) return;
    let live = true;
    const abort = new AbortController();
    lastNotificationIdRef.current = null;

    Promise.all([
      api.listProjectsPage({ page: 0, size: 100 }),
      api.getTaskSummary().catch(() => null),
      fetchTasksForView(viewRef.current, { page: 0, append: false, userId: me.id }),
      api.listNotifications().catch(() => ({ items: [], unreadCount: 0 }))
    ])
      .then(([projPage, summary, , inbox]) => {
        if (!live) return;
        const p = Array.isArray(projPage) ? projPage : (projPage?.content || []);
        const items = inbox?.items || [];
        setProjects(p);
        if (summary) setTaskSummary(summary);
        setNotifications(items);
        setUnreadCount(inbox?.unreadCount ?? 0);
        setNotifCursor(inbox?.nextCursor || null);
        setNotifHasMore(Boolean(inbox?.hasMore));
        if (items[0]?.id) {
          lastNotificationIdRef.current = items[0].id;
        }
      })
      .catch(() => {
        if (live) notify('Could not load workspace data.');
      });

    api.subscribeNotifications({
      getLastEventId: () => lastNotificationIdRef.current,
      onNotification: (incoming) => {
        if (!live) return;
        if (incoming?.id) {
          lastNotificationIdRef.current = incoming.id;
        }
        setNotifications((prev) => {
          if (prev.some((n) => n.id === incoming.id)) return prev;
          return [incoming, ...prev].slice(0, 50);
        });
        if (!incoming.read) {
          setUnreadCount((c) => c + 1);
        }
        playNotificationSound();
        const who = incoming.actorUsername ? `${incoming.actorUsername}: ` : '';
        notify(`${who}${incoming.title}`, {
          duration: 5000,
          actionLabel: 'Open',
          onAction: () => {
            setToast(null);
            handleOpenNotificationRef.current?.(incoming);
          }
        });
      },
      onCommentEvent: (evt) => {
        if (!live) return;
        for (const listener of commentListenersRef.current) {
          listener(evt);
        }
      },
      onResync: () => {
        if (!live) return;
        resyncNotifications();
      },
      onReconnect: ({ hadLastEventId }) => {
        if (!live) return;
        setStreamReconnectTick((tick) => tick + 1);
        if (!hadLastEventId) {
          resyncNotifications();
        }
      },
      onReplaced: () => {
        if (!live) return;
        notify('Live updates moved to your newer tab. Refresh to resume in this tab.', {
          duration: 6000
        });
      }
    }, abort.signal);

    return () => {
      live = false;
      abort.abort();
    };
  }, [me, notify, fetchTasksForView, resyncNotifications]);

  useEffect(() => {
    try { localStorage.setItem('managable.groupBy', groupBy); } catch {}
  }, [groupBy]);

  useEffect(() => {
    try { localStorage.setItem('managable.sortBy', sortBy); } catch {}
  }, [sortBy]);

  useEffect(() => {
    if (!me) return;
    const onKey = (e) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setPaletteOpen((v) => !v);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [me]);

  const projectsById = useMemo(
    () => Object.fromEntries(projects.map((p) => [p.id, p])),
    [projects]
  );

  const selected = useMemo(
    () => tasks.find((t) => t.id === selectedId)
      || (serverSearchTasks ? serverSearchTasks.find((t) => t.id === selectedId) : null)
      || null,
    [tasks, serverSearchTasks, selectedId]
  );

  const tasksById = useMemo(
    () => Object.fromEntries(tasks.map((t) => [t.id, t])),
    [tasks]
  );

  const activeProject = view.type === 'project' ? projectsById[view.id] : null;
  const effectiveGroupBy = activeProject && groupBy === 'project' ? 'status' : groupBy;
  const isTaskListView = view.type === 'mine' || view.type === 'all' || (view.type === 'project' && projectTab === 'tasks');
  const trimmedQuery = query.trim();
  const activeSearchKey = isTaskListView && trimmedQuery
    ? `${view.type}:${view.id || ''}:${trimmedQuery}`
    : '';
  const serverSearchActive = Boolean(activeSearchKey && serverSearchTasks !== null && serverSearchKey === activeSearchKey);

  // Debounced (500ms) server-side hybrid search for TopBar inline search on task views.
  useEffect(() => {
    if (!me || !activeSearchKey) {
      setServerSearchTasks(null);
      setServerSearchKey('');
      setSearchPage(0);
      setSearchHasMore(false);
      return;
    }
    const abort = new AbortController();
    const timer = setTimeout(() => {
      const params = { q: trimmedQuery, page: 0, size: TASKS_PAGE_SIZE, signal: abort.signal };
      if (view.type === 'mine' && me.id) params.assigneeId = me.id;
      else if (view.type === 'project' && view.id) params.projectId = view.id;
      api.listTasksPage(params)
        .then((res) => {
          if (abort.signal.aborted) return;
          const content = Array.isArray(res) ? res : (res?.content || []);
          const pageMeta = res?.page;
          const totalPages = pageMeta?.totalPages ?? 1;
          setServerSearchTasks(content);
          setServerSearchKey(activeSearchKey);
          setSearchPage(pageMeta?.number ?? 0);
          setSearchHasMore((pageMeta?.number ?? 0) + 1 < totalPages);
        })
        .catch((err) => {
          if (err?.name === 'AbortError') return;
        });
    }, 500);
    return () => {
      clearTimeout(timer);
      abort.abort();
    };
  }, [me, activeSearchKey, trimmedQuery, view.type, view.id]);

  const scopedTasks = useMemo(() => {
    if (view.type === 'mine') return tasks.filter((t) => t.assigneeId === me?.id);
    if (view.type === 'project') return tasks.filter((t) => t.projectId === view.id);
    return tasks;
  }, [tasks, view, me]);

  const visible = useMemo(() => {
    let list = serverSearchActive
      ? serverSearchTasks.map((t) => {
          const local = tasksById[t.id];
          return local && (local.version ?? -1) > (t.version ?? -1) ? local : t;
        })
      : scopedTasks;
    if (filter === 'open') {
      list = list.filter((t) => {
        const st = t.status || (t.done ? 'DONE' : 'TODO');
        return (st !== 'DONE' && st !== 'CANCELLED' && st !== 'BACKLOG') || stickyTaskIds.has(t.id);
      });
    } else if (filter === 'backlog') {
      list = list.filter((t) => (t.status || 'TODO') === 'BACKLOG' || stickyTaskIds.has(t.id));
    } else if (filter === 'done') {
      list = list.filter((t) => isTaskClosed(t) || stickyTaskIds.has(t.id));
    }
    if (statusFilter !== 'all') {
      list = list.filter((t) => (t.status || (t.done ? 'DONE' : 'TODO')) === statusFilter || stickyTaskIds.has(t.id));
    }
    if (priorityFilter !== 'all') {
      list = list.filter((t) => (t.priority || 'NONE') === priorityFilter);
    }
    if (serverSearchActive) {
      // Preserve PostgreSQL hybrid relevance ranking for active server search results.
      return list;
    }
    const needle = trimmedQuery.toLowerCase();
    if (needle) {
      list = list.filter((t) =>
        t.title?.toLowerCase().includes(needle)
        || (t.taskKey && t.taskKey.toLowerCase().includes(needle))
        || (t.details && t.details.toLowerCase().includes(needle))
      );
    }
    const sorted = [...list];
    if (sortBy === 'priority') {
      sorted.sort((a, b) => {
        const diff = priorityMeta(b.priority).weight - priorityMeta(a.priority).weight;
        if (diff !== 0) return diff;
        return (b.createdAt || '').localeCompare(a.createdAt || '');
      });
    } else if (sortBy === 'dueDate') {
      sorted.sort((a, b) => {
        if (a.dueDate && b.dueDate) return a.dueDate.localeCompare(b.dueDate);
        if (a.dueDate) return -1;
        if (b.dueDate) return 1;
        return (b.createdAt || '').localeCompare(a.createdAt || '');
      });
    } else {
      sorted.sort((a, b) => (b.createdAt || '').localeCompare(a.createdAt || ''));
    }
    return sorted;
  }, [scopedTasks, serverSearchActive, serverSearchTasks, tasksById, filter, statusFilter, priorityFilter, trimmedQuery, sortBy, stickyTaskIds]);

  /**
   * Optimistic toggle with per-task request serialization and in-place sticky visibility:
   * - Keeping the toggled task ID in `stickyTaskIds` prevents the row from vanishing
   *   immediately out of the "Open" or "Done" list, so the user sees it marked in its
   *   place and can click again if they pressed it by accident.
   * - Chaining requests per task ensures a fast double-click (mark -> unmark) uses the
   *   server's bumped version from the first call instead of failing with a 409.
   */
  const toggle = useCallback((task) => {
    const nextDone = !task.done;
    const prevStatus = task.status || (task.done ? 'DONE' : 'TODO');
    const nextStatus = nextDone ? 'DONE' : (prevStatus === 'DONE' ? 'TODO' : prevStatus);
    setStickyTaskIds((prev) => {
      const next = new Set(prev);
      next.add(task.id);
      return next;
    });
    setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, done: nextDone, status: nextStatus } : t)));

    const prevChain = toggleChainsRef.current.get(task.id) || Promise.resolve();
    const nextChain = prevChain.then(async () => {
      const latest = tasksRef.current.find((t) => t.id === task.id);
      const versionToUse = latest ? latest.version : task.version;
      try {
        const updated = await api.setDone(task.id, nextDone, versionToUse);
        if (updated && typeof updated.version === 'number') {
          setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, ...updated } : t)));
        }
        refreshCounts();
      } catch (err) {
        setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, done: !nextDone, status: prevStatus } : t)));
        if (err.conflict) {
          setSelectedId(task.id);
          setConflictOn(task.id);
        } else {
          notify(err.detail || 'Could not save that change.');
        }
      }
    });
    toggleChainsRef.current.set(task.id, nextChain);
  }, [notify]);

  const quickStatus = useCallback((task, nextStatus) => {
    const prevStatus = task.status || (task.done ? 'DONE' : 'TODO');
    const prevDone = task.done;
    const nextDone = nextStatus === 'DONE';
    setStickyTaskIds((prev) => {
      const next = new Set(prev);
      next.add(task.id);
      return next;
    });
    setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, status: nextStatus, done: nextDone } : t)));

    const prevChain = toggleChainsRef.current.get(task.id) || Promise.resolve();
    const nextChain = prevChain.then(async () => {
      const latest = tasksRef.current.find((t) => t.id === task.id);
      const versionToUse = latest ? latest.version : task.version;
      try {
        const updated = await api.updateTaskStatus(task.id, {
          status: nextStatus,
          version: versionToUse
        });
        if (updated && typeof updated.version === 'number') {
          setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, ...updated } : t)));
        }
        refreshCounts();
      } catch (err) {
        setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, status: prevStatus, done: prevDone } : t)));
        if (err.conflict) {
          setSelectedId(task.id);
          setConflictOn(task.id);
        } else {
          notify(err.detail || 'Could not update status.');
        }
      }
    });
    toggleChainsRef.current.set(task.id, nextChain);
  }, [notify]);

  const quickPriority = useCallback((task, nextPriority) => {
    const prevPriority = task.priority || 'NONE';
    const currentStatus = task.status || (task.done ? 'DONE' : 'TODO');
    setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, priority: nextPriority } : t)));

    const prevChain = toggleChainsRef.current.get(task.id) || Promise.resolve();
    const nextChain = prevChain.then(async () => {
      const latest = tasksRef.current.find((t) => t.id === task.id);
      const versionToUse = latest ? latest.version : task.version;
      try {
        const updated = await api.updateTaskStatus(task.id, {
          status: currentStatus,
          priority: nextPriority,
          version: versionToUse
        });
        if (updated && typeof updated.version === 'number') {
          setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, ...updated } : t)));
        }
      } catch (err) {
        setTasks((all) => all.map((t) => (t.id === task.id ? { ...t, priority: prevPriority } : t)));
        if (err.conflict) {
          setSelectedId(task.id);
          setConflictOn(task.id);
        } else {
          notify(err.detail || 'Could not update priority.');
        }
      }
    });
    toggleChainsRef.current.set(task.id, nextChain);
  }, [notify]);

  const quickProjectUpdate = useCallback(async (project, patch) => {
    const optimistic = { ...project, ...patch };
    setProjects((all) => all.map((p) => (p.id === project.id ? optimistic : p)));
    try {
      const updated = await api.updateProject(project.id, {
        name: project.name,
        description: patch.description !== undefined ? patch.description : project.description,
        priority: patch.priority !== undefined ? patch.priority : project.priority,
        status: patch.status !== undefined ? patch.status : project.status,
        startDate: project.startDate || null,
        dueDate: project.dueDate || null,
        keyPrefix: project.keyPrefix || null,
        version: project.version
      });
      setProjects((all) => all.map((p) => (p.id === updated.id ? updated : p)));
    } catch (err) {
      setProjects((all) => all.map((p) => (p.id === project.id ? project : p)));
      if (err.conflict) {
        await reloadData();
        notify('Project changed elsewhere — reloaded.');
      } else {
        notify(err.detail || 'Could not update project.');
      }
    }
  }, [reloadData, notify]);

  const goTo = useCallback((v, tab = 'tasks') => {
    setView(v);
    if (v.type === 'project') {
      setProjectTab(tab);
      ensureProjectMembers(v.id);
    }
    setSelectedId(null);
    setStickyTaskIds(new Set());
    if (v.type === 'mine' || v.type === 'all' || v.type === 'project') {
      fetchTasksForView(v, { page: 0, append: false }).catch(() => {
        notify('Could not load tasks for this view.');
      });
    }
  }, [ensureProjectMembers, fetchTasksForView, notify]);

  const handleFilterChange = useCallback((nextFilter) => {
    setFilter(nextFilter);
    setStickyTaskIds(new Set());
  }, []);

  const handleOpenNewTask = useCallback((defaultProjId = null, defaultStatus = 'TODO') => {
    if (projects.length === 0) {
      notify('Create a project first to add tasks to it.');
      setNewProjectOpen(true);
      return;
    }
    setNewTaskProjectId(typeof defaultProjId === 'string' ? defaultProjId : null);
    setNewTaskDefaultStatus(typeof defaultStatus === 'string' ? defaultStatus : 'TODO');
    setNewTaskOpen(true);
  }, [projects.length, notify]);

  const handleLoadMoreNotifications = useCallback(async () => {
    if (notifLoadingMore || !notifHasMore || !notifCursor) return;
    setNotifLoadingMore(true);
    try {
      const next = await api.listNotifications({
        cursor: notifCursor,
        unreadOnly: inboxFilterRef.current === 'unread'
      });
      setNotifications((prev) => {
        const seen = new Set(prev.map((n) => n.id));
        const appended = (next?.items || []).filter((n) => !seen.has(n.id));
        return [...prev, ...appended];
      });
      if (typeof next?.unreadCount === 'number') setUnreadCount(next.unreadCount);
      setNotifCursor(next?.nextCursor || null);
      setNotifHasMore(Boolean(next?.hasMore));
    } catch {
      notify('Could not load older notifications.');
    } finally {
      setNotifLoadingMore(false);
    }
  }, [notifLoadingMore, notifHasMore, notifCursor, notify]);

  const handleToggleNotificationRead = useCallback(async (item) => {
    const nextRead = !item.read;
    setNotifications((prev) => prev.map((n) => (n.id === item.id ? { ...n, read: nextRead } : n)));
    setUnreadCount((c) => Math.max(0, c + (nextRead ? -1 : 1)));
    try {
      const updated = nextRead
        ? await api.markNotificationRead(item.id)
        : await api.markNotificationUnread(item.id);
      if (updated) {
        setNotifications((prev) => prev.map((n) => (n.id === item.id ? updated : n)));
      }
    } catch {
      setNotifications((prev) => prev.map((n) => (n.id === item.id ? item : n)));
      setUnreadCount((c) => Math.max(0, c + (nextRead ? 1 : -1)));
      notify('Could not update notification.');
    }
  }, [notify]);

  const handleMarkAllRead = useCallback(async () => {
    const prev = notifications;
    const prevCount = unreadCount;
    setNotifications((list) => list.map((n) => ({ ...n, read: true })));
    setUnreadCount(0);
    try {
      await api.markAllNotificationsRead();
    } catch {
      setNotifications(prev);
      setUnreadCount(prevCount);
      notify('Could not mark all as read.');
    }
  }, [notifications, unreadCount, notify]);

  const handleArchiveNotification = useCallback(async (item) => {
    const prev = notifications;
    const prevCount = unreadCount;
    setNotifications((list) => list.filter((n) => n.id !== item.id));
    if (!item.read) setUnreadCount((c) => Math.max(0, c - 1));
    try {
      await api.archiveNotification(item.id);
    } catch {
      setNotifications(prev);
      setUnreadCount(prevCount);
      notify('Could not archive notification.');
    }
  }, [notifications, unreadCount, notify]);

  const handleOpenNotification = useCallback(async (item) => {
    if (!item.read) {
      handleToggleNotificationRead(item);
    }
    if (item.taskId) {
      if (item.projectId) {
        setView({ type: 'project', id: item.projectId });
        setProjectTab('tasks');
      } else {
        setView({ type: 'all' });
      }
      setFilter('all');
      setStatusFilter('all');
      setPriorityFilter('all');
      setSelectedId(item.taskId);
      setConflictOn(null);
      setStickyTaskIds(new Set());
      if (!tasksRef.current.some((t) => t.id === item.taskId)) {
        try {
          const single = await api.getTask(item.taskId);
          if (single) {
            setTasks((all) => (all.some((t) => t.id === single.id) ? all : [single, ...all]));
          }
        } catch {
          notify('Could not open task.');
        }
        setSelectedId(item.taskId);
      }
    } else if (item.projectId) {
      setView({ type: 'project', id: item.projectId });
      setProjectTab('overview');
      setSelectedId(null);
      ensureProjectMembers(item.projectId);
    }
  }, [handleToggleNotificationRead, ensureProjectMembers, notify]);

  handleOpenNotificationRef.current = handleOpenNotification;

  async function doLogout(scope) {
    setConfirmScope(null);
    clearPendingTimers();
    pendingDeleteRef.current = null;
    setPendingDelete(null);
    setStickyTaskIds(new Set());
    try {
      await (scope === 'all' ? api.logoutEverywhere() : api.logout());
    } catch {
      notify('Could not sign out completely.');
      return;
    }
    setMe(null);
    setMode('login');
    setProjects([]);
    setTasks([]);
    setTaskSummary(null);
    setTasksPage(0);
    setTasksHasMore(false);
    setTasksLoadingMore(false);
    setMembersByProject({});
    memberRequestsRef.current.clear();
    setNotifications([]);
    setUnreadCount(0);
    setNotifCursor(null);
    setNotifHasMore(false);
    setNotifLoadingMore(false);
    setSelectedId(null);
    setView({ type: 'mine' });
  }

  if (booting) {
    return null;
  }

  if (!me) {
    return <AuthScreen mode={mode} onMode={setMode} onDone={setMe} />;
  }

  const isProjectsView = view.type === 'projects';
  const isInboxView = view.type === 'inbox';
  const isProjectOverviewOrActivity = Boolean(activeProject && projectTab !== 'tasks');
  const heading =
    view.type === 'inbox' ? 'Inbox'
    : view.type === 'mine' ? 'My tasks'
    : view.type === 'all' ? 'All tasks'
    : view.type === 'projects' ? 'Projects'
    : activeProject ? activeProject.name
    : 'Project';

  const membersProject = (membersProjectId && projectsById[membersProjectId]) || activeProject;

  return (
    <div className="shell">
      <Rail
        me={me} projects={projects} tasks={tasks} taskSummary={taskSummary} unreadCount={unreadCount} view={view}
        onView={(v) => goTo(v, 'tasks')}
        onOpenPalette={() => setPaletteOpen(true)}
        onNewTask={() => handleOpenNewTask(activeProject?.id)}
        onNewProject={() => setNewProjectOpen(true)}
        onOpenProfile={() => setProfileOpen(true)}
        onLogout={setConfirmScope}
      />

      <main className="main">
        <TopBar
          view={view}
          heading={heading}
          isProjectsView={isProjectsView}
          isInboxView={isInboxView}
          inboxFilter={inboxFilter}
          onInboxFilter={setInboxFilter}
          unreadCount={unreadCount}
          onMarkAllRead={handleMarkAllRead}
          project={activeProject}
          projectTab={projectTab}
          onProjectTab={(tab) => { setProjectTab(tab); setSelectedId(null); }}
          projectTaskCount={activeProject
            ? (typeof activeProject.totalTaskCount === 'number'
              ? activeProject.totalTaskCount
              : tasks.filter((t) => t.projectId === activeProject.id).length)
            : 0}
          showProjectSidebar={showProjectSidebar}
          onToggleProjectSidebar={() => setShowProjectSidebar((v) => !v)}
          query={query} onQuery={setQuery}
          filter={filter} onFilter={handleFilterChange}
          statusFilter={statusFilter}
          onStatusFilter={(next) => { setStatusFilter(next); setStickyTaskIds(new Set()); }}
          priorityFilter={priorityFilter}
          onPriorityFilter={setPriorityFilter}
          groupBy={effectiveGroupBy}
          onGroupBy={setGroupBy}
          sortBy={sortBy}
          onSortBy={setSortBy}
          projectRoleFilter={projectRoleFilter}
          onProjectRoleFilter={setProjectRoleFilter}
          onResetFilters={() => {
            setQuery('');
            setStatusFilter('all');
            setPriorityFilter('all');
            setStickyTaskIds(new Set());
          }}
          onNavigateProjects={() => goTo({ type: 'projects' })}
          onNewTask={() => handleOpenNewTask(activeProject?.id)}
          onNewProject={() => setNewProjectOpen(true)}
        />

        <div className={`board${!isInboxView && !isProjectsView && !isProjectOverviewOrActivity && selected ? ' with-panel' : ''}`}>
          {isInboxView ? (
            <InboxView
              notifications={notifications}
              filter={inboxFilter}
              hasMore={notifHasMore}
              loadingMore={notifLoadingMore}
              onLoadMore={handleLoadMoreNotifications}
              onOpen={handleOpenNotification}
              onToggleRead={handleToggleNotificationRead}
              onArchive={handleArchiveNotification}
            />
          ) : isProjectsView ? (
            <ProjectsView
              projects={projects}
              tasks={tasks}
              query={query}
              roleFilter={projectRoleFilter}
              onOpenProject={(projId) => goTo({ type: 'project', id: projId }, 'overview')}
              onOpenMembers={(proj) => {
                setMembersProjectId(proj.id);
                setMembersOpen(true);
              }}
              onNewProject={() => setNewProjectOpen(true)}
            />
          ) : isProjectOverviewOrActivity ? (
            <ProjectOverview
              project={activeProject}
              tasks={tasks}
              members={membersByProject[activeProject.id] || []}
              onEnsureMembers={ensureProjectMembers}
              tab={projectTab}
              showSidebar={showProjectSidebar}
              onSwitchTab={(tab) => setProjectTab(tab)}
              onQuickUpdate={quickProjectUpdate}
              onOpenMembers={(proj) => {
                setMembersProjectId(proj.id);
                setMembersOpen(true);
              }}
              onEditProject={(proj) => setEditProject(proj)}
            />
          ) : (
            <TaskList
              tasks={visible}
              projects={projects}
              membersByProject={membersByProject}
              me={me}
              groupBy={effectiveGroupBy}
              showProject={view.type !== 'project'}
              selected={selected}
              onSelect={(t) => { setSelectedId(t.id); setConflictOn(null); setInspectorSearchIntent(null); }}
              onQuickStatus={quickStatus}
              onQuickPriority={quickPriority}
              onNewTask={(defaultStatus = 'TODO') => handleOpenNewTask(activeProject?.id, defaultStatus)}
              onNewProject={() => setNewProjectOpen(true)}
              hasMore={serverSearchActive ? searchHasMore : tasksHasMore}
              loadingMore={tasksLoadingMore}
              onLoadMore={handleLoadMoreTasks}
              highlightQuery={trimmedQuery}
              emptyFor={emptyCopyFor({ query, filter, view, hasProjects: projects.length > 0 })}
            />
          )}

          {!isInboxView && !isProjectsView && !isProjectOverviewOrActivity && selected && (
            <Inspector
              task={selected}
              project={projectsById[selected.projectId]}
              me={me}
              conflict={conflictOn === selected.id}
              searchIntent={inspectorSearchIntent?.taskId === selected.id ? inspectorSearchIntent : null}
              subscribeCommentEvents={subscribeCommentEvents}
              streamReconnectTick={streamReconnectTick}
              onEnsureMembers={ensureProjectMembers}
              onConflict={(id) => setConflictOn(id)}
              onQuickStatus={quickStatus}
              onQuickPriority={quickPriority}
              onResolve={async () => {
                await reloadData();
                setConflictOn(null);
                notify('Reloaded from the server.');
              }}
              onUpdated={(updated) => {
                setTasks((all) => all.map((t) => (t.id === updated.id ? updated : t)));
                setServerSearchTasks((prev) => (prev ? prev.map((t) => (t.id === updated.id ? updated : t)) : prev));
                refreshCounts();
                notify('Task saved.');
              }}
              onDeleted={scheduleDeleteTask}
              onClose={() => { setSelectedId(null); setConflictOn(null); setInspectorSearchIntent(null); }}
            />
          )}
        </div>
      </main>

      {paletteOpen && (
        <Palette
          projects={projects}
          tasks={tasks}
          onClose={() => setPaletteOpen(false)}
          onView={goTo}
          onSelectTask={(task) => {
            setInspectorSearchIntent(null);
            setView({ type: 'project', id: task.projectId });
            setProjectTab('tasks');
            setFilter('all');
            setStatusFilter('all');
            setPriorityFilter('all');
            setConflictOn(null);
            setStickyTaskIds(new Set());
            setTasks((all) => (all.some((t) => t.id === task.id) ? all : [task, ...all]));
            setSelectedId(task.id);
            ensureProjectMembers(task.projectId);
            fetchTasksForView({ type: 'project', id: task.projectId }, { page: 0, append: false })
              .then((loaded) => {
                if (loaded && !loaded.some((t) => t.id === task.id)) {
                  setTasks((all) => (all.some((t) => t.id === task.id) ? all : [task, ...all]));
                }
              })
              .catch(() => {});
          }}
          onSelectComment={async (hit, searchQuery) => {
            let targetTask = tasks.find((t) => t.id === hit.taskId)
              || (serverSearchTasks ? serverSearchTasks.find((t) => t.id === hit.taskId) : null);
            if (!targetTask) {
              try {
                targetTask = await api.getTask(hit.taskId);
              } catch {
                notify('Could not open that task.');
                return;
              }
            }
            if (!targetTask) return;
            setView({ type: 'project', id: targetTask.projectId });
            setProjectTab('tasks');
            setFilter('all');
            setStatusFilter('all');
            setPriorityFilter('all');
            setConflictOn(null);
            setStickyTaskIds(new Set());
            setTasks((all) => (all.some((t) => t.id === targetTask.id) ? all : [targetTask, ...all]));
            setSelectedId(targetTask.id);
            setInspectorSearchIntent({
              taskId: targetTask.id,
              tab: 'comments',
              query: searchQuery,
              commentId: hit.commentId,
              seq: Date.now()
            });
            ensureProjectMembers(targetTask.projectId);
            fetchTasksForView({ type: 'project', id: targetTask.projectId }, { page: 0, append: false })
              .then((loaded) => {
                if (loaded && !loaded.some((t) => t.id === targetTask.id)) {
                  setTasks((all) => (all.some((t) => t.id === targetTask.id) ? all : [targetTask, ...all]));
                }
              })
              .catch(() => {});
          }}
          onNewTask={() => handleOpenNewTask(activeProject?.id)}
          onNewProject={() => setNewProjectOpen(true)}
          onLogout={setConfirmScope}
        />
      )}

      {newTaskOpen && (
        <NewTaskSheet
          projects={projects}
          membersByProject={membersByProject}
          onEnsureMembers={ensureProjectMembers}
          me={me}
          defaultProjectId={newTaskProjectId || activeProject?.id}
          defaultStatus={newTaskDefaultStatus}
          onClose={() => { setNewTaskOpen(false); setNewTaskProjectId(null); setNewTaskDefaultStatus('TODO'); }}
          onCreated={(created) => {
            setTasks((all) => [created, ...all]);
            setNewTaskOpen(false);
            setNewTaskProjectId(null);
            setNewTaskDefaultStatus('TODO');
            setSelectedId(created.id);
            refreshCounts();
            notify('Task created.');
          }}
        />
      )}

      {newProjectOpen && (
        <NewProjectSheet
          onClose={() => setNewProjectOpen(false)}
          onCreated={(created) => {
            setProjects((all) => [created, ...all]);
            setMembersByProject((prev) => ({
              ...prev,
              [created.id]: [{ id: me.id, username: me.username, email: me.email, role: 'MANAGER' }]
            }));
            setNewProjectOpen(false);
            setView({ type: 'project', id: created.id });
            setSelectedId(null);
            setStickyTaskIds(new Set());
            notify('Project created.');
          }}
        />
      )}

      {editProject && (
        <EditProjectSheet
          project={editProject}
          onClose={() => setEditProject(null)}
          onReload={() => reloadData()}
          onSaved={(updated) => {
            setProjects((all) => all.map((p) => (p.id === updated.id ? updated : p)));
            setEditProject(null);
            reloadData();
            notify('Project updated.');
          }}
        />
      )}

      {membersOpen && membersProject && (
        <MembersSheet
          project={membersProject}
          me={me}
          onClose={() => { setMembersOpen(false); setMembersProjectId(null); }}
          onChanged={() => {
            ensureProjectMembers(membersProject.id, { force: true });
            reloadData();
          }}
          onDeleted={scheduleDeleteProject}
        />
      )}

      {profileOpen && (
        <ProfileSheet
          me={me}
          projects={projects}
          tasks={tasks}
          taskSummary={taskSummary}
          onClose={() => setProfileOpen(false)}
          onSaved={(updatedMe) => {
            setMe(updatedMe);
            setProfileOpen(false);
            notify('Profile updated.');
          }}
        />
      )}

      {confirmScope && (
        <ConfirmSheet
          scope={confirmScope}
          onCancel={() => setConfirmScope(null)}
          onConfirm={() => doLogout(confirmScope)}
        />
      )}

      {pendingDelete ? (
        <div className="toast toast-undo" role="status" aria-live="polite">
          <span>
            Deleting {pendingDelete.type} <b>“{pendingDelete.item.title || pendingDelete.item.name}”</b>
          </span>
          <span className="toast-timer">{pendingDelete.secondsLeft}s</span>
          <button type="button" className="toast-btn" onClick={undoPendingDelete}>
            Undo
          </button>
          <span key={pendingDelete.item.id} className="toast-bar" />
        </div>
      ) : (
        toast && (
          typeof toast === 'object' && toast.actionLabel && toast.onAction ? (
            <div className="toast toast-action" role="status" aria-live="polite" onClick={toast.onAction}>
              <span>{toast.msg}</span>
              <button
                type="button"
                className="toast-btn"
                onClick={(e) => {
                  e.stopPropagation();
                  toast.onAction();
                }}
              >
                {toast.actionLabel}
              </button>
            </div>
          ) : (
            <div className="toast" role="status">{typeof toast === 'string' ? toast : toast.msg}</div>
          )
        )
      )}

      {/* Only while the data is fake. It disappears on its own when the flag flips. */}
      {!USE_LIVE_API && (
        <div className="ribbon"><i />Design prototype · mock data</div>
      )}
    </div>
  );
}

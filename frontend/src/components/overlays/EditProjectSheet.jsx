import { useState } from 'react';
import * as api from '../../api/index.js';
import { deriveKeyPrefix } from '../../lib/tasks.js';

export default function EditProjectSheet({ project, onClose, onSaved, onReload }) {
  const [form, setForm] = useState({
    name: project.name || '',
    keyPrefix: project.keyPrefix || '',
    description: project.description || '',
    priority: project.priority || 'MEDIUM',
    status: project.status || 'IN_PROGRESS',
    startDate: project.startDate || '',
    dueDate: project.dueDate || ''
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [conflict, setConflict] = useState(false);

  const set = (key) => (e) => setForm((f) => ({ ...f, [key]: e.target.value }));

  async function submit(e) {
    e.preventDefault();
    if (!form.name.trim()) {
      setError('Project name is required.');
      return;
    }
    setError(null);
    setConflict(false);
    setBusy(true);
    try {
      const updated = await api.updateProject(project.id, {
        name: form.name.trim(),
        keyPrefix: form.keyPrefix.trim() ? form.keyPrefix.trim().toUpperCase() : null,
        description: form.description.trim(),
        priority: form.priority,
        status: form.status,
        startDate: form.startDate || null,
        dueDate: form.dueDate || null,
        version: project.version
      });
      onSaved(updated);
    } catch (err) {
      if (err.conflict) {
        setConflict(true);
        setError('This project was modified elsewhere. Reload to get the latest version.');
      } else {
        setError(err.detail || 'Could not update project.');
      }
      setBusy(false);
    }
  }

  return (
    <div className="scrim center" onClick={onClose}>
      <div
        className="sheet"
        role="dialog"
        aria-modal="true"
        aria-label="Edit project"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="sheet-head">
          <h2>Edit project</h2>
          <p>Changing the key prefix updates the displayed prefix for every task in this project.</p>
        </div>

        <form onSubmit={submit}>
          <div className="sheet-body">
            {error && (
              <div className="banner warn" role="alert" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: '10px' }}>
                <span>{error}</span>
                {conflict && onReload && (
                  <button
                    type="button"
                    className="btn btn-ghost"
                    style={{ padding: '4px 9px', fontSize: '12px', flex: 'none' }}
                    onClick={() => { onReload(); onClose(); }}
                  >
                    Reload
                  </button>
                )}
              </div>
            )}

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 140px', gap: '12px' }}>
              <div className="field">
                <label htmlFor="ep-name">Name</label>
                <input id="ep-name" value={form.name} onChange={set('name')} autoFocus required />
              </div>

              <div className="field">
                <label htmlFor="ep-key">Key prefix</label>
                <input
                  id="ep-key"
                  value={form.keyPrefix}
                  maxLength={10}
                  onChange={(e) => setForm((f) => ({
                    ...f,
                    keyPrefix: e.target.value.toUpperCase().replace(/[^A-Z0-9]/g, '')
                  }))}
                  placeholder={deriveKeyPrefix(form.name)}
                />
              </div>
            </div>

            <div className="field">
              <label htmlFor="ep-desc">Description</label>
              <textarea
                id="ep-desc"
                value={form.description}
                onChange={set('description')}
                placeholder="Scope and goals of the project…"
              />
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '12px' }}>
              <div className="field">
                <label htmlFor="ep-priority">Priority</label>
                <select id="ep-priority" value={form.priority} onChange={set('priority')}>
                  <option value="LOW">Low</option>
                  <option value="MEDIUM">Medium</option>
                  <option value="HIGH">High</option>
                  <option value="URGENT">Urgent</option>
                </select>
              </div>

              <div className="field">
                <label htmlFor="ep-status">Status</label>
                <select id="ep-status" value={form.status} onChange={set('status')}>
                  <option value="PLANNED">Planned</option>
                  <option value="IN_PROGRESS">In progress</option>
                  <option value="BACKLOG">Backlog</option>
                  <option value="COMPLETED">Completed</option>
                  <option value="CANCELLED">Cancelled</option>
                </select>
              </div>
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '12px' }}>
              <div className="field" style={{ marginBottom: 0 }}>
                <label htmlFor="ep-start">Start date</label>
                <input id="ep-start" type="date" value={form.startDate} onChange={set('startDate')} />
              </div>

              <div className="field" style={{ marginBottom: 0 }}>
                <label htmlFor="ep-due">Due date</label>
                <input id="ep-due" type="date" value={form.dueDate} onChange={set('dueDate')} />
              </div>
            </div>
          </div>

          <div className="sheet-foot" style={{ justifyContent: 'space-between' }}>
            <span className="mono" style={{ alignSelf: 'center', textTransform: 'none' }}>
              v{project.version}
            </span>
            <div style={{ display: 'flex', gap: '8px' }}>
              <button type="button" className="btn btn-ghost" onClick={onClose}>Cancel</button>
              <button
                type="submit"
                className="btn btn-primary"
                style={{ width: 'auto', marginTop: 0 }}
                disabled={busy}
              >
                {busy ? 'Saving…' : 'Save project'}
              </button>
            </div>
          </div>
        </form>
      </div>
    </div>
  );
}

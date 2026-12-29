import { useEffect } from 'react';

/**
 * Centered high-clarity confirmation dialog shown before deleting a project
 * from quick-actions or the Members sheet.
 */
export default function DeleteProjectModal({ project, onCancel, onConfirm }) {
  useEffect(() => {
    const handleKey = (e) => {
      if (e.key === 'Escape') {
        e.stopPropagation();
        onCancel();
      }
    };
    document.addEventListener('keydown', handleKey);
    return () => document.removeEventListener('keydown', handleKey);
  }, [onCancel]);

  const taskCount = typeof project?.totalTaskCount === 'number' ? project.totalTaskCount : null;

  return (
    <div className="scrim center" style={{ zIndex: 70 }} onClick={onCancel}>
      <div
        className="sheet delete-account-sheet"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby="delete-project-title"
        aria-describedby="delete-project-desc"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="sheet-head delete-account-head">
          <h2 id="delete-project-title">Delete project “{project.name}”?</h2>
          <p id="delete-project-desc">
            This project and all of its tasks, comments, and activity will be removed.
            You will have a brief moment to undo after confirming.
          </p>
        </div>

        {taskCount !== null && taskCount > 0 && (
          <div className="sheet-body delete-account-body">
            <div className="banner warn" style={{ margin: 0 }}>
              This project currently has <b>{taskCount}</b> {taskCount === 1 ? 'task' : 'tasks'}.
            </div>
          </div>
        )}

        <div className="sheet-foot delete-account-foot">
          <button
            type="button"
            className="btn btn-ghost"
            style={{ padding: '11px 18px', fontSize: '14px' }}
            onClick={onCancel}
          >
            Cancel
          </button>
          <button
            type="button"
            className="btn btn-danger-solid"
            autoFocus
            onClick={() => onConfirm(project)}
          >
            Delete project
          </button>
        </div>
      </div>
    </div>
  );
}

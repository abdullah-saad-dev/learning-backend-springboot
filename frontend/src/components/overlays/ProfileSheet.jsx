import { useState, useRef, useEffect } from 'react';
import * as api from '../../api/index.js';
import { initials } from '../../lib/roles.js';
import { fmtDate } from '../../lib/dates.js';
import DeleteAccountModal from './DeleteAccountModal.jsx';

/**
 * Downscales and center-crops an uploaded image file onto a 256×256 canvas
 * and returns a compact JPEG Blob ready for multipart upload to POST /auth/me/avatar.
 */
function resizeImageToJpegBlob(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error('Could not read image file.'));
    reader.onload = () => {
      const img = new Image();
      img.onerror = () => reject(new Error('Invalid image file.'));
      img.onload = () => {
        const size = 256;
        const canvas = document.createElement('canvas');
        canvas.width = size;
        canvas.height = size;
        const ctx = canvas.getContext('2d');
        const minSide = Math.min(img.width, img.height);
        const sx = (img.width - minSide) / 2;
        const sy = (img.height - minSide) / 2;
        ctx.fillStyle = '#ffffff';
        ctx.fillRect(0, 0, size, size);
        ctx.drawImage(img, sx, sy, minSide, minSide, 0, 0, size, size);
        canvas.toBlob(
          (blob) => (blob ? resolve(blob) : reject(new Error('Could not encode image.'))),
          'image/jpeg',
          0.86
        );
      };
      img.src = reader.result;
    };
    reader.readAsDataURL(file);
  });
}

export default function ProfileSheet({ me, projects, tasks, taskSummary, onClose, onSaved, onDeleted }) {
  const [editing, setEditing] = useState(false);
  const [confirmDeleteOpen, setConfirmDeleteOpen] = useState(false);
  const [username, setUsername] = useState(me.username || '');
  const [bio, setBio] = useState(me.bio || '');
  const [previewUrl, setPreviewUrl] = useState(me.avatarUrl || '');
  const [pendingBlob, setPendingBlob] = useState(null);
  const [avatarAction, setAvatarAction] = useState('keep'); // 'keep' | 'upload' | 'remove'
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const fileInputRef = useRef(null);
  const objectUrlRef = useRef(null);

  useEffect(() => {
    return () => {
      if (objectUrlRef.current) {
        URL.revokeObjectURL(objectUrlRef.current);
      }
    };
  }, []);

  const ledCount = projects.filter((p) => p.role === 'LEADER' || p.role === 'MANAGER').length;
  const memberCount = projects.length - ledCount;
  const myOpenTasks = typeof taskSummary?.openMine === 'number'
    ? taskSummary.openMine
    : tasks.filter((t) => t.assigneeId === me.id && !t.done).length;
  const myDoneTasks = typeof taskSummary?.doneMine === 'number'
    ? taskSummary.doneMine
    : tasks.filter((t) => t.assigneeId === me.id && t.done).length;

  function revokePreviousPreview() {
    if (objectUrlRef.current) {
      URL.revokeObjectURL(objectUrlRef.current);
      objectUrlRef.current = null;
    }
  }

  function resetDraft() {
    revokePreviousPreview();
    setUsername(me.username || '');
    setBio(me.bio || '');
    setPreviewUrl(me.avatarUrl || '');
    setPendingBlob(null);
    setAvatarAction('keep');
    setError(null);
  }

  function handleCancelEdit() {
    resetDraft();
    setEditing(false);
  }

  async function handleFileSelect(e) {
    const file = e.target.files?.[0];
    if (!file) return;
    if (!file.type.startsWith('image/')) {
      setError('Please select a valid image file (PNG, JPG, WebP).');
      return;
    }
    setError(null);
    try {
      const blob = await resizeImageToJpegBlob(file);
      revokePreviousPreview();
      const nextPreview = URL.createObjectURL(blob);
      objectUrlRef.current = nextPreview;
      setPendingBlob(blob);
      setPreviewUrl(nextPreview);
      setAvatarAction('upload');
    } catch (err) {
      setError(err.message || 'Could not process image.');
    } finally {
      e.target.value = '';
    }
  }

  function handleRemovePhoto() {
    revokePreviousPreview();
    setPendingBlob(null);
    setPreviewUrl('');
    setAvatarAction(me.avatarUrl ? 'remove' : 'keep');
  }

  async function handleSubmit(e) {
    e.preventDefault();
    if (!username.trim()) {
      setError('Display name cannot be blank.');
      return;
    }
    setError(null);
    setBusy(true);
    try {
      let updated = await api.updateProfile({
        username: username.trim(),
        bio: bio.trim() || null
      });
      if (avatarAction === 'upload' && pendingBlob) {
        updated = await api.uploadAvatar(pendingBlob);
      } else if (avatarAction === 'remove') {
        updated = await api.deleteAvatar();
      }
      setEditing(false);
      onSaved(updated);
    } catch (err) {
      setError(err.detail || 'Could not save profile changes.');
      setBusy(false);
    }
  }

  return (
    <>
      <div className="scrim center" onClick={onClose}>
        <div
          className="sheet"
          style={{ maxWidth: '500px' }}
          role="dialog"
          aria-modal="true"
          aria-label="Profile details"
          onClick={(e) => e.stopPropagation()}
        >
          <div className="sheet-head">
            <h2>Profile details</h2>
          </div>

          <form onSubmit={handleSubmit}>
            <div className="sheet-body" style={{ maxHeight: '62vh' }}>
              {error && <div className="banner warn" role="alert">{error}</div>}

              <div className="profile-hero">
                <div className="profile-avatar-lg">
                  {previewUrl ? (
                    <img src={previewUrl} alt={username || me.username} />
                  ) : (
                    <span>{initials(username || me.username)}</span>
                  )}
                </div>

                <div className="profile-photo-actions">
                  <div style={{ fontWeight: 500, fontSize: '14px' }}>
                    {editing ? (username || me.username) : me.username}
                  </div>
                  <div style={{ fontSize: '12px', color: 'var(--txt-mute)', marginBottom: editing ? '8px' : 0 }}>
                    {me.email}
                  </div>
                  {editing && (
                    <div style={{ display: 'flex', gap: '8px', flexWrap: 'wrap' }}>
                      <input
                        ref={fileInputRef}
                        type="file"
                        accept="image/*"
                        hidden
                        onChange={handleFileSelect}
                      />
                      <button
                        type="button"
                        className="btn btn-cta"
                        style={{ padding: '6px 11px', fontSize: '12px' }}
                        onClick={() => fileInputRef.current?.click()}
                      >
                        {previewUrl ? 'Change photo' : '+ Upload photo'}
                      </button>
                      {previewUrl && (
                        <button
                          type="button"
                          className="btn btn-danger"
                          style={{ padding: '6px 11px', fontSize: '12px' }}
                          onClick={handleRemovePhoto}
                        >
                          Remove photo
                        </button>
                      )}
                    </div>
                  )}
                </div>
              </div>

              {editing ? (
                <>
                  <div className="field">
                    <label htmlFor="prof-username">Display name</label>
                    <input
                      id="prof-username"
                      value={username}
                      maxLength={30}
                      onChange={(e) => setUsername(e.target.value)}
                      required
                    />
                  </div>

                  <div className="field">
                    <label htmlFor="prof-bio">Bio / Role title</label>
                    <textarea
                      id="prof-bio"
                      value={bio}
                      maxLength={500}
                      onChange={(e) => setBio(e.target.value)}
                      placeholder="e.g. Backend Engineer · Leading platform architecture"
                      style={{ minHeight: '68px' }}
                    />
                  </div>
                </>
              ) : (
                <div className="field">
                  <label>Bio / Role title</label>
                  <div className={`profile-bio-readonly${me.bio ? '' : ' empty'}`}>
                    {me.bio || 'No bio added yet.'}
                  </div>
                </div>
              )}

              <div className="profile-meta-box">
                <span className="mono" style={{ display: 'block', marginBottom: '8px' }}>
                  Account & workspace summary
                </span>
                <dl className="kv" style={{ fontSize: '12.5px' }}>
                  <dt>Email</dt>
                  <dd>{me.email}</dd>

                  {me.createdAt && (
                    <>
                      <dt>Joined</dt>
                      <dd className="mono" style={{ textTransform: 'none' }}>{fmtDate(me.createdAt)}</dd>
                    </>
                  )}

                  <dt>Projects</dt>
                  <dd>{ledCount} led · {memberCount} member</dd>

                  <dt>My tasks</dt>
                  <dd>{myOpenTasks} open · {myDoneTasks} completed</dd>
                </dl>
              </div>
            </div>

            {editing ? (
              <div className="sheet-foot">
                <button type="button" className="btn btn-ghost" onClick={handleCancelEdit} disabled={busy}>
                  Cancel
                </button>
                <button
                  type="submit"
                  className="btn btn-primary"
                  style={{ width: 'auto', marginTop: 0 }}
                  disabled={busy}
                >
                  {busy ? 'Saving…' : 'Save profile'}
                </button>
              </div>
            ) : (
              <div className="sheet-foot" style={{ justifyContent: 'space-between' }}>
                <button
                  type="button"
                  className="btn btn-danger"
                  onClick={() => setConfirmDeleteOpen(true)}
                >
                  Delete account
                </button>
                <div style={{ display: 'flex', gap: '9px' }}>
                  <button type="button" className="btn btn-ghost" onClick={onClose}>
                    Close
                  </button>
                  <button
                    type="button"
                    className="btn btn-primary"
                    style={{ width: 'auto', marginTop: 0 }}
                    onClick={() => setEditing(true)}
                  >
                    Edit profile
                  </button>
                </div>
              </div>
            )}
          </form>
        </div>
      </div>

      {confirmDeleteOpen && (
        <DeleteAccountModal
          onCancel={() => setConfirmDeleteOpen(false)}
          onDeleted={() => {
            setConfirmDeleteOpen(false);
            onDeleted();
          }}
        />
      )}
    </>
  );
}

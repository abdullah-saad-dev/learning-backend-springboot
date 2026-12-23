import { useState, useEffect, useRef } from 'react';
import { initials } from '../../lib/roles.js';
import { ChevronDownIcon } from '../Icon.jsx';

/**
 * Compact workspace & account switcher anchored at the top of the rail.
 */
export default function AccountMenu({ me, onOpenProfile, onLogout }) {
  const [open, setOpen] = useState(false);
  const ref = useRef(null);

  useEffect(() => {
    if (!open) return;
    const away = (e) => { if (ref.current && !ref.current.contains(e.target)) setOpen(false); };
    const esc = (e) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', away);
    document.addEventListener('keydown', esc);
    return () => {
      document.removeEventListener('mousedown', away);
      document.removeEventListener('keydown', esc);
    };
  }, [open]);

  const pick = (fn) => () => { setOpen(false); fn(); };

  return (
    <div className="acct-wrap" ref={ref}>
      <button
        type="button"
        className="acct-btn"
        onClick={() => setOpen((v) => !v)}
        aria-haspopup="menu"
        aria-expanded={open}
      >
        <span className="acct-avatar">
          {me.avatarUrl ? (
            <img src={me.avatarUrl} alt={me.username} />
          ) : (
            initials(me.username)
          )}
        </span>
        <span className="acct-name">{me.username}</span>
        <ChevronDownIcon size={11} />
      </button>

      {open && (
        <div className="acct-menu" role="menu">
          <div className="acct-menu-id">
            <b>{me.username}</b>
            <span>{me.email}</span>
          </div>
          <hr />
          {onOpenProfile && (
            <>
              <button type="button" role="menuitem" onClick={pick(onOpenProfile)}>
                Profile &amp; photo
              </button>
              <hr />
            </>
          )}
          <button type="button" role="menuitem" className="danger" onClick={pick(() => onLogout('this'))}>
            Log out of this device
          </button>
          <button type="button" role="menuitem" className="danger" onClick={pick(() => onLogout('all'))}>
            Log out of all devices
          </button>
        </div>
      )}
    </div>
  );
}

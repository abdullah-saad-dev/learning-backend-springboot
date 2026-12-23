import { useState, useEffect, useRef, useLayoutEffect } from 'react';
import { CheckIcon } from '../Icon.jsx';

/**
 * Viewport-aware fixed popover menu for 1-click inline status/priority/assignee updates.
 * Renders at position: fixed so overflow-y scroll containers never clip it.
 */
export default function QuickMenu({
  trigger,
  items,
  header,
  width = 188,
  onSelect,
  disabled = false,
  align = 'left',
  ariaLabel = 'Menu'
}) {
  const [open, setOpen] = useState(false);
  const [pos, setPos] = useState({ top: 0, left: 0 });
  const triggerRef = useRef(null);
  const menuRef = useRef(null);

  useLayoutEffect(() => {
    if (!open || !triggerRef.current) return;
    const rect = triggerRef.current.getBoundingClientRect();
    const estimatedHeight = Math.min(items.length * 32 + (header ? 36 : 12), 290);
    const spaceBelow = window.innerHeight - rect.bottom;
    const flip = spaceBelow < estimatedHeight + 12 && rect.top > estimatedHeight;
    let left = align === 'right' ? rect.right - width : rect.left;
    left = Math.max(8, Math.min(left, window.innerWidth - width - 8));
    const top = flip ? Math.max(8, rect.top - estimatedHeight - 6) : rect.bottom + 6;
    setPos({ top, left });
  }, [open, items.length, header, width, align]);

  useEffect(() => {
    if (!open) return;
    const handleOutside = (e) => {
      if (
        menuRef.current && !menuRef.current.contains(e.target)
        && triggerRef.current && !triggerRef.current.contains(e.target)
      ) {
        setOpen(false);
      }
    };
    const handleKey = (e) => {
      if (e.key === 'Escape') {
        e.stopPropagation();
        setOpen(false);
      }
    };
    const handleClose = () => setOpen(false);
    document.addEventListener('mousedown', handleOutside);
    document.addEventListener('keydown', handleKey, true);
    window.addEventListener('resize', handleClose);
    window.addEventListener('scroll', handleClose, true);
    return () => {
      document.removeEventListener('mousedown', handleOutside);
      document.removeEventListener('keydown', handleKey, true);
      window.removeEventListener('resize', handleClose);
      window.removeEventListener('scroll', handleClose, true);
    };
  }, [open]);

  function toggle(e) {
    e.stopPropagation();
    if (disabled) return;
    setOpen((v) => !v);
  }

  return (
    <span className="qmenu-anchor" onClick={(e) => e.stopPropagation()}>
      <button
        ref={triggerRef}
        type="button"
        className="qmenu-trigger"
        disabled={disabled}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label={ariaLabel}
        onClick={toggle}
      >
        {typeof trigger === 'function' ? trigger(open) : trigger}
      </button>

      {open && (
        <div
          ref={menuRef}
          className="qmenu"
          role="menu"
          aria-label={ariaLabel}
          style={{ top: `${pos.top}px`, left: `${pos.left}px`, width: `${width}px` }}
          onClick={(e) => e.stopPropagation()}
        >
          {header && <div className="qmenu-head">{header}</div>}
          {items.map((item) => (
            <button
              key={item.value}
              type="button"
              role="menuitem"
              className={`qmenu-item${item.active ? ' active' : ''}`}
              onClick={(e) => {
                e.stopPropagation();
                setOpen(false);
                if (!item.active) onSelect(item.value);
              }}
            >
              {item.icon ? (
                <span className="qmenu-icon">{item.icon}</span>
              ) : item.dotClass ? (
                <i className={`qmenu-dot ${item.dotClass}`} />
              ) : null}
              <span className="qmenu-label">{item.label}</span>
              {item.active && (
                <span className="qmenu-check" aria-hidden="true">
                  <CheckIcon color="var(--txt)" />
                </span>
              )}
            </button>
          ))}
        </div>
      )}
    </span>
  );
}

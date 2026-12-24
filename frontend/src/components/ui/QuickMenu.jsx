import { useState, useEffect, useRef, useLayoutEffect, useCallback } from 'react';
import { createPortal } from 'react-dom';
import { CheckIcon } from '../Icon.jsx';

/**
 * Viewport-aware portaled menu for 1-click inline and form-field selection.
 * Renders in document.body so ancestor overflow/transform rules never clip it.
 */
export default function QuickMenu({
  trigger,
  items,
  header,
  width = 188,
  matchTriggerWidth = false,
  onSelect,
  disabled = false,
  align = 'left',
  ariaLabel = 'Menu'
}) {
  const [open, setOpen] = useState(false);
  const [pos, setPos] = useState({ top: 0, left: 0, width });
  const triggerRef = useRef(null);
  const menuRef = useRef(null);

  const computePos = useCallback((rect, menuHeight) => {
    const resolvedWidth = matchTriggerWidth ? Math.max(rect.width, width) : width;
    const spaceBelow = window.innerHeight - rect.bottom;
    const flip = spaceBelow < menuHeight + 12 && rect.top > menuHeight;
    let left = align === 'right' ? rect.right - resolvedWidth : rect.left;
    left = Math.max(8, Math.min(left, window.innerWidth - resolvedWidth - 8));
    const top = flip
      ? Math.max(8, rect.top - menuHeight - 6)
      : Math.max(8, Math.min(rect.bottom + 6, window.innerHeight - menuHeight - 8));
    return { top, left, width: resolvedWidth };
  }, [matchTriggerWidth, width, align]);

  useLayoutEffect(() => {
    if (!open || !triggerRef.current || !menuRef.current) return;
    const rect = triggerRef.current.getBoundingClientRect();
    const measuredHeight = menuRef.current.offsetHeight || 0;
    const next = computePos(rect, measuredHeight);
    setPos((prev) => (
      prev.top === next.top && prev.left === next.left && prev.width === next.width
        ? prev
        : next
    ));
  }, [open, items.length, header, computePos]);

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
    const handleClose = (e) => {
      // Allow scrolling inside the popover itself when the list overflows max-height.
      if (e?.type === 'scroll' && menuRef.current && menuRef.current.contains(e.target)) {
        return;
      }
      setOpen(false);
    };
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
    if (!open && triggerRef.current) {
      const rect = triggerRef.current.getBoundingClientRect();
      const estimatedHeight = Math.min(items.length * 34 + (header ? 34 : 12), 240);
      setPos(computePos(rect, estimatedHeight));
      setOpen(true);
    } else {
      setOpen(false);
    }
  }

  return (
    <span
      className={`qmenu-anchor${matchTriggerWidth ? ' block' : ''}`}
      onClick={(e) => e.stopPropagation()}
    >
      <button
        ref={triggerRef}
        type="button"
        className={`qmenu-trigger${matchTriggerWidth ? ' block' : ''}`}
        disabled={disabled}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label={ariaLabel}
        onClick={toggle}
      >
        {typeof trigger === 'function' ? trigger(open) : trigger}
      </button>

      {open && createPortal(
        <div
          ref={menuRef}
          className="qmenu"
          role="menu"
          aria-label={ariaLabel}
          style={{ top: `${pos.top}px`, left: `${pos.left}px`, width: `${pos.width}px` }}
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
              <span className="qmenu-label">
                <span>{item.label}</span>
                {item.sub && <span className="qmenu-sub">{item.sub}</span>}
              </span>
              {item.active && (
                <span className="qmenu-check" aria-hidden="true">
                  <CheckIcon color="var(--txt)" />
                </span>
              )}
            </button>
          ))}
        </div>,
        document.body
      )}
    </span>
  );
}

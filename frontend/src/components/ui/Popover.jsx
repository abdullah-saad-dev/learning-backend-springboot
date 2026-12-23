import { useState, useEffect, useRef, useLayoutEffect } from 'react';

/**
 * Generic viewport-aware dark popover for multi-section toolbar controls (Filter, Display).
 */
export default function Popover({
  trigger,
  children,
  align = 'right',
  width = 248,
  ariaLabel = 'Options'
}) {
  const [open, setOpen] = useState(false);
  const [pos, setPos] = useState({ top: 0, left: 0 });
  const triggerRef = useRef(null);
  const panelRef = useRef(null);

  useLayoutEffect(() => {
    if (!open || !triggerRef.current) return;
    const rect = triggerRef.current.getBoundingClientRect();
    let left = align === 'right' ? rect.right - width : rect.left;
    left = Math.max(8, Math.min(left, window.innerWidth - width - 8));
    const top = Math.min(rect.bottom + 6, window.innerHeight - 260);
    setPos({ top: Math.max(8, top), left });
  }, [open, align, width]);

  useEffect(() => {
    if (!open) return;
    const handleOutside = (e) => {
      if (
        panelRef.current && !panelRef.current.contains(e.target)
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
    document.addEventListener('mousedown', handleOutside);
    document.addEventListener('keydown', handleKey, true);
    return () => {
      document.removeEventListener('mousedown', handleOutside);
      document.removeEventListener('keydown', handleKey, true);
    };
  }, [open]);

  return (
    <span className="qmenu-anchor">
      <button
        ref={triggerRef}
        type="button"
        className="qmenu-trigger"
        aria-expanded={open}
        aria-label={ariaLabel}
        onClick={(e) => {
          e.stopPropagation();
          setOpen((v) => !v);
        }}
      >
        {typeof trigger === 'function' ? trigger(open) : trigger}
      </button>

      {open && (
        <div
          ref={panelRef}
          className="popover-panel"
          style={{ top: `${pos.top}px`, left: `${pos.left}px`, width: `${width}px` }}
          onClick={(e) => e.stopPropagation()}
        >
          {typeof children === 'function' ? children(() => setOpen(false)) : children}
        </div>
      )}
    </span>
  );
}

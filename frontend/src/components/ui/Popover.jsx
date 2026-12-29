import { useState, useEffect, useRef, useLayoutEffect, useCallback } from 'react';
import { createPortal } from 'react-dom';

/**
 * Generic viewport-aware dark popover for multi-section toolbar controls (Filter, Display).
 * Portals to document.body so ancestor overflow/transform rules never clip it.
 */
export default function Popover({
  trigger,
  children,
  align = 'right',
  width = 248,
  ariaLabel = 'Options',
  onOpenChange
}) {
  const [open, setOpen] = useState(false);
  const [pos, setPos] = useState({ top: 0, left: 0 });
  const triggerRef = useRef(null);
  const panelRef = useRef(null);

  const setOpenState = useCallback((next) => {
    setOpen(next);
    onOpenChange?.(next);
  }, [onOpenChange]);

  const computePos = useCallback((rect, panelHeight) => {
    let left = align === 'right' ? rect.right - width : rect.left;
    left = Math.max(8, Math.min(left, window.innerWidth - width - 8));
    const spaceBelow = window.innerHeight - rect.bottom;
    const flip = spaceBelow < panelHeight + 12 && rect.top > panelHeight;
    const top = flip
      ? Math.max(8, rect.top - panelHeight - 6)
      : Math.max(8, Math.min(rect.bottom + 6, window.innerHeight - panelHeight - 8));
    return { top, left };
  }, [align, width]);

  useLayoutEffect(() => {
    if (!open || !triggerRef.current || !panelRef.current) return;
    const rect = triggerRef.current.getBoundingClientRect();
    const measuredHeight = panelRef.current.offsetHeight || 220;
    const next = computePos(rect, measuredHeight);
    setPos((prev) => (prev.top === next.top && prev.left === next.left ? prev : next));
  }, [open, computePos]);

  useEffect(() => {
    if (!open) return;
    const handleOutside = (e) => {
      if (
        panelRef.current && !panelRef.current.contains(e.target)
        && triggerRef.current && !triggerRef.current.contains(e.target)
      ) {
        setOpenState(false);
      }
    };
    const handleKey = (e) => {
      if (e.key === 'Escape') {
        e.stopPropagation();
        setOpenState(false);
      }
    };
    const handleClose = (e) => {
      if (e?.type === 'scroll' && panelRef.current && panelRef.current.contains(e.target)) {
        return;
      }
      setOpenState(false);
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
  }, [open, setOpenState]);

  function toggle(e) {
    e.stopPropagation();
    if (!open && triggerRef.current) {
      setPos(computePos(triggerRef.current.getBoundingClientRect(), 220));
      setOpenState(true);
    } else {
      setOpenState(false);
    }
  }

  return (
    <span className="qmenu-anchor">
      <button
        ref={triggerRef}
        type="button"
        className="qmenu-trigger"
        aria-expanded={open}
        aria-label={ariaLabel}
        onClick={toggle}
      >
        {typeof trigger === 'function' ? trigger(open) : trigger}
      </button>

      {open && createPortal(
        <div
          ref={panelRef}
          className="popover-panel"
          style={{ top: `${pos.top}px`, left: `${pos.left}px`, width: `${width}px` }}
          onClick={(e) => e.stopPropagation()}
        >
          {typeof children === 'function' ? children(() => setOpenState(false)) : children}
        </div>,
        document.body
      )}
    </span>
  );
}

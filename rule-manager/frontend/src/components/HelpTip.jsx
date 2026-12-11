import React from 'react';
import { HelpCircle } from 'lucide-react';

/** Compact inline '?' contextual help popover, dismissible on Escape or outside click. */
export default function HelpTip({ title, text, examples }) {
  const [open, setOpen] = React.useState(false);
  const boxRef = React.useRef(null);

  React.useEffect(() => {
    if (!open) return undefined;
    const onDown = (e) => {
      if (boxRef.current && !boxRef.current.contains(e.target)) setOpen(false);
    };
    const onKey = (e) => {
      if (e.key === 'Escape') setOpen(false);
    };
    document.addEventListener('mousedown', onDown);
    window.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDown);
      window.removeEventListener('keydown', onKey);
    };
  }, [open]);

  return (
    <span ref={boxRef} style={{ position: 'relative', display: 'inline-flex', alignItems: 'center' }}>
      <button
        type="button"
        aria-label={title || 'Help'}
        aria-expanded={open}
        onClick={(e) => { e.preventDefault(); e.stopPropagation(); setOpen((o) => !o); }}
        style={{
          background: 'transparent', border: 'none', padding: 2, cursor: 'pointer',
          color: 'var(--rm-muted)', display: 'inline-flex', alignItems: 'center'
        }}
      >
        <HelpCircle size={13} />
      </button>
      {open && (
        <div
          role="dialog"
          style={{
            position: 'absolute', top: '100%', left: 0, zIndex: 50, marginTop: 4,
            width: 280, padding: '10px 12px', borderRadius: 6,
            background: 'var(--rm-surface)', border: '1px solid var(--rm-border-strong)',
            boxShadow: '0 8px 24px rgba(0,0,0,0.18)', fontSize: 12, lineHeight: 1.45,
            color: 'var(--rm-text)', fontWeight: 400, textTransform: 'none', letterSpacing: 'normal'
          }}
        >
          {title && <div style={{ fontWeight: 600, marginBottom: 4 }}>{title}</div>}
          <div style={{ color: 'var(--rm-muted)' }}>{text}</div>
          {examples?.length > 0 && (
            <div style={{ marginTop: 6, display: 'flex', flexDirection: 'column', gap: 3 }}>
              {examples.map((ex, idx) => (
                <div key={idx} className="rm-mono" style={{ fontSize: 11, color: 'var(--rm-text)' }}>
                  {ex}
                </div>
              ))}
            </div>
          )}
        </div>
      )}
    </span>
  );
}

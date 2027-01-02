import React from 'react';

export default function ToastHost({ toasts }) {
  return (
    <div className="toast-host" aria-live="polite">
      {toasts.map((t) => (
        <div key={t.id} className={'toast ' + (t.kind || 'ok')}>{t.msg}</div>
      ))}
    </div>
  );
}

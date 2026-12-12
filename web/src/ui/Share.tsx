import { useEffect, useRef, useState } from 'react';
import { Action } from './common';

/** A link still works if both the share sheet and clipboard are unavailable. */
export function Share({ title, hash, label = 'Share' }: { title: string; hash: string; label?: string }) {
  const [state, setState] = useState<'idle' | 'copied' | 'manual'>('idle');
  const field = useRef<HTMLInputElement>(null);
  const url = location.origin + '/' + hash;
  useEffect(() => {
    if (state === 'copied') {
      const timer = setTimeout(() => setState('idle'), 2500);
      return () => clearTimeout(timer);
    }
    if (state === 'manual') field.current?.select();
  }, [state]);

  const share = async () => {
    if (navigator.share) {
      try {
        await navigator.share({title, url});
        return;
      } catch (error) {
        if (error instanceof DOMException && error.name === 'AbortError') return;
      }
    }
    try {
      await navigator.clipboard.writeText(url);
      setState('copied');
    } catch {
      setState('manual');
    }
  };

  if (state === 'manual') return <div className="share-manual">
    <input ref={field} readOnly aria-label="Link to copy" value={url} onFocus={e => e.target.select()} />
    <Action onClick={() => setState('idle')}>Done</Action>
  </div>;
  return <Action icon={state === 'copied' ? 'check' : 'share'} onClick={share}>
    <span aria-live="polite">{state === 'copied' ? 'Link copied' : label}</span>
  </Action>;
}

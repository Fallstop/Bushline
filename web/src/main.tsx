import { observeHistory } from './state/history';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';
import './fonts.css';
import './styles.css';
import './ui/app.css';
import './ui/planner.css';

try { observeHistory(); } catch { /* The in-app sheet controls work without history. */ }

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);

// public/sw.js, for starting offline next time; registered once the first load has settled.
if (import.meta.env.PROD && 'serviceWorker' in navigator) {
  addEventListener('load', () => setTimeout(() => navigator.serviceWorker.register('/sw.js').catch(() => {}), 5000), { once: true });
}

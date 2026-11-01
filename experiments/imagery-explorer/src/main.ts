import '@fontsource/b612/latin-400.css';
import '@fontsource/b612/latin-700.css';
import '@fontsource/b612-mono/latin-400.css';
import '@fontsource/b612-mono/latin-700.css';
import './styles/tokens.css';
import './styles/stage.css';
import './styles/chrome.css';
import './styles/panels.css';
import { isFailure, loadBenchmark } from './data/load';
import { App } from './app';

const notice = document.querySelector<HTMLElement>('#notice')!;
const root = document.querySelector<HTMLElement>('#app')!;

function show(title: string, detail: string, kind: 'loading' | 'error'): void {
  root.dataset.state = kind;
  notice.setAttribute('role', kind === 'error' ? 'alert' : 'status');
  notice.replaceChildren();
  const t = document.createElement('p');
  t.className = 'notice-t';
  t.textContent = title;
  const d = document.createElement('p');
  d.className = 'notice-d';
  d.textContent = detail;
  notice.append(t, d);
  if (kind === 'error') {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'pbtn';
    btn.textContent = 'Reload';
    btn.addEventListener('click', () => location.reload());
    notice.append(btn);
  }
}

async function start(): Promise<void> {
  show('Loading benchmark', 'Reading benchmark.json. Imagery tiles load only for the area in view.', 'loading');
  try {
    const result = await loadBenchmark();
    if (isFailure(result)) {
      show(result.title, result.detail, 'error');
      return;
    }
    notice.replaceChildren();
    (window as unknown as { lab: App }).lab = new App(result);
  } catch (e) {
    show('The viewer failed to start', e instanceof Error ? e.message : String(e), 'error');
  }
}

void start();

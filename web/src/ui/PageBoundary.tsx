// A page that fails to render shows a short note in the sheet instead of blanking the whole app.
// The page wrapper is keyed by the page, so the next page starts clean.

import { Component, type ReactNode } from 'react';
import { useApp } from '../state/store';
import { PageHeader } from './common';

export class PageBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  componentDidCatch(error: unknown) {
    console.error('page', error);
  }

  render() {
    if (!this.state.failed) return this.props.children;
    return (
      <div>
        <PageHeader title="Can’t show this page" meta="Something in its data could not be shown." />
        <div className="actions">
          <button className="action" onClick={() => useApp.getState().home()}>
            Back to the map
          </button>
        </div>
      </div>
    );
  }
}

import { useEffect, useState } from 'react';
import { runsApp, type Device } from '../lib/android';
import { useWalk } from '../recording/store';
import { useApp } from '../state/store';
import { Icon } from './icons';

const suited = runsApp(navigator as Device);

/** One line in the open home sheet, never over the map, until it is dismissed. */
export function AppHint() {
  const wanted = useApp((s) => s.appHint);
  // Leaving the page pauses a recording.
  const walking = useWalk((s) => !!s.head);
  const [fits, setFits] = useState(false);
  useEffect(() => { void suited.then(setFits); }, []);
  if (!wanted || !fits || walking) return null;
  return <div className="app-hint">
    <a href="/download"><img src="/icon.svg" alt="" width={32} height={32} />Get Bushline for Android</a>
    <button onClick={() => useApp.setState({ appHint: false })} aria-label="Don’t show this again"><Icon name="close" size={17} /></button>
  </div>;
}

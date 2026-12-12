import { create } from 'zustand';
import { frame, locate, stopLocating, useMap } from '../map/controller';
import { useApp } from '../state/store';
import { useLibrary } from './library';
import type { Track } from './model';
import { clipCourse, courses, progress, suggestedCourse, type Course, type Match, type Progress } from './progress';

export interface Session {
  id: string;
  name: string;
  guideId?: string;
  sections: Course[];
  index: number;
  course: Course;
  from: number;
  to: number;
  reverse: boolean;
  active: boolean;
  reading?: Progress;
  select: (index: number) => void;
  trim: (from: number, to: number) => void;
  begin: () => void;
  reacquire: () => void;
  end: () => void;
}

export const useFollow = create<{ session?: Session }>(() => ({}));

/** Looking at a layer or a hut must not discard the selected section. A preview
 * can use a fix already on the map, but only starting a walk can request one. */
export function followRoute(track: Track, origin: 'library' | 'guide' = 'library') {
  const { id, name } = track, sections = courses(track.legs, track.points);
  if (!sections.length) return;
  useFollow.getState().session?.end();
  if (useApp.getState().stack.some(p => p.page === 'follow')) {
    useApp.setState(s => ({ stack: s.stack.filter(p => p.page !== 'follow') }));
  }
  const { index, reverse } = suggestedCourse(sections, useMap.getState().position ?? undefined, Date.now());
  const course = sections[index];
  let anchor: Match | undefined;
  let ownsWatch = false, wasCentred = false;
  const current = () => {
    const { session } = useFollow.getState();
    return session?.sections === sections ? session : undefined;
  };
  function fix() {
    const session = current();
    if (!session?.active) return;
    const { position } = useMap.getState();
    const reading = position ? progress(session.course, position, Date.now(), anchor) : undefined;
    if (reading?.status === 'matched') anchor = reading.match;
    useFollow.setState({ session: { ...session, reading } });
  }
  function choose(index: number, from: number, to: number) {
    const session = current();
    if (!session || !sections[index]) return;
    const course = clipCourse(sections[index], from, to);
    useFollow.setState({ session: { ...session, index, course, from, to, reading: undefined } });
    useApp.getState().setDetent('peek');
    frame(course.bounds, 15, 58);
    reacquire();
  }
  function select(index: number) {
    if (sections[index]) choose(index, 0, sections[index].length);
  }
  function trim(from: number, to: number) {
    const session = current();
    if (session && !session.active) choose(session.index, from, to);
  }
  function reacquire() {
    anchor = undefined;
    fix();
  }
  function begin() {
    const session = current();
    if (!session || session.active) return;
    const { locating, following } = useMap.getState();
    ownsWatch = !locating;
    wasCentred = !!following;
    useFollow.setState({ session: { ...session, active: true } });
    useApp.getState().setDetent('peek');
    if (!following) locate();
    fix();
  }
  function end() {
    const session = current();
    if (!session) return;
    offMap();
    offLibrary?.();
    offStack();
    useFollow.setState({ session: undefined });
    if (ownsWatch) stopLocating();
    else if (session.active && !wasCentred) useMap.setState({ following: false });
  }
  const offStack = useApp.subscribe(({ stack }, old) => {
    if (stack !== old.stack && !stack.some(p => p.page === 'follow' && p.id === id)) end();
  });
  const offLibrary = origin === 'library' ? useLibrary.subscribe(({ opened }) => {
    if (opened?.id !== id || opened.updated !== track.updated) end();
  }) : undefined;
  const offMap = useMap.subscribe(({ position }, previous) => {
    if (position !== previous.position) fix();
  });
  useFollow.setState({ session: { id, name, guideId: track.guideId, sections, index, course, from: 0, to: course.length,
    reverse, active: false, select, trim, begin, reacquire, end } });
  useApp.getState().open({ page: 'follow', id }, 'peek');
  frame(course.bounds, 15, 58);
}

export function reverseDirection() {
  const { session } = useFollow.getState();
  if (session) useFollow.setState({ session: { ...session, reverse: !session.reverse } });
}

import type { Benchmark, Section, SideSource } from '../data/types';
import { resultFor } from '../data/model';
import * as f from '../data/format';
import type { SideStatus } from '../view/side';
import type { Side } from '../state';
import { chevron, h } from './dom';

/**
 * The titling strip: one per side, like the data strip printed in the rebate
 * of an aerial film frame. Measurements only; estimates never appear here.
 */
export function renderStrip(el: HTMLButtonElement, side: Side, b: Benchmark, sec: Section, src: SideSource, st: SideStatus | null, open: boolean): void {
  const letter = side.toUpperCase();
  const res = src.kind === 'mode' ? resultFor(b, sec.id, src.mode.id) : undefined;
  const resM = src.kind === 'mode' ? src.mode.resolutionM : sec.nativeResolutionM;
  const tile = src.kind === 'mode' ? src.mode.tileSize : sec.reference.tileSize;
  const code = src.kind === 'mode' ? `${f.codecName(src.mode.codec)} Q${src.mode.quality}` : 'ORIGINAL PNG';
  const probe = src.kind === 'mode' && src.mode.group !== 'core' ? f.encoderNote(src.mode) : '';

  const meas: Array<[string, string, string]> = src.kind === 'mode'
    ? [
        ['size', f.bytes(res?.bytes), 'Measured encoded bytes for this scene'],
        ['tiles', `${f.count(res?.tileCount)} ${res?.tileCount === 1 ? 'tile' : 'tiles'}`, 'Measured tile count'],
        ['enc', `enc ${f.seconds(res?.encodeSumS)}`, 'Sum of per-tile encode times on the benchmark machine'],
        ['dec', `dec ${f.seconds(res?.decodeSumS)}`, 'Sum of per-tile decode times on the benchmark machine'],
      ]
    : [['size', 'lossless', 'Lossless PNG reference from the original source pixels']];

  const status: Node[] = [];
  if (st) {
    if (st.failed) status.push(h('span', { class: 'st st-err' }, `${st.failed} failed`));
    if (st.wrongFormat) status.push(h('span', { class: 'st st-err' }, `${st.wrongFormat} wrong format`));
    if (st.loading) status.push(h('span', { class: 'st st-load' }, `loading ${st.loading}`));
  }
  const mag = st ? h('span', { class: 'mag', title: `Each ${f.metres(resM)} image pixel covers ${st.magnification.toFixed(1)} device pixels` }, `px ×${st.magnification < 10 ? st.magnification.toFixed(1) : st.magnification.toFixed(0)}`) : null;

  const kids: Array<Node | null> = [
    h('span', { class: 'letter' }, letter),
    h('span', { class: 'code' }, code),
    h('span', { class: 'spec' }, `${f.metres(resM)} · ${tile} px`),
    probe ? h('span', { class: 'probe', title: 'Bounded encoder probe, not part of the core ladder' }, probe) : null,
    ...meas.map(([k, v, t]) => h('span', { class: `meas meas-${k}`, title: t }, v)),
    h('span', { class: 'fill' }),
    ...status,
    mag,
    chevron(),
  ];
  el.replaceChildren(...kids.filter((k): k is Node => k !== null));
  el.disabled = false;
  el.setAttribute('aria-expanded', String(open));
  const spoken = `Side ${letter}: ${code.toLowerCase()}, ${f.metres(resM)} pixels, ${tile} pixel tiles${res ? `, ${f.bytes(res.bytes)}` : ''}. Change imagery`;
  el.setAttribute('aria-label', spoken);
}

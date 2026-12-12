/** The moving dot and foreground walk share one GPS subscription. The last consumer
 * leaving always releases the hardware. Ignore queued callbacks from a prior watch. */
interface Listener { position: PositionCallback; error: PositionErrorCallback }
const listeners = new Set<Listener>();
let watch: number | undefined, version = 0;

export function observePosition(position: PositionCallback, error: PositionErrorCallback) {
  const listener = { position, error };
  listeners.add(listener);
  if (watch == null) {
    const token = ++version;
    try {
      watch = navigator.geolocation.watchPosition(
        (fix) => { if (token === version) for (const l of [...listeners]) l.position(fix); },
        (e) => { if (token === version) for (const l of [...listeners]) l.error(e); },
        { enableHighAccuracy: true, maximumAge: 0, timeout: 25000 },
      );
    } catch (e) {
      listeners.delete(listener);
      throw e;
    }
  }
  return () => {
    listeners.delete(listener);
    if (!listeners.size && watch != null) {
      ++version;
      navigator.geolocation.clearWatch(watch);
      watch = undefined;
    }
  };
}

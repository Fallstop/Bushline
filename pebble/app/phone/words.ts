/** Figures as common/c/words.c words them. */

export function distanceWords(metres: number): string {
  const m = Math.round(metres);
  return m < 1000 ? `${m} m` : m < 10000 ? `${(m / 1000).toFixed(2)} km` : `${(m / 1000).toFixed(m < 99950 ? 1 : 0)} km`;
}

/** As a track sign would: "10 min", "45 min", "7½ h", "24 h". */
export function walkWords(minutes: number): string {
  const quarters = Math.round(minutes / 15), fives = Math.max(1, Math.round(minutes / 5));
  if (quarters >= 40) return `${Math.round(minutes / 60)} h`;
  return fives < 6 ? `${fives * 5} min` : quarters < 4 ? `${quarters * 15} min` : `${Math.floor(quarters / 4)}${['', '¼', '½', '¾'][quarters % 4]} h`;
}

export function elapsedWords(seconds: number): string {
  const minutes = Math.floor(seconds / 60);
  return minutes < 1 ? `${Math.floor(seconds)} s` : minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

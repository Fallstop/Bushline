/** DOC's facilities in fewer words, what matters most first. */
const WORDS: [doc: string, words: string][] = [
  ['Water from tap - treated, suitable for drinking', 'drinking water'],
  ['Water from tap - not treated, boil before use', 'tap water to boil'],
  ['Water from stream', 'stream water'],
  ['Water supply', 'water'],
  ['Heating', 'heating'],
  ['Mattresses', 'mattresses'],
  ['Cookers/electric stove', 'cookers'],
  ['Cooking', 'cooking'],
  ['Shelter for cooking', 'cooking shelter'],
  ['Lighting', 'lighting'],
  ['Toilets - flush', 'flush toilets'],
  ['Toilets - non-flush', 'long drop'],
  ['Toilets', 'toilets'],
  ['Fire pit/place for campfires (except in fire bans)', 'fire pit'],
  ['BBQ', 'BBQ'],
  ['Shower - hot', 'hot shower'],
  ['Shower - cold', 'cold shower'],
  ['Powered sites', 'powered sites'],
  ['Non-powered/tent sites', 'tent sites'],
  ['Wheelchair accessible', 'wheelchair access'],
  ['Wheelchair accessible with assistance', 'wheelchair access with help'],
  ['Boat launching', 'boat launching'],
  ['Jetty', 'jetty'],
  ['Dump station', 'dump station'],
  ['Phone', 'phone'],
  ['Shop', 'shop'],
];

/** "Tap water to boil, heating, mattresses", or '' for none we have a word for. */
export function facilities(has: string[]): string {
  const said = WORDS.filter(([doc]) => has.indexOf(doc) >= 0).map(([, words]) => words)
    .filter((w, _, all) => w !== 'water' || !all.some((other) => / water\b|^tap water/.test(other)))
    .filter((w, _, all) => w !== 'toilets' || !all.some((other) => /flush|drop/.test(other))).join(', ');
  return said && said[0].toUpperCase() + said.slice(1);
}

/** A promise settled from outside. (`Promise.withResolvers` is newer than the browsers the site serves.) */
export function deferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void, reject!: (reason: unknown) => void;
  const promise = new Promise<T>((a, b) => { resolve = a; reject = b; });
  // Whoever awaits it hears of a failure; nobody may be.
  promise.catch(() => {});
  return { promise, resolve, reject };
}

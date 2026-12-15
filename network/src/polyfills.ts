// iOS 17.0 predates Promise.withResolvers; the networking library uses it internally.
const promises = Promise as PromiseConstructor & { withResolvers?: <T>() => { promise: Promise<T>; resolve(value: T | PromiseLike<T>): void; reject(reason?: unknown): void } };
promises.withResolvers ??= function <T>() {
  let resolve!: (value: T | PromiseLike<T>) => void; let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
};
export {};

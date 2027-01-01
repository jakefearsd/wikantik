/**
 * The one linear-time guard for parser and scanner tests: whether `run(n)` costs about `factor`x more at `factor`x the
 * input (linear) rather than about `factor`²x (quadratic). It compares ratios, never absolute milliseconds, and is built
 * to hold on a loaded machine (the full suite runs ~300 files in parallel):
 * - it times the worker's CPU, not the wall clock, so time spent preempted by other workers is not counted;
 * - a warm-up run of each input first, so JIT compilation and first-touch allocation are billed to neither;
 * - the small and large inputs are timed alternately, so a slow stretch of the machine slows both;
 * - each size keeps its best (minimum) of `rounds`, which discards transient stalls;
 * - the bound is `factor ** 1.5`, the geometric midpoint between linear (`factor`) and quadratic (`factor ** 2`);
 * - a ratio over the bound is measured again (at most `retries` more passes, the minimums carried over), because a
 *   stall that lands only on the large input's rounds inflates the ratio. Quadratic work is over the bound on every
 *   pass (about `factor ** 2`), so a retry cannot hide it; a loaded machine has been seen at 9.7 against a bound of 8.
 *   Two retries were not enough at a load average of 18 under coverage (8.4 for work that measures 4.2 alone: the
 *   larger input loses more to cache contention, which lasts longer than a stall), hence five.
 */

/**
 * The per-test timeout every `linearCost` test passes (`it(name, fn, LINEAR_COST_TIMEOUT_MS)`): the helper runs the work
 * twelve times (sixty-two with every retry), which outlasts vitest's 5 s default on a slow CI runner while the ratio
 * itself is fine.
 */
export const LINEAR_COST_TIMEOUT_MS = 60_000;
/**
 * CPU milliseconds (user + system) this worker spends in `fn`, not wall-clock time: vitest's default `forks` pool runs
 * each worker as its own process, so the time a loaded machine keeps it descheduled is not billed as cost.
 */
function msOf(fn) {
  const t = process.cpuUsage();
  fn();
  const d = process.cpuUsage(t);
  return (d.user + d.system) / 1e3;
}

/**
 * Times `make(n)`'s cost through `run` at `small` and `factor * small`; returns `{ ratio, bound }`.
 * `make(n)` builds the input once per size (not timed); `run(input)` is the timed work.
 */
export function linearCost(make, run, { small = 5000, factor = 4, rounds = 5, floorMs = 0.5, retries = 5 } = {}) {
  const a = make(small);
  const b = make(small * factor);
  run(a); // warm up both sizes
  run(b);
  const bound = factor ** 1.5;
  let bestA = Infinity;
  let bestB = Infinity;
  let ratio = Infinity;
  for (let pass = 0; pass <= retries && !(ratio < bound); pass += 1) {
    for (let i = 0; i < rounds; i += 1) {
      bestA = Math.min(bestA, msOf(() => run(a)));
      bestB = Math.min(bestB, msOf(() => run(b)));
    }
    ratio = bestB / Math.max(bestA, floorMs);
  }
  return { ratio, bound };
}

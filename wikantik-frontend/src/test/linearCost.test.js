import { describe, it, expect } from 'vitest';
import { linearCost, LINEAR_COST_TIMEOUT_MS } from './linearCost';

const linear = (n) => { let s = 0; for (let i = 0; i < n * 200; i += 1) s += i % 7; return s; };
// Spins for `ms` of CPU time, the unit linearCost measures. Spinning on the wall clock would cost less CPU whenever the
// machine preempts the spin, which makes the small input look too cheap (seen in CI: 8.06 against a bound of 8).
const busy = (ms) => {
  const start = process.cpuUsage();
  for (;;) {
    const spent = process.cpuUsage(start);
    if ((spent.user + spent.system) / 1e3 >= ms) return;
  }
};
// Linear work (4x at 4x the input) whose large input stalls 10x through the warm-up and the first pass's five rounds.
const stalledOnce = () => {
  let largeCalls = 0;
  return (input) => {
    if (!input.big) { busy(1); return; }
    largeCalls += 1;
    busy(largeCalls <= 6 ? 40 : 4);
  };
};
const quadratic = (n) => { let s = 0; for (let i = 0; i < n; i += 1) for (let j = 0; j < n; j += 1) s += (i ^ j) & 1; return s; };

describe('linearCost', () => {
  it('passes linear work', () => {
    const { ratio, bound } = linearCost((n) => n, linear, { small: 2000 });
    expect(ratio).toBeLessThan(bound);
  }, LINEAR_COST_TIMEOUT_MS);
  it('fails quadratic work, so a guard built on it is not vacuous', () => {
    const { ratio, bound } = linearCost((n) => n, quadratic, { small: 1500 });
    expect(ratio).toBeGreaterThan(bound);
  }, LINEAR_COST_TIMEOUT_MS);
  it('measures again when a stall lands on the large input, keeping the minimums', () => {
    const make = (n) => ({ big: n > 10 });
    expect(linearCost(make, stalledOnce(), { small: 10, retries: 0 }).ratio).toBeGreaterThan(8);
    const { ratio, bound } = linearCost(make, stalledOnce(), { small: 10 });
    expect(ratio).toBeLessThan(bound);
  }, LINEAR_COST_TIMEOUT_MS);
  it('bills only the CPU the worker spends, so time it waits off the CPU (preempted on a loaded machine) is not cost', () => {
    const offCpu = (ms) => Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);
    const make = (n) => ({ big: n > 10 });
    // linear CPU work (4x at 4x the input); the large input also sits off the CPU for 30 ms, as a descheduled worker does
    const run = (input) => { busy(input.big ? 4 : 1); if (input.big) offCpu(30); };
    const { ratio, bound } = linearCost(make, run, { small: 10, retries: 0 });
    expect(ratio).toBeLessThan(bound);
  }, LINEAR_COST_TIMEOUT_MS);
  it('bounds at the geometric midpoint between linear and quadratic', () => {
    expect(linearCost((n) => n, () => 0, { factor: 5, rounds: 1 }).bound).toBeCloseTo(5 ** 1.5);
  }, LINEAR_COST_TIMEOUT_MS);
});

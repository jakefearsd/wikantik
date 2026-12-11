import { render, screen, fireEvent, act } from '@testing-library/react';
import { describe, it, expect, vi, afterEach } from 'vitest';
import Combobox from './Combobox';

describe('Combobox async fetchOptions (bughunt)', () => {
  afterEach(() => vi.useRealTimers());

  it('ignores a slow response for an older query that lands after the newer query answered', async () => {
    vi.useFakeTimers();
    const resolvers = {};
    const fetchOptions = vi.fn((q) => new Promise((resolve) => { resolvers[q] = resolve; }));
    render(<Combobox value="" fetchOptions={fetchOptions} onChange={() => {}} />);
    const input = screen.getByRole('combobox');

    fireEvent.change(input, { target: { value: 'ab' } });
    await act(async () => { await vi.advanceTimersByTimeAsync(250); });
    fireEvent.change(input, { target: { value: 'abc' } });
    await act(async () => { await vi.advanceTimersByTimeAsync(250); });

    // the newer query answers first, then the older (slower) one arrives
    await act(async () => { resolvers.abc(['abc-result']); });
    await act(async () => { resolvers.ab(['ab-stale-result']); });

    expect(screen.queryByText('ab-stale-result')).toBeNull();
    expect(screen.getByText('abc-result')).toBeTruthy();
  });
});

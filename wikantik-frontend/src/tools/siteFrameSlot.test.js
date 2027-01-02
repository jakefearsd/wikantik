import { describe, it, expect, vi } from 'vitest';
import { switchDesignOn } from '../test/toolScreen';
import { loadSiteFrame, siteFrame } from './siteFrameSlot';

describe('the frame of the design system', () => {
  it('is not loaded with the switch off', async () => {
    const load = vi.fn();
    await loadSiteFrame(load);
    expect(load).not.toHaveBeenCalled();
    expect(siteFrame()).toBeNull();
  });

  it('is there once it is loaded, for a page with the switch on only', async () => {
    switchDesignOn();
    const frame = { TopBar: () => null };
    await loadSiteFrame(async () => frame);
    expect(siteFrame()).toBe(frame);
    document.documentElement.removeAttribute('data-design-system');
    expect(siteFrame()).toBeNull();
  });

  it('leaves today\'s frame when it cannot be loaded, and says so', async () => {
    switchDesignOn();
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    await loadSiteFrame(async () => { throw new Error('gone'); });
    expect(siteFrame()).toBeNull();
    expect(warn).toHaveBeenCalledWith(expect.stringContaining('[frame]'), 'gone');
    warn.mockRestore();
  });
});

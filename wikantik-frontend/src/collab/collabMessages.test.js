import { describe, it, expect } from 'vitest';
import {
  forEditors, hasLocalWork, localWorkText, publishFailureMessage, resyncNothingUnsyncedNote,
} from './collabMessages';

describe('forEditors', () => {
  it('counts the editors, and reads "everyone" when I am alone', () => {
    expect(forEditors(3)).toBe('all 3 editors');
    expect(forEditors(1)).toBe('everyone');
  });
});

describe('resyncNothingUnsyncedNote', () => {
  it.each(['resync', 'oversize', 'bad-since', 'rejected', 'restart'])('%s kept the draft: nothing was lost', (reason) => {
    expect(resyncNothingUnsyncedNote(reason, false)).toBe('None of your edits were lost.');
  });

  it('stays neutral when the draft may have been replaced', () => {
    expect(resyncNothingUnsyncedNote('new-session', false)).toBe('You had no edits waiting to be sent.');
  });

  it('a purge is named, whatever the reason', () => {
    expect(resyncNothingUnsyncedNote('resync', true))
      .toBe('An administrator removed the shared draft, including its unpublished changes.');
  });
});

describe('local work', () => {
  it('is unsynced text or field edits', () => {
    expect(hasLocalWork(null)).toBe(false);
    expect(hasLocalWork({ unsyncedText: '', metaEdits: [] })).toBe(false);
    expect(hasLocalWork({ unsyncedText: 'x' })).toBe(true);
    expect(hasLocalWork({ unsyncedText: '', metaEdits: [{ field: 'status', value: 'draft' }] })).toBe(true);
  });

  it('copies as the text, then one line per field edit', () => {
    expect(localWorkText({ unsyncedText: 'typed', metaEdits: [{ field: 'status', value: 'draft' }, { field: 'tags', add: 'a' }] }))
      .toBe('typed\nstatus: draft\ntags: add a');
    expect(localWorkText({ unsyncedText: 'typed' })).toBe('typed');
  });
});

describe('publishFailureMessage', () => {
  it.each([
    ['not-live', /Not connected/], ['publish-in-progress', /Someone else is publishing/],
    ['retries-exhausted', /kept changing/], ['guarded', /administrator must publish/], ['no-create', /permission to create/],
  ])('%s has its own wording', (reason, wording) => {
    expect(publishFailureMessage({ reason, message: 'raw' })).toMatch(wording);
  });

  it('falls back to the server message', () => {
    expect(publishFailureMessage({ reason: 'other', message: 'raw' })).toBe('raw');
    expect(publishFailureMessage({})).toBe('Publish failed');
  });
});

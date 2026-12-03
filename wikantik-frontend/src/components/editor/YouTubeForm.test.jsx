import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import YouTubeForm, { buildYouTubePlugin } from './YouTubeForm';

const ID = 'dQw4w9WgXcQ';
const fill = (label, value) => fireEvent.change(screen.getByLabelText(label), { target: { value } });
const submit = () => fireEvent.submit(screen.getByRole('dialog').querySelector('form'));
const setup = () => {
  const onInsert = vi.fn();
  const onClose = vi.fn();
  render(<YouTubeForm open onClose={onClose} onInsert={onInsert} />);
  return { onInsert, onClose };
};

describe('YouTubeForm', () => {
  it('renders nothing while closed', () => {
    render(<YouTubeForm open={false} onClose={vi.fn()} onInsert={vi.fn()} />);
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it.each([
    ['a vimeo URL', 'YouTube address or video id', 'https://vimeo.com/123456789', 'Cats'],
    ['a 10-char id', 'YouTube address or video id', 'dQw4w9WgXc', 'Cats'],
    ['a blank title', 'YouTube address or video id', ID, '   '],
  ])('refuses %s', (_n, label, address, title) => {
    const { onInsert } = setup();
    fill(label, address);
    fill('Title', title);
    submit();
    expect(onInsert).not.toHaveBeenCalled();
    expect(screen.getByRole('alert')).toBeTruthy();
  });

  it('refuses a start of 1m and a bad date', () => {
    const { onInsert } = setup();
    fill('YouTube address or video id', ID);
    fill('Title', 'Cats');
    fill('Start at (seconds)', '1m');
    submit();
    expect(onInsert).not.toHaveBeenCalled();
    fill('Start at (seconds)', '');
    fill('Upload date', '2026-02-30');
    submit();
    expect(onInsert).not.toHaveBeenCalled();
  });

  it('inserts the exact text for a youtu.be URL, an apostrophe in the title and start 90', () => {
    const { onInsert } = setup();
    fill('YouTube address or video id', `https://youtu.be/${ID}`);
    fill('Title', "Don't stop");
    fill('Start at (seconds)', '90');
    submit();
    expect(onInsert).toHaveBeenCalledWith(`[{YouTube id='${ID}' title='Don\\'t stop' start='90'}]()`);
  });

  it('flattens newlines in the title to single spaces', () => {
    expect(buildYouTubePlugin({ address: ID, title: 'a\n\n b', start: '', uploaded: '' }).text)
      .toBe(`[{YouTube id='${ID}' title='a b'}]()`);
  });

  it('adds uploaded and escapes backslashes', () => {
    const { onInsert } = setup();
    fill('YouTube address or video id', ID);
    fill('Title', 'a\\b');
    fill('Upload date', '2026-12-03');
    submit();
    expect(onInsert).toHaveBeenCalledWith(`[{YouTube id='${ID}' title='a\\\\b' uploaded='2026-12-03'}]()`);
  });

  it('uses the t= of a pasted URL as start when the field is empty', () => {
    const { onInsert } = setup();
    fill('YouTube address or video id', `https://youtu.be/${ID}?t=45`);
    fill('Title', 'Cats');
    submit();
    expect(onInsert).toHaveBeenCalledWith(`[{YouTube id='${ID}' title='Cats' start='45'}]()`);
  });

  it('Cancel closes without inserting', () => {
    const { onInsert, onClose } = setup();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onClose).toHaveBeenCalled();
    expect(onInsert).not.toHaveBeenCalled();
  });

  it.each([
    ['a}]b', "a}\\]b"],
    ['x](y', "x\\](y"],
    ['[draft', "\\[draft"],
    ["it's [v2]", "it\\'s \\[v2\\]"],
  ])('escapes brackets in the title %s', (title, escaped) => {
    expect(buildYouTubePlugin({ address: ID, title, start: '', uploaded: '' }).text)
      .toBe(`[{YouTube id='${ID}' title='${escaped}'}]()`);
  });

  it.each(['1234567890', '9999999999'])('refuses a start of %s (more than 9 digits)', (start) => {
    expect(buildYouTubePlugin({ address: ID, title: 'Cats', start, uploaded: '' }).error).toBeTruthy();
  });

  it('accepts a 9-digit start', () => {
    expect(buildYouTubePlugin({ address: ID, title: 'Cats', start: '999999999', uploaded: '' }).text)
      .toContain("start='999999999'");
  });

  it('ignores an over-long t= in a pasted URL', () => {
    expect(buildYouTubePlugin({ address: `https://youtu.be/${ID}?t=1234567890`, title: 'Cats', start: '', uploaded: '' }).text)
      .toBe(`[{YouTube id='${ID}' title='Cats'}]()`);
  });

  it('gives every input the full-width form-input class', () => {
    setup();
    ['YouTube address or video id', 'Title', 'Start at (seconds)', 'Upload date'].forEach((l) => {
      expect(screen.getByLabelText(l).className).toContain('form-input');
    });
  });
});

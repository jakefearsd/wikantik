import { useState } from 'react';
import Modal from '../ui/Modal';
import { videoIdFrom } from '../../utils/youtube';

const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;

function validDate(text) {
  const m = DATE.exec(text);
  if (!m) return false;
  const d = new Date(Date.UTC(+m[1], +m[2] - 1, +m[3]));
  return d.getUTCFullYear() === +m[1] && d.getUTCMonth() === +m[2] - 1 && d.getUTCDate() === +m[3];
}

/** Single-quoted plugin value: newlines become spaces, backslash and quote are backslash-escaped. */
const quoted = (value) => `'${value.replace(/\s*[\r\n]+\s*/g, ' ').replace(/[\\']/g, '\\$&')}'`;

/** The plugin text for the form's raw fields, or `{ error }` naming the first thing wrong. */
export function buildYouTubePlugin({ address, title, start, uploaded }) {
  const video = videoIdFrom(address);
  if (!video) return { error: 'Enter a YouTube address (youtube.com, youtu.be) or an 11-character video id.' };
  const cleanTitle = title.replace(/\s*[\r\n]+\s*/g, ' ').trim();
  if (!cleanTitle) return { error: 'A title is required.' };
  const startText = start.trim();
  if (startText && !/^\d+$/.test(startText)) return { error: 'Start must be a whole number of seconds.' };
  const uploadedText = uploaded.trim();
  if (uploadedText && !validDate(uploadedText)) return { error: 'Upload date must be a real date as YYYY-MM-DD.' };
  const startSeconds = startText ? parseInt(startText, 10) : video.start;
  let text = `[{YouTube id=${quoted(video.id)} title=${quoted(cleanTitle)}`;
  if (startSeconds > 0) text += ` start='${startSeconds}'`;
  if (uploadedText) text += ` uploaded='${uploadedText}'`;
  return { text: `${text}}]()` };
}

/** The fields live inside the modal, so each opening starts empty. */
function YouTubeFields({ onClose, onInsert }) {
  const [fields, setFields] = useState({ address: '', title: '', start: '', uploaded: '' });
  const [error, setError] = useState('');
  const set = (key) => (e) => setFields((f) => ({ ...f, [key]: e.target.value }));
  const submit = (e) => {
    e.preventDefault();
    const built = buildYouTubePlugin(fields);
    if (built.error) {
      setError(built.error);
      return;
    }
    onInsert(built.text);
  };
  return (
    <form onSubmit={submit}>
      <h2 id="youtube-form-title" style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>Insert video</h2>
      <label className="field-label" htmlFor="youtube-address">YouTube address or video id</label>
      <input id="youtube-address" className="input" value={fields.address} onChange={set('address')} autoFocus />
      <label className="field-label" htmlFor="youtube-title" style={{ marginTop: 'var(--space-md)' }}>Title</label>
      <input id="youtube-title" className="input" value={fields.title} onChange={set('title')} />
      <label className="field-label" htmlFor="youtube-start" style={{ marginTop: 'var(--space-md)' }}>Start at (seconds)</label>
      <input id="youtube-start" className="input" inputMode="numeric" value={fields.start} onChange={set('start')} />
      <label className="field-label" htmlFor="youtube-uploaded" style={{ marginTop: 'var(--space-md)' }}>Upload date</label>
      <input id="youtube-uploaded" className="input" placeholder="YYYY-MM-DD" value={fields.uploaded} onChange={set('uploaded')} />
      <p className="field-hint">The upload date is optional; search engines use it to describe the video.</p>
      {error && <p role="alert" className="field-error">{error}</p>}
      <div className="modal-actions">
        <button type="button" className="btn btn-ghost" onClick={onClose}>Cancel</button>
        <button type="submit" className="btn btn-primary">Insert</button>
      </div>
    </form>
  );
}

/** Asks for a video and writes nothing itself: `onInsert(text)` receives the finished `[{YouTube …}]()` text. */
export default function YouTubeForm({ open, onClose, onInsert }) {
  return (
    <Modal isOpen={open} onClose={onClose} labelledBy="youtube-form-title" testId="youtube-form">
      <YouTubeFields onClose={onClose} onInsert={onInsert} />
    </Modal>
  );
}

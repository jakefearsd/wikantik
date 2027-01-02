import { useState } from 'react';
import { Link } from 'react-router-dom';
import { isDesignOn, todayStyle } from '../tools/designOn';
import Icon from './ui/Icon';

const KEY_ORDER = ['type', 'status', 'cluster', 'date', 'tags', 'related', 'summary'];

function labelFor(key) {
  return key.charAt(0).toUpperCase() + key.slice(1).replace(/-/g, ' ');
}

function sortedEntries(metadata) {
  const ordered = KEY_ORDER.filter(k => k in metadata && metadata[k] !== null && metadata[k] !== undefined);
  const rest = Object.keys(metadata)
    .filter(k => !KEY_ORDER.includes(k) && metadata[k] !== null && metadata[k] !== undefined)
    .sort();
  return [...ordered, ...rest];
}

// `resolved` is the live-value expansion of the summary (GET /api/pages `resolved`); `metadata` stays raw because
// the editor saves it back. Readers show the resolved summary and fall back to the raw one.
export default function MetadataPanel({ metadata, resolved }) {
  const [expanded, setExpanded] = useState(false);

  if (!metadata || typeof metadata !== 'object') return null;
  const keys = sortedEntries(metadata);
  if (keys.length === 0) return null;

  const arrow = expanded ? '▾' : '▸';
  const on = isDesignOn();

  const gridKeys = keys.filter(k => k !== 'summary');
  const hasSummary = keys.includes('summary') && metadata.summary;

  return (
    <div className="reading-fold" style={todayStyle({ marginBottom: 'var(--space-lg)' })}>
      <button
        className="reading-fold-button"
        aria-expanded={on ? expanded : undefined}
        onClick={() => setExpanded(v => !v)}
        style={todayStyle({
          color: 'var(--text-muted)',
          fontSize: '0.8rem',
          cursor: 'pointer',
          background: 'none',
          border: 'none',
          padding: '0',
          userSelect: 'none',
        })}
      >
        {on ? <><Icon name="chevron" size={14} />Properties</> : <>Properties {arrow}</>}
      </button>

      {expanded && (
        <div
          className="reading-fold-body"
          style={todayStyle({
            marginTop: 'var(--space-sm)',
            background: 'var(--bg-elevated)',
            border: '1px solid var(--border)',
            borderRadius: 'var(--radius-md)',
            padding: 'var(--space-md)',
          })}
        >
          <div
            className="reading-facts"
            style={todayStyle({
              display: 'grid',
              gridTemplateColumns: '1fr 1fr',
              gap: 'var(--space-sm) var(--space-md)',
            })}
          >
            {gridKeys.map(key => {
              const value = metadata[key];
              return (
                <div key={key}>
                  <div
                    className="reading-label"
                    style={todayStyle({
                      color: 'var(--text-muted)',
                      fontSize: '0.75rem',
                      fontWeight: 500,
                      textTransform: 'uppercase',
                      letterSpacing: '0.04em',
                      marginBottom: '2px',
                    })}
                  >
                    {labelFor(key)}
                  </div>
                  <div style={todayStyle({ fontSize: '0.875rem' })}>
                    {renderValue(key, value)}
                  </div>
                </div>
              );
            })}
          </div>

          {hasSummary && (
            <div style={todayStyle({ marginTop: 'var(--space-sm)' })}>
              <div
                className="reading-label"
                style={todayStyle({
                  color: 'var(--text-muted)',
                  fontSize: '0.75rem',
                  fontWeight: 500,
                  textTransform: 'uppercase',
                  letterSpacing: '0.04em',
                  marginBottom: '2px',
                })}
              >
                Summary
              </div>
              <div style={todayStyle({ fontSize: '0.875rem' })}>{resolved?.summary ?? metadata.summary}</div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}

function renderValue(key, value) {
  if (Array.isArray(value)) {
    if (value.length === 0) return <span style={todayStyle({ color: 'var(--text-muted)' })}>—</span>;
    if (key === 'tags') {
      return (
        <span style={todayStyle({ display: 'flex', flexWrap: 'wrap', gap: 'var(--space-xs)' })}>
          {value.map(item => (
            <Link key={item} to={`/search?q=${encodeURIComponent(item)}`} className="tag" style={todayStyle({ textDecoration: 'none' })}>{item}</Link>
          ))}
        </span>
      );
    }
    if (key === 'related') {
      return (
        <span style={todayStyle({ display: 'flex', flexWrap: 'wrap', gap: 'var(--space-xs)' })}>
          {value.map(item => (
            <Link key={item} to={`/wiki/${item}`} className="tag">{item}</Link>
          ))}
        </span>
      );
    }
    return value.join(', ');
  }
  return String(value);
}

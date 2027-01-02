import { useEffect, useSyncExternalStore } from 'react';
import { isDesignOn } from '../tools/designOn';

const STORAGE_KEY = 'wikantik-theme';
// With the design system the wiki is light unless the reader chose dark (SDS-01). The key above is no proof of a choice:
// it is written on every visit, also when the theme only followed the device. This one is written by the toggle alone,
// and index.html reads it before the first paint.
const CHOICE_KEY = 'wikantik-theme-choice';

// Module-level shared state so every useDarkMode() consumer stays in sync: a toggle in the sidebar must reach the
// editor's instance too (CodeMirror takes its theme from it). `current` is a genuine external store (mutated
// outside React, by toggle()), so it's read via useSyncExternalStore rather than an effect that calls setState.
// null until first read, then true for dark.
const listeners = new Set();
let current = null;

function readInitial() {
  if (isDesignOn()) return localStorage.getItem(CHOICE_KEY) === 'dark';
  const stored = localStorage.getItem(STORAGE_KEY);
  if (stored) return stored === 'dark';
  return window.matchMedia('(prefers-color-scheme: dark)').matches;
}

function getCurrent() {
  if (current === null) current = readInitial();
  return current;
}

function applyTheme(dark) {
  document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light');
  if (!isDesignOn()) localStorage.setItem(STORAGE_KEY, dark ? 'dark' : 'light');
}

function subscribe(onStoreChange) {
  listeners.add(onStoreChange);
  return () => { listeners.delete(onStoreChange); };
}

export function useDarkMode() {
  const dark = useSyncExternalStore(subscribe, getCurrent);

  // Reflect the current theme in the DOM/localStorage — an imperative sync to
  // an external system, not a setState call, so it's fine inside an effect.
  useEffect(() => {
    applyTheme(dark);
  }, [dark]);

  const toggle = () => {
    current = !getCurrent();
    applyTheme(current);
    if (isDesignOn()) localStorage.setItem(CHOICE_KEY, current ? 'dark' : 'light');
    listeners.forEach(notify => notify()); // update every mounted consumer
  };

  return [dark, toggle];
}

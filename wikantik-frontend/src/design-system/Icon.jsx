// Icon.jsx
// Inline SVG icon component with named paths.

const iconPaths = {
  edit: 'M3 17.25V21h3.75L17.81 9.94M21 7a2.828 2.828 0 1 1-4 4L7.79 19.25',
  trash: 'M19 6h-3.5V4a2 2 0 0 0-2-2h-3a2 2 0 0 0-2 2v2H5m1 0v14a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V6M9 9v6M15 9v6',
  comment: 'M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z',
  search: 'M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16M21 21l-4.35-4.35',
  sun: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0zM12 1v6M12 17v6M4.22 4.22l4.24 4.24M15.54 15.54l4.24 4.24M1 12h6M17 12h6M4.22 19.78l4.24-4.24M15.54 8.46l4.24-4.24',
  moon: 'M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z',
  copy: 'M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71M9 11l-4.95-4.95A5 5 0 0 0 1 9.5a5 5 0 0 0 8.54 3.54l3-3a5 5 0 0 0-7.07-7.07l1.72 1.71',
  link: 'M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71M9 11l-4.95-4.95A5 5 0 0 0 1 9.5a5 5 0 0 0 8.54 3.54l3-3a5 5 0 0 0-7.07-7.07l1.72 1.71',
  chevron: 'M15 18l-6-6 6-6',
  'chevron-down': 'M6 9l6 6 6-6',
  inbox: 'M22 12h-6l-2 3h-4l-2-3H2M5.45 5.11L2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z',
  hourglass: 'M6 2h12M6 22h12M7 2v4a5 5 0 0 0 2 4l3 2 3-2a5 5 0 0 0 2-4V2M7 22v-4a5 5 0 0 1 2-4l3-2 3 2a5 5 0 0 1 2 4v4',
  close: 'M18 6L6 18M6 6l12 12',
  check: 'M20 6L9 17l-5-5',
  warning: 'M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3.05h16.94a2 2 0 0 0 1.71-3.05L13.71 3.86a2 2 0 0 0-3.42 0zM12 9v4M12 17h.01',
  plus: 'M12 5v14M5 12h14',
  page: 'M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8zM14 3v5h5M9 13h6M9 17h4',
  more: 'M12 5a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM12 13a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM12 21a2 2 0 1 0 0-4 2 2 0 0 0 0 4z',
  epic: 'M13 2L4 14h7l-1 8 9-12h-7z',
  story: 'M6 3h12v18l-6-4-6 4z',
  task: 'M4 4h16v16H4zM8 12l3 3 5-6',
  bug: 'M9 7a3 3 0 0 1 6 0M8 7h8v7a4 4 0 0 1-8 0zM3 10l5 2M21 10l-5 2M3 18l5-2M21 18l-5-2M12 11v7',
  chore: 'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6M12 2v3M12 19v3M2 12h3M19 12h3M5 5l2 2M17 17l2 2M5 19l2-2M17 7l2-2',
  'priority-1': 'M6 11l6-6 6 6M6 18l6-6 6 6',
  'priority-2': 'M6 15l6-6 6 6',
  'priority-3': 'M5 12h14',
  'priority-4': 'M6 9l6 6 6-6',
  drag: 'M9 5h.01M15 5h.01M9 12h.01M15 12h.01M9 19h.01M15 19h.01',
  team: 'M17 21v-2a4 4 0 0 0-4-4H7a4 4 0 0 0-4 4v2M10 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8M21 21v-2a4 4 0 0 0-3-3.87M16 3.13a4 4 0 0 1 0 7.75',
  sprint: 'M21 12a9 9 0 1 1-3-6.7M21 4v5h-5M12 7v5l3 2',
  calendar: 'M5 4h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2M16 2v4M8 2v4M3 10h18',
  menu: 'M3 6h18M3 12h18M3 18h18',
  board: 'M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2M9 3v18M15 3v18',
  chart: 'M3 3v18h18M7 15l4-4 3 3 5-6',
  'sign-out': 'M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4M16 17l5-5-5-5M21 12H9',
  activity: 'M22 12h-4l-3 9L9 3l-3 9H2',
};

export default function Icon({ name, size = 16, label, title, className = '', ...rest }) {
  const pathData = iconPaths[name];

  if (!pathData) {
    if (typeof console !== 'undefined' && console.warn) {
      console.warn(`Icon: unknown icon name "${name}"`);
    }
    return null;
  }

  const text = label || title;
  const ariaProps = text ? { role: 'img', 'aria-label': text } : { 'aria-hidden': 'true' };

  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      width={size}
      height={size}
      className={className}
      {...ariaProps}
      {...rest}
    >
      <path d={pathData} />
    </svg>
  );
}

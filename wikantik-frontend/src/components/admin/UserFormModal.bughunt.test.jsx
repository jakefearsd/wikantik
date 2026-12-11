import { describe, it, expect, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import UserFormModal from './UserFormModal';

describe('UserFormModal accessible names (bughunt)', () => {
  it('gives the Email, Bio and Password inputs an accessible name via their labels', () => {
    render(<UserFormModal user={null} isOpen onClose={vi.fn()} onSave={vi.fn()} />);
    expect(screen.getByLabelText(/^email/i)).toBeTruthy();
    expect(screen.getByLabelText(/^bio/i)).toBeTruthy();
    expect(screen.getByLabelText(/^password/i)).toBeTruthy();
  });
});

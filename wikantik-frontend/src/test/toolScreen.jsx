import { MemoryRouter } from 'react-router-dom';
import { ToastProvider } from '../components/ui/ToastProvider';
import { DESIGN_MARK } from '../tools/designOn';
import { renderWithQueryClient } from './queryClient';

/** The page as the server sends it with the design system switched on. setupTests.js takes the mark away again. */
export const switchDesignOn = () => document.documentElement.setAttribute(DESIGN_MARK, '');

/** Renders `ui` on a page with the design system switched on. */
export function renderToolScreen(ui) {
  switchDesignOn();
  return renderWithQueryClient(<MemoryRouter><ToastProvider>{ui}</ToastProvider></MemoryRouter>);
}

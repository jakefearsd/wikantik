import { MemoryRouter } from 'react-router-dom';
import { ToastProvider } from '../components/ui/ToastProvider';
import { ToolScopeProvider } from '../tools/ToolScope';
import { renderWithQueryClient } from './queryClient';

/** Renders `ui` as it is on a tool screen with the design system switched on. */
export function renderToolScreen(ui) {
  return renderWithQueryClient(<MemoryRouter><ToolScopeProvider on><ToastProvider>{ui}</ToastProvider></ToolScopeProvider></MemoryRouter>);
}

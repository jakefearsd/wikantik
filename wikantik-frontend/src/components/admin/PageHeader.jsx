// PageHeader.jsx
import ToolPageHeader from '../../design-system/PageHeader';
import { useToolScope } from '../../tools/ToolScope';

// Uniform admin page header: serif title (editorial chrome) + description +
// right-aligned actions slot. Adopted by every admin page so headers stop drifting.
// `toolTitle` is the title in sentence case for the design system (SDS-24), where it differs.
export default function PageHeader({ title, toolTitle = title, description, actions }) {
  const tool = useToolScope();
  if (tool) {
    return (
      <div className="tool-page-head">
        <ToolPageHeader title={toolTitle} actions={actions} />
        {description && <p className="tool-page-desc">{description}</p>}
      </div>
    );
  }
  return (
    <header className="page-header">
      <div className="page-header-text">
        <h1 className="page-header-title">{title}</h1>
        {description && <p className="page-header-desc">{description}</p>}
      </div>
      {actions && <div className="page-header-actions">{actions}</div>}
    </header>
  );
}

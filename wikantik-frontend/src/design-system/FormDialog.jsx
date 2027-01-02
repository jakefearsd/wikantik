import { useId } from 'react';
import Modal from './Modal';

/**
 * The dialog a form opens in when it creates a thing, or edits one with several fields (SDS-13): named by `title`,
 * closed by Escape through `onClose` (the owner decides), with the page behind it left as it was. The form inside
 * ends with a `modal-actions` row: Cancel, then its primary button at the right.
 */
export default function FormDialog({ title, onClose, children }) {
  const id = useId();
  return (
    <Modal isOpen onClose={onClose} labelledBy={id} className="ui-form-dialog">
      <h2 id={id} className="ui-form-title">{title}</h2>
      {children}
    </Modal>
  );
}

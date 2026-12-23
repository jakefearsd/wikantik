import { useCallback, useMemo, useState } from 'react';
import { useFrontmatterValidation } from './useFrontmatterValidation';
import { useToast } from './useToast';

const topField = (field) => String(field || '').split('.')[0];

/**
 * What stands in the way of saving the page: frontmatter violations (live, debounced, merged with those of a refused
 * save), math violations and refused access rules. Arguments: the `metadata` being edited, the CodeEditor handle
 * (`editorRef`, to jump to a formula) and `onError(message)` for a refusal with nothing to place.
 *
 *   fieldViolations, validating   the inline frontmatter violations; a validation is running
 *   mathViolations                clearMathViolations(): on an edit of the body, whose offsets they refer to
 *   accessRuleViolations          a 422 access_rule_shape (#104): each refused rule, placed by body line or field;
 *                                 clearAccessRuleViolations(): a new save is on its way
 *   hasBlockingErrors             the Save gate
 *   jumpToField(field), jumpToMath(location), showFirstProblem()
 *   showRefusal(body)             places a 422 from a save or a publish (same bodies, §6.2)
 *   accept(mathWarnings)          a save or a publish went through: only its math warnings remain
 */
export function useSaveProblems({ metadata, editorRef, onError }) {
  const toast = useToast();
  const [violations, setViolations] = useState([]);
  const [accessRuleViolations, setAccessRuleViolations] = useState([]);
  const [mathViolations, setMathViolations] = useState([]);
  // Live, debounced frontmatter validation. Authoritative source of inline violations and the
  // Save gate; merges any save-response violations not already represented live.
  const { violations: liveViolations, validating } = useFrontmatterValidation(metadata, {
    enabled: metadata != null,
  });
  // A refused save/publish's violations hold only while their field keeps the value that was refused: a change by any
  // route (a widget, Raw YAML, another editor) hands the field back to live validation.
  const [refusedMeta, setRefusedMeta] = useState(null);
  const fieldViolations = useMemo(() => {
    const same = (f) => JSON.stringify(metadata?.[f] ?? null) === JSON.stringify(refusedMeta?.[f] ?? null);
    const refused = refusedMeta
      ? violations.filter((v) => !topField(v.field) || same(topField(v.field))) : violations;
    const seen = new Set(liveViolations.map((v) => `${v.field}|${v.code}`));
    return [...liveViolations, ...refused.filter((v) => !seen.has(`${v.field}|${v.code}`))];
  }, [liveViolations, violations, metadata, refusedMeta]);
  const hasBlockingErrors = fieldViolations.some((v) => v.severity === 'ERROR')
    || mathViolations.some((v) => v.severity === 'ERROR');

  const jumpToField = (field) => {
    document.querySelector(`[data-field="${topField(field)}"]`)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
  };

  const jumpToMath = (loc) => {
    if (!loc || !editorRef.current) return;
    editorRef.current.setSelection(loc.startOffset, loc.endOffset);
    editorRef.current.scrollToLine(loc.line);
    editorRef.current.focus();
  };

  // Always visible: the first frontmatter error whose field is mounted, else the first math error with a location,
  // else the violations panel itself (a field on the Raw YAML tab, or a field-less error, has nothing to scroll to).
  const showFirstProblem = () => {
    const fieldError = fieldViolations.find((x) => x.severity === 'ERROR' && x.field
      && document.querySelector(`[data-field="${topField(x.field)}"]`));
    if (fieldError) { jumpToField(fieldError.field); return; }
    const mathError = mathViolations.find((x) => x.severity === 'ERROR' && x.location);
    if (mathError && editorRef.current) { jumpToMath(mathError.location); return; }
    const panel = document.querySelector('[data-testid="math-validation-summary"]')
      || document.querySelector('[data-testid="frontmatter-validation-summary"]');
    panel?.scrollIntoView?.({ behavior: 'smooth', block: 'center' });
    panel?.focus?.();
  };

  const showRefusal = (body) => {
    if (body?.error === 'access_rule_shape') {
      // The save would add an access rule the server cannot read (it would lock the page, #104).
      const refused = body.violations || [];
      setAccessRuleViolations(refused);
      if (!refused.length) onError('An access rule on this page cannot be read.');
      toast.error('An access rule on this page cannot be read');
    } else if (body?.error === 'math_validation_failed') {
      setMathViolations(body.violations || []);
      toast.error('Fix the highlighted math errors');
    } else {
      setViolations(body?.violations || []);
      setRefusedMeta(metadata);
      toast.error('Fix the highlighted frontmatter fields');
    }
  };
  const accept = (mathWarnings) => {
    setViolations([]);
    setMathViolations(mathWarnings);
  };
  const clearMathViolations = useCallback(() => {
    if (mathViolations.length > 0) setMathViolations([]);
  }, [mathViolations.length]);
  const clearAccessRuleViolations = () => setAccessRuleViolations([]);

  return {
    fieldViolations, validating, mathViolations, clearMathViolations, accessRuleViolations, clearAccessRuleViolations,
    hasBlockingErrors, jumpToField, jumpToMath, showFirstProblem, showRefusal, accept,
  };
}

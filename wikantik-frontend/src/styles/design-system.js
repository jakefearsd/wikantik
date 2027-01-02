// The style sheets of the Simple Agility design system in the order it asks for, then the wiki's own rules on its
// tokens. The build makes one sheet of them (scripts/designShell.js) that only a page with the switch on loads, and
// limits every rule to such a page (scripts/toolScope.js). No component imports this.
import '../design-system/styles/font.css';
import '../design-system/styles/tokens.css';
import '../design-system/styles/base.css';
import '../design-system/styles/controls.css';
import '../design-system/styles/reading.css';
import './tools/wiki.css';
import './tools/screens.css';
import './tools/reading.css';
import './tools/frame.css';

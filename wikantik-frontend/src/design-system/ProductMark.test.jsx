import { describe, it, expect } from 'vitest';
import { render } from '@testing-library/react';
import ProductMark, { PRODUCTS } from './ProductMark';

// SimpleAgilityDesignSystem SDS-04: one tile for the suite, and the product is the shape cut out of it.
describe('ProductMark', () => {
  it('draws a tile and the cut of the product, as decoration', () => {
    const { container } = render(<ProductMark product="work" />);
    const svg = container.querySelector('svg.ui-mark');
    expect(svg).toHaveAttribute('aria-hidden', 'true');
    expect(svg).toHaveAttribute('viewBox', '0 0 24 24');
    expect(svg.querySelector('.ui-mark-tile')).not.toBeNull();
    expect(svg.querySelectorAll('.ui-mark-cut')).toHaveLength(3);
  });

  it('has a cut for each of the five products, each its own', () => {
    expect(PRODUCTS).toEqual(['work', 'wiki', 'oncall', 'pressroom', 'stockroom']);
    const drawn = PRODUCTS.map((p) => render(<ProductMark product={p} />).container.querySelector('svg').innerHTML.replace(/id="[^"]*"|url\([^)]*\)/g, ''));
    expect(new Set(drawn).size).toBe(5);
  });

  it('takes its size, and two marks on a page do not share a gradient', () => {
    const { container } = render(<><ProductMark product="work" size={32} /><ProductMark product="wiki" /></>);
    const [a, b] = container.querySelectorAll('svg');
    expect(a).toHaveAttribute('width', '32');
    expect(b).toHaveAttribute('width', '24');
    expect(a.querySelector('linearGradient').id).not.toBe(b.querySelector('linearGradient').id);
  });

  it('takes its colours from the stylesheet, never from the drawing', () => {
    const { container } = render(<ProductMark product="stockroom" />);
    expect(container.innerHTML).not.toMatch(/#[0-9a-fA-F]{3,8}\b/);
  });
});

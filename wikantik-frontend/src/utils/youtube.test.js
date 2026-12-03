import { describe, it, expect } from 'vitest';
import { parseYouTubeLink, hydrateYouTube, playYouTube, handleYouTubeClick, videoIdFrom, asOwnBlock } from './youtube';

const ID = 'dQw4w9WgXcQ';

function figureHtml(href, title = 'Intro') {
  const t = title.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;');
  return `<figure class="wk-youtube">`
    + `<a class="wk-youtube-link" href="${href}" title="${t}">`
    + `<img src="https://i.ytimg.com/vi/${ID}/hqdefault.jpg" alt="${t}" width="480" height="360" /></a>`
    + `<figcaption><a href="${href}">${t}</a> (YouTube)</figcaption></figure>`;
}

function mount(html) {
  const root = document.createElement('div');
  root.innerHTML = html;
  return root;
}

describe('parseYouTubeLink', () => {
  it('parses a plain watch link', () => {
    expect(parseYouTubeLink(`https://www.youtube.com/watch?v=${ID}`)).toEqual({ id: ID, start: 0 });
  });
  it('parses t=Ns and t=N', () => {
    expect(parseYouTubeLink(`https://www.youtube.com/watch?v=${ID}&t=90s`)).toEqual({ id: ID, start: 90 });
    expect(parseYouTubeLink(`https://youtube.com/watch?v=${ID}&t=5`)).toEqual({ id: ID, start: 5 });
    expect(parseYouTubeLink(`http://m.youtube.com/watch?v=${ID}`)).toEqual({ id: ID, start: 0 });
  });
  it('rejects anything else', () => {
    expect(parseYouTubeLink('https://evil.example/watch?v=' + ID)).toBeNull();
    expect(parseYouTubeLink('https://www.youtube.com.evil.example/watch?v=' + ID)).toBeNull();
    expect(parseYouTubeLink('https://www.youtube.com/watch?v=short')).toBeNull();
    expect(parseYouTubeLink('https://www.youtube.com/watch?v=' + ID + 'x')).toBeNull();
    expect(parseYouTubeLink('https://www.youtube.com/embed/' + ID)).toBeNull();
    expect(parseYouTubeLink('javascript:alert(1)')).toBeNull();
    expect(parseYouTubeLink(null)).toBeNull();
    expect(parseYouTubeLink('not a url')).toBeNull();
  });
});

describe('hydrateYouTube', () => {
  it('adds exactly one play button and is idempotent', () => {
    const root = mount(figureHtml(`https://www.youtube.com/watch?v&#61;${ID}&amp;t&#61;90s`));
    hydrateYouTube(root);
    hydrateYouTube(root);
    const buttons = root.querySelectorAll('button.wk-youtube-play');
    expect(buttons).toHaveLength(1);
    expect(buttons[0].getAttribute('aria-label')).toBe('Play video: Intro');
    expect(buttons[0].getAttribute('type')).toBe('button');
    expect(root.querySelector('figure').hasAttribute('data-yt-ready')).toBe(true);
  });
  it('leaves a figure with a non-YouTube link alone', () => {
    const root = mount(figureHtml('https://evil.example/watch?v=' + ID));
    hydrateYouTube(root);
    expect(root.querySelector('button')).toBeNull();
    expect(root.querySelector('figure').hasAttribute('data-yt-ready')).toBe(false);
  });
  it('tolerates a null root', () => {
    expect(() => hydrateYouTube(null)).not.toThrow();
  });
});

describe('playYouTube', () => {
  it('swaps in the nocookie iframe with the exact src and attributes', () => {
    const root = mount(figureHtml(`https://www.youtube.com/watch?v&#61;${ID}&amp;t&#61;90s`));
    hydrateYouTube(root);
    const figure = root.querySelector('figure');
    playYouTube(figure);
    const iframe = figure.querySelector('div.wk-youtube-frame > iframe');
    expect(iframe.getAttribute('src')).toBe(`https://www.youtube-nocookie.com/embed/${ID}?autoplay=1&rel=0&start=90`);
    expect(iframe.getAttribute('title')).toBe('Intro');
    expect(iframe.getAttribute('referrerpolicy')).toBe('strict-origin-when-cross-origin');
    expect(iframe.getAttribute('allow')).toBe('autoplay; encrypted-media; picture-in-picture; fullscreen');
    expect(iframe.hasAttribute('allowfullscreen')).toBe(true);
    expect(figure.querySelector('a.wk-youtube-link')).toBeNull();
    expect(figure.querySelector('button.wk-youtube-play')).toBeNull();
    expect(figure.hasAttribute('data-yt-playing')).toBe(true);
    expect(figure.querySelector('figcaption')).not.toBeNull();
  });
  it('omits start when there is none', () => {
    const root = mount(figureHtml(`https://www.youtube.com/watch?v&#61;${ID}`));
    playYouTube(root.querySelector('figure'));
    expect(root.querySelector('iframe').getAttribute('src'))
      .toBe(`https://www.youtube-nocookie.com/embed/${ID}?autoplay=1&rel=0`);
  });
  it('keeps a hostile title as an attribute value, never markup', () => {
    const title = 'a "quoted" <b>bold</b> & more';
    const root = mount(figureHtml(`https://www.youtube.com/watch?v&#61;${ID}`, title));
    hydrateYouTube(root);
    const figure = root.querySelector('figure');
    expect(figure.querySelector('button').getAttribute('aria-label')).toBe('Play video: ' + title);
    playYouTube(figure);
    expect(figure.querySelector('iframe').getAttribute('title')).toBe(title);
    expect(figure.querySelectorAll('b')).toHaveLength(0);
  });
  it('a second call is a no-op', () => {
    const root = mount(figureHtml(`https://www.youtube.com/watch?v&#61;${ID}`));
    const figure = root.querySelector('figure');
    expect(playYouTube(figure)).toBe(true);
    expect(playYouTube(figure)).toBe(false);
    expect(figure.querySelectorAll('iframe')).toHaveLength(1);
  });
  it('does nothing for a non-YouTube link', () => {
    const root = mount(figureHtml('https://evil.example/x'));
    const figure = root.querySelector('figure');
    expect(playYouTube(figure)).toBe(false);
    expect(figure.querySelector('iframe')).toBeNull();
  });
});

describe('handleYouTubeClick', () => {
  function click(target, init = {}) {
    let prevented = false;
    const e = { target, button: 0, ctrlKey: false, metaKey: false, shiftKey: false, altKey: false, ...init,
      preventDefault() { prevented = true; } };
    return { handled: handleYouTubeClick(e), get prevented() { return prevented; } };
  }
  function ready() {
    const root = mount(figureHtml(`https://www.youtube.com/watch?v&#61;${ID}`));
    hydrateYouTube(root);
    return root;
  }
  it('plays on a plain click on the thumbnail and returns the id', () => {
    const root = ready();
    const r = click(root.querySelector('img'));
    expect(r.handled).toBe(ID);
    expect(r.prevented).toBe(true);
    expect(root.querySelector('iframe')).not.toBeNull();
  });
  it('plays on a plain click on the button', () => {
    const root = ready();
    expect(click(root.querySelector('button')).handled).toBe(ID);
  });
  it('ignores modified and non-primary clicks', () => {
    for (const init of [{ ctrlKey: true }, { metaKey: true }, { shiftKey: true }, { altKey: true }, { button: 1 }]) {
      const root = ready();
      const r = click(root.querySelector('img'), init);
      expect(r.handled).toBeNull();
      expect(r.prevented).toBe(false);
      expect(root.querySelector('iframe')).toBeNull();
    }
  });
  it('ignores the caption link', () => {
    const root = ready();
    const r = click(root.querySelector('figcaption a'));
    expect(r.handled).toBeNull();
    expect(root.querySelector('iframe')).toBeNull();
  });
});

describe('videoIdFrom', () => {
  it.each([
    [`https://www.youtube.com/watch?v=${ID}&feature=share`, { id: ID, start: 0 }],
    [`https://youtu.be/${ID}`, { id: ID, start: 0 }],
    [`https://youtu.be/${ID}?t=90`, { id: ID, start: 90 }],
    [`https://m.youtube.com/watch?v=${ID}&t=90s`, { id: ID, start: 90 }],
    [`https://www.youtube.com/shorts/${ID}`, { id: ID, start: 0 }],
    [`https://www.youtube-nocookie.com/embed/${ID}`, { id: ID, start: 0 }],
    [`http://youtube.com/embed/${ID}`, { id: ID, start: 0 }],
    [ID, { id: ID, start: 0 }],
    [`  ${ID}  `, { id: ID, start: 0 }],
  ])('accepts %s', (input, expected) => {
    expect(videoIdFrom(input)).toEqual(expected);
  });

  it.each([
    '', null, undefined, 'abc', 'dQw4w9WgXc', 'dQw4w9WgXcQQ',
    `https://vimeo.com/${ID}`,
    `https://youtube.com.evil.example/watch?v=${ID}`,
    `https://youtu.be.evil.example/${ID}`,
    `ftp://youtu.be/${ID}`,
    'https://www.youtube.com/watch?v=short',
    `https://www.youtube.com/playlist?list=${ID}`,
  ])('refuses %s', (input) => {
    expect(videoIdFrom(input)).toBeNull();
  });
});

describe('videoIdFrom start bounds', () => {
  it('ignores a t= longer than 9 digits', () => {
    expect(videoIdFrom('https://youtu.be/dQw4w9WgXcQ?t=1234567890')).toEqual({ id: 'dQw4w9WgXcQ', start: 0 });
  });
  it('keeps a 9-digit t=', () => {
    expect(videoIdFrom('https://youtu.be/dQw4w9WgXcQ?t=123456789s').start).toBe(123456789);
  });
});

describe('playYouTube focus and framing', () => {
  const YT = 'dQw4w9WgXcQ';
  const fig = (id) => {
    const f = document.createElement('figure');
    f.className = 'wk-youtube';
    f.innerHTML = `<a class="wk-youtube-link" href="https://www.youtube.com/watch?v=${id}" title="T"><img alt="T"></a>`;
    document.body.appendChild(f);
    return f;
  };
  it('moves focus to the iframe when the play came from a click', () => {
    const f = fig(YT);
    hydrateYouTube(f.parentNode);
    handleYouTubeClick({ button: 0, target: f.querySelector('button.wk-youtube-play'), preventDefault() {} });
    expect(document.activeElement).toBe(f.querySelector('iframe'));
    f.remove();
  });
  it('two figures each play their own id', () => {
    const a = fig('aaaaaaaaaaa');
    const b = fig('bbbbbbbbbbb');
    playYouTube(b);
    playYouTube(a);
    expect(a.querySelector('iframe').getAttribute('src')).toContain('/embed/aaaaaaaaaaa?');
    expect(b.querySelector('iframe').getAttribute('src')).toContain('/embed/bbbbbbbbbbb?');
    a.remove();
    b.remove();
  });
});

describe('asOwnBlock', () => {
  const T = '[{YouTube id=x}]()';
  it('adds no leading break on an empty line', () => {
    expect(asOwnBlock('', 0, T)).toBe(`${T}\n\n`);
  });
  it('adds no leading break on an empty line that follows a blank line', () => {
    expect(asOwnBlock('', 0, T, '')).toBe(`${T}\n\n`);
  });
  it('separates the call from text on the line above an empty line', () => {
    expect(asOwnBlock('', 0, T, 'Some text')).toBe(`\n${T}\n\n`);
  });
  it('adds a blank line before when the caret is after text', () => {
    expect(asOwnBlock('Intro', 5, T)).toBe(`\n\n${T}\n\n`);
  });
  it('adds a blank line before when the caret is mid-line', () => {
    expect(asOwnBlock('Intro text', 5, T)).toBe(`\n\n${T}\n\n`);
  });
  it('adds a blank line before at the start of a non-empty line', () => {
    expect(asOwnBlock('Intro', 0, T)).toBe(`\n\n${T}\n\n`);
  });
});

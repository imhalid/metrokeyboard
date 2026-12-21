// Screenshot viewer: every gallery tile opens a full-screen carousel of all shots.
(() => {
  const g = document.querySelector('.gallery');
  if (!g || typeof HTMLDialogElement !== 'function') return;
  const shots = [...g.querySelectorAll('.g-item img')].map((im) => ({ src: im.getAttribute('src'), alt: im.alt }));
  const n = shots.length;
  const t = (k, d) => g.dataset[k] || d;

  const lb = document.createElement('dialog');
  lb.className = 'lb';
  lb.setAttribute('aria-label', g.getAttribute('aria-label') || 'Screenshots');
  lb.innerHTML = `
    <div class="lb-bar"><div class="lb-n" aria-live="polite"></div>
      <button class="lb-btn lb-close" type="button" aria-label="${t('close', 'Close')}">✕</button></div>
    <div class="lb-track">${shots.map((s, i) =>
      `<div class="lb-slide"><img src="${s.src}" alt="${s.alt.replace(/"/g, '&quot;')}" width="720" height="1280"${i ? ' loading="lazy"' : ''}></div>`).join('')}</div>
    <div><div class="lb-dots">${shots.map(() => '<i></i>').join('')}</div><p class="lb-cap"></p></div>
    <button class="lb-btn lb-nav lb-prev" type="button" aria-label="${t('prev', 'Previous')}">‹</button>
    <button class="lb-btn lb-nav lb-next" type="button" aria-label="${t('next', 'Next')}">›</button>`;
  document.body.append(lb);

  const track = lb.querySelector('.lb-track');
  const num = lb.querySelector('.lb-n');
  const cap = lb.querySelector('.lb-cap');
  const dots = [...lb.querySelectorAll('.lb-dots i')];
  const prev = lb.querySelector('.lb-prev');
  const next = lb.querySelector('.lb-next');
  let cur = -1;
  let opener = null;

  const show = (i) => {
    if (i === cur) return;
    cur = i;
    num.innerHTML = `${i + 1} <span>/ ${n}</span>`;
    cap.textContent = shots[i].alt;
    dots.forEach((d, k) => d.classList.toggle('on', k === i));
    prev.disabled = i === 0;
    next.disabled = i === n - 1;
  };
  const go = (i, smooth = true) => {
    i = Math.max(0, Math.min(n - 1, i));
    track.scrollTo({ left: i * track.clientWidth, behavior: smooth ? 'smooth' : 'instant' });
    show(i);
  };

  track.addEventListener('scroll', () => {
    show(Math.round(track.scrollLeft / Math.max(1, track.clientWidth)));
  }, { passive: true });
  prev.addEventListener('click', () => go(cur - 1));
  next.addEventListener('click', () => go(cur + 1));
  lb.querySelector('.lb-close').addEventListener('click', () => lb.close());
  dots.forEach((d, k) => d.addEventListener('click', () => go(k)));
  // a click on the dark area around the shot closes the viewer
  lb.addEventListener('click', (e) => { if (e.target.classList.contains('lb-slide') || e.target === lb) lb.close(); });
  lb.addEventListener('keydown', (e) => {
    if (e.key === 'ArrowRight') { e.preventDefault(); go(cur + 1); }
    if (e.key === 'ArrowLeft') { e.preventDefault(); go(cur - 1); }
  });
  lb.addEventListener('close', () => {
    document.documentElement.style.overflow = '';
    opener?.focus({ preventScroll: true });
  });
  addEventListener('resize', () => { if (lb.open) go(cur, false); });

  g.addEventListener('click', (e) => {
    const b = e.target.closest('.g-item');
    if (!b) return;
    opener = b;
    document.documentElement.style.overflow = 'hidden';
    lb.showModal();
    cur = -1;
    go(+b.dataset.i, false);
    next.focus({ preventScroll: true });
  });
})();

/**
 * GOODWARE — Landing page
 * Removido o código de uma versão anterior (abas de instalação e botões
 * de copiar) que apontava para elementos que não existem mais.
 */

(function () {
  const prefersReducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  // ---------- Revelar seções ao rolar ----------
  const revealItems = document.querySelectorAll('.reveal');

  if (prefersReducedMotion || !('IntersectionObserver' in window)) {
    revealItems.forEach((el) => el.classList.add('visible'));
  } else {
    const observer = new IntersectionObserver((entries) => {
      entries.forEach((entry) => {
        if (entry.isIntersecting) {
          entry.target.classList.add('visible');
          observer.unobserve(entry.target);
        }
      });
    }, { threshold: 0.12 });

    revealItems.forEach((el) => observer.observe(el));
  }

  // Inclinação da prévia, com coordenadas medidas na área fixa.
  const preview = document.querySelector('.hero-visual');
  const report = preview?.querySelector('.console');
  const motion = window.matchMedia('(hover: hover) and (pointer: fine) and (prefers-reduced-motion: no-preference)');

  if (preview && report) {
    function resetTilt() {
      report.style.removeProperty('--report-rotate-x');
      report.style.removeProperty('--report-rotate-y');
    }

    preview.addEventListener('pointermove', (event) => {
      if (event.pointerType !== 'mouse' || !motion.matches) return;
      const { left, top, width, height } = preview.getBoundingClientRect();
      const relativeX = (event.clientX - left) / width - 0.5;
      const relativeY = (event.clientY - top) / height - 0.5;
      report.style.setProperty('--report-rotate-x', (-relativeY * 16).toFixed(2) + 'deg');
      report.style.setProperty('--report-rotate-y', (relativeX * 20).toFixed(2) + 'deg');
    });
    preview.addEventListener('pointerleave', resetTilt);
    preview.addEventListener('pointercancel', resetTilt);
    motion.addEventListener('change', resetTilt);
    window.addEventListener('blur', resetTilt);
  }

  // ---------- Menu mobile ----------
  const toggle = document.querySelector('.menu-toggle');
  const nav = document.getElementById('primary-nav');

  if (toggle && nav) {
    function setMenu(open) {
      nav.classList.toggle('is-open', open);
      toggle.setAttribute('aria-expanded', String(open));
      toggle.setAttribute('aria-label', open ? 'Fechar menu' : 'Abrir menu');
    }

    toggle.addEventListener('click', () => {
      setMenu(toggle.getAttribute('aria-expanded') !== 'true');
    });

    // Fecha ao escolher um link ou apertar Esc
    nav.addEventListener('click', (event) => {
      if (event.target.closest('a')) setMenu(false);
    });

    document.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && toggle.getAttribute('aria-expanded') === 'true') { setMenu(false); toggle.focus(); }
    });
  }
})();

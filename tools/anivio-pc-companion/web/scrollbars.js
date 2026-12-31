(() => {
  const hideTimers = new WeakMap();
  let hovered = null;

  // The transparent gutter still receives pointer events on its scroll container.
  document.addEventListener("pointermove", ({ target, clientX, clientY }) => {
    const rect = target.getBoundingClientRect();
    const right = rect.left + target.clientLeft + target.clientWidth;
    const bottom = rect.top + target.clientTop + target.clientHeight;
    const overGutter = (clientX >= right && target.scrollHeight > target.clientHeight)
      || (clientY >= bottom && target.scrollWidth > target.clientWidth);
    const next = overGutter ? target : null;
    if (hovered === next) return;
    hovered?.classList.remove("scrollbar-hover");
    hovered = next;
    hovered?.classList.add("scrollbar-hover");
  }, { passive: true });

  document.addEventListener("pointerout", ({ target }) => {
    if (target !== hovered) return;
    hovered.classList.remove("scrollbar-hover");
    hovered = null;
  });

  // Capture scroll events from nested panels as well as the main viewport.
  document.addEventListener("scroll", ({ target }) => {
    const panel = target === document ? document.scrollingElement : target;
    panel.classList.add("is-scrolling");
    clearTimeout(hideTimers.get(panel));
    hideTimers.set(panel, setTimeout(() => {
      panel.classList.remove("is-scrolling");
    }, 650));
  }, { capture: true, passive: true });
})();

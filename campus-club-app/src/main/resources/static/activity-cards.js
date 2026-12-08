for (const card of document.querySelectorAll('.activity-card')) {
  card.addEventListener('pointerdown', event => {
    if (event.pointerType === 'touch' && event.isPrimary) {
      card.classList.add('is-pressed');
    }
  });

  const release = () => card.classList.remove('is-pressed');
  card.addEventListener('pointerup', release);
  card.addEventListener('pointercancel', release);
  card.addEventListener('pointerleave', release);
}

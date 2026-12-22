// Beží pred vykreslením, aby stránka pri tmavom režime neblikla nabielo.
try {
  const saved = localStorage.getItem("theme");
  if (saved === "dark" || saved === "light") document.documentElement.dataset.theme = saved;
} catch { /* úložisko môže byť zakázané */ }

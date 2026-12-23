// Runs before the first paint, so a chosen theme does not flash. A file, because the page allows no inline scripts.
try {
  const theme = localStorage.getItem("doublebook.theme");
  if (theme) document.documentElement.style.colorScheme = theme;
} catch {}

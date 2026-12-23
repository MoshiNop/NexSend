(function () {
  try {
    var pref = localStorage.getItem("nexsend.themePref") || "System";
    var isDark =
      pref === "Dark" ||
      pref === "Amoled" ||
      (pref === "System" &&
        window.matchMedia &&
        window.matchMedia("(prefers-color-scheme: dark)").matches);
    var bg = pref === "Amoled" ? "#000000" : isDark ? "#121117" : "#F3F1FA";
    var fg = isDark ? "#ECEAF3" : "#1B1A22";
    var root = document.documentElement;
    root.style.backgroundColor = bg;
    root.style.color = fg;
    root.style.colorScheme = isDark ? "dark" : "light";
  } catch (_) {}
})();

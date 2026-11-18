(function () {
  try {
    var pref = localStorage.getItem("nexsend.themePref") || "System";
    var isDark =
      pref === "Dark" ||
      pref === "Amoled" ||
      (pref === "System" &&
        window.matchMedia &&
        window.matchMedia("(prefers-color-scheme: dark)").matches);
    var bg = pref === "Amoled" ? "#000000" : isDark ? "#0A0B1E" : "#A8BEE3";
    var fg = isDark ? "#EEF1FF" : "#172033";
    var root = document.documentElement;
    root.style.backgroundColor = bg;
    root.style.color = fg;
    root.style.colorScheme = isDark ? "dark" : "light";
  } catch (_) {}
})();

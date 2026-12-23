(function () {
  try {
    var pref = localStorage.getItem("nexsend.themePref") || "System";
    var isDark =
      pref === "Dark" ||
      pref === "Amoled" ||
      (pref === "System" &&
        window.matchMedia &&
        window.matchMedia("(prefers-color-scheme: dark)").matches);
    var bg = pref === "Amoled" ? "#000000" : isDark ? "#141413" : "#F5F4F1";
    var fg = isDark ? "#ECEBE8" : "#1B1A18";
    var root = document.documentElement;
    root.style.backgroundColor = bg;
    root.style.color = fg;
    root.style.colorScheme = isDark ? "dark" : "light";
  } catch (_) {}
})();

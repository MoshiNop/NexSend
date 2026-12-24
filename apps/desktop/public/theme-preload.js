(function () {
  try {
    var pref = localStorage.getItem("nexsend.themePref") || "System";
    var isDark =
      pref === "Dark" ||
      pref === "Amoled" ||
      (pref === "System" &&
        window.matchMedia &&
        window.matchMedia("(prefers-color-scheme: dark)").matches);
    // Page color of each surface palette: [light, dark]. Keep in step with UI_SKINS in src/theme.ts.
    var pages = {
      paper: ["#EFECE5", "#0B0B0A"],
      mist: ["#E9ECF0", "#090B0E"],
      sage: ["#E8ECE3", "#090C09"],
      snow: ["#EFEFEF", "#000000"],
    };
    var skin = pref === "Amoled" ? "snow" : localStorage.getItem("nexsend.themeSkin") || "paper";
    var bg = (pages[skin] || pages.paper)[isDark ? 1 : 0];
    var fg = isDark ? "#F6F4EE" : "#141412";
    var root = document.documentElement;
    root.style.backgroundColor = bg;
    root.style.color = fg;
    root.style.colorScheme = isDark ? "dark" : "light";
  } catch (_) {}
})();

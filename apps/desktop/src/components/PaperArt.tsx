import React, { useEffect, useId, useState } from "react";
import { DeviceFormFactor, desktopApi, isTauriRuntime } from "../bridge";
import { DesktopTheme, mixHex } from "../theme";
import { isPreviewableRasterImage } from "../utils/transferHelpers";

/*
 * The small pictures of the app, the same as on the phone: devices, a cover for each kind of file
 * and the objects of the empty pages. All are drawn on a square of 64 units, as cut paper.
 */

function hashSeed(seed: string): number {
  let h = 0;
  for (let i = 0; i < seed.length; i += 1) h = (h * 31 + seed.charCodeAt(i)) | 0;
  return Math.abs(h);
}

/** An id that is safe inside `url(#...)`. */
const useArtId = (): string => `art${useId().replace(/[^a-zA-Z0-9]/g, "")}`;

const HUES = { claret: "#A3423F", ochre: "#96701F", pine: "#2F6B52", azure: "#2C5F8F", stone: "#5F5C54", rose: "#A4566A" };

/* ---------- Devices ---------- */

export type DeviceKind = "Phone" | "IPhone" | "Tablet" | "Laptop" | "Desktop" | "Tv" | "Browser";

const LAPTOP_WORDS = ["laptop", "book", "thinkpad", "ideapad", "surface", "inspiron", "notebook"];
const TV_WORDS = [" tv", "tv ", "television", "chromecast", "fire stick", "shield"];

/**
 * The device to draw for a platform and a name; the name tells a tablet, a laptop or a TV apart.
 * `form` is the shape the device gives itself, which counts unless it is one of the two defaults.
 */
export function deviceKindOf(platform: string, name = "", form?: DeviceFormFactor | null): DeviceKind {
  const n = ` ${name.toLowerCase()} `;
  if (platform === "Browser" || form === "Browser") return "Browser";
  if (form === "Tv" || TV_WORDS.some((word) => n.includes(word))) return "Tv";
  if (form === "Tablet" || /ipad|tablet| tab /.test(n)) return "Tablet";
  if (platform === "Ios" || n.includes("iphone")) return "IPhone";
  if (platform === "MacOs") return /imac|mini|studio/.test(n) ? "Desktop" : "Laptop";
  if (form === "Laptop") return "Laptop";
  if (platform === "Windows" || platform === "Linux") return LAPTOP_WORDS.some((word) => n.includes(word)) ? "Laptop" : "Desktop";
  if (platform === "ChromeOs") return "Laptop";
  return platform === "Android" ? "Phone" : form === "Desktop" ? "Desktop" : form === "Phone" ? "Phone" : "Browser";
}

const SCREEN_HUES = [HUES.pine, HUES.azure, HUES.claret, HUES.ochre, HUES.stone, HUES.rose];

const Ground = ({ x, w, y, dark }: { x: number; w: number; y: number; dark: boolean }) => (
  <ellipse cx={x} cy={y} rx={w} ry={2.6} opacity={dark ? 0.4 : 0.14} />
);

/** A lit screen that shows a small landscape in the device's color. */
function Screen({ x, y, w, h, r, hue }: { x: number; y: number; w: number; h: number; r: number; hue: string }) {
  const id = useArtId();
  return (
    <>
      <defs>
        <linearGradient id={`${id}g`} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stopColor={mixHex(hue, "#FFFFFF", 0.72)} />
          <stop offset="1" stopColor={mixHex(hue, "#FFFFFF", 0.36)} />
        </linearGradient>
        <clipPath id={`${id}c`}>
          <rect x={x} y={y} width={w} height={h} rx={r} />
        </clipPath>
      </defs>
      <g clipPath={`url(#${id}c)`}>
        <rect x={x} y={y} width={w} height={h} fill={`url(#${id}g)`} />
        <circle cx={x + w * 0.68} cy={y + h * 0.38} r={Math.min(w, h) * 0.15} fill="#FFFFFF" opacity={0.85} />
        <path
          d={`M${x} ${y + h * 0.72}Q${x + w * 0.35} ${y + h * 0.5} ${x + w * 0.62} ${y + h * 0.7}T${x + w} ${y + h * 0.62}V${y + h}H${x}Z`}
          fill={mixHex(hue, "#FFFFFF", 0.18)}
        />
        <path d={`M${x} ${y + h * 0.86}Q${x + w * 0.5} ${y + h * 0.66} ${x + w} ${y + h * 0.88}V${y + h}H${x}Z`} fill={mixHex(hue, "#000000", 0.18)} />
        <path d={`M${x} ${y}H${x + w * 0.55}L${x} ${y + h * 0.62}Z`} fill="#FFFFFF" opacity={0.13} />
      </g>
    </>
  );
}

function DeviceShape({ kind, hue, dark }: { kind: DeviceKind; hue: string; dark: boolean }) {
  const shell = dark ? "#4A4843" : "#2B2A27";
  const rim = dark ? "#6B6861" : "#55524B";
  const metal = dark ? "#8C8980" : "#C9C5BA";
  switch (kind) {
    case "Phone":
    case "IPhone": {
      const apple = kind === "IPhone";
      return (
        <>
          <Ground x={32} w={15} y={59} dark={dark} />
          <rect x={18} y={4} width={28} height={54} rx={apple ? 8 : 6.5} fill={shell} />
          <rect x={18.5} y={4.5} width={27} height={53} rx={apple ? 7.5 : 6} fill="none" stroke={rim} />
          <Screen x={20.5} y={6.5} w={23} h={49} r={apple ? 5.8 : 4.5} hue={hue} />
          {apple ? <rect x={28} y={8.6} width={8} height={2.6} rx={1.3} fill={shell} /> : <circle cx={32} cy={10} r={1.4} fill={shell} />}
        </>
      );
    }
    case "Tablet":
      return (
        <>
          <Ground x={32} w={21} y={59} dark={dark} />
          <rect x={11} y={6} width={42} height={52} rx={5.5} fill={shell} />
          <rect x={11.5} y={6.5} width={41} height={51} rx={5} fill="none" stroke={rim} />
          <Screen x={14.5} y={9.5} w={35} h={45} r={2.5} hue={hue} />
        </>
      );
    case "Laptop":
      return (
        <>
          <Ground x={32} w={30} y={53} dark={dark} />
          <rect x={9} y={13} width={46} height={32} rx={3.5} fill={shell} />
          <Screen x={11} y={15} w={42} h={28} r={1.8} hue={hue} />
          <path d="M3 45H61L58 50.5H6Z" fill={metal} />
          <path d="M3 45H61V46.6H3Z" fill="#FFFFFF" opacity={0.5} />
          <path d="M27 45h10l-1 2h-8z" opacity={0.2} />
        </>
      );
    case "Desktop":
      return (
        <>
          <Ground x={32} w={17} y={59} dark={dark} />
          <path d="M27 46h10l2 11H25z" fill={dark ? "#77746C" : "#B5B1A6"} />
          <rect x={20} y={56} width={24} height={2.5} rx={1.2} fill={metal} />
          <rect x={4} y={9} width={56} height={38} rx={4} fill={shell} />
          <Screen x={6.5} y={11.5} w={51} h={31} r={2} hue={hue} />
        </>
      );
    case "Tv":
      return (
        <>
          <Ground x={32} w={24} y={56} dark={dark} />
          <path d="M15 48l-4 8M49 48l4 8" stroke={rim} strokeWidth={2.4} strokeLinecap="round" />
          <rect x={2} y={11} width={60} height={38} rx={3} fill={shell} />
          <Screen x={3.8} y={12.8} w={56.4} h={33.6} r={1.8} hue={hue} />
        </>
      );
    default:
      return (
        <>
          <Ground x={32} w={24} y={56} dark={dark} />
          <rect x={6} y={10} width={52} height={43} rx={5.5} fill={dark ? "#E9E5DB" : "#FFFFFF"} stroke={rim} strokeOpacity={0.5} />
          <Screen x={8.5} y={21} w={47} h={29.5} r={3} hue={hue} />
          <circle cx={12} cy={15.5} r={1.5} fill={HUES.claret} />
          <circle cx={16.5} cy={15.5} r={1.5} fill={HUES.ochre} />
          <circle cx={21} cy={15.5} r={1.5} fill={HUES.pine} />
          <rect x={26} y={13.5} width={28} height={4} rx={2} opacity={0.1} />
        </>
      );
  }
}

/** A device drawn as itself, its screen in the color that belongs to its name. */
export const DevicePicture = React.memo(function DevicePicture({
  platform,
  name,
  form,
  dark,
  size = 40,
}: {
  platform: string;
  name: string;
  form?: DeviceFormFactor | null;
  dark: boolean;
  size?: number | string;
}) {
  const kind = deviceKindOf(platform, name, form);
  return (
    <svg viewBox="0 0 64 64" data-device={kind} aria-hidden="true" style={{ width: size, height: size, display: "block", flexShrink: 0 }}>
      <DeviceShape kind={kind} hue={SCREEN_HUES[hashSeed(name) % SCREEN_HUES.length]} dark={dark} />
    </svg>
  );
});

/* ---------- Files ---------- */

export type FileKind = "Photo" | "Video" | "Audio" | "Page" | "App" | "Program" | "Archive" | "Folder";

const KIND_OF_EXTENSION: Record<string, FileKind> = Object.fromEntries(
  (
    [
      ["Photo", "jpg jpeg png gif webp bmp heic heif avif svg ico tif tiff raw dng nef cr2 cr3 arw orf rw2"],
      ["Video", "mp4 mkv mov avi webm m4v 3gp wmv flv mpg mpeg"],
      ["Audio", "mp3 wav flac aac ogg m4a opus wma amr aiff"],
      ["Archive", "zip rar 7z tar gz bz2 xz tgz zst iso"],
      ["App", "apk apks xapk apkm aab ipa"],
      ["Program", "exe msi dmg pkg deb rpm appimage bat cmd"],
    ] as [FileKind, string][]
  ).flatMap(([kind, list]) => list.split(" ").map((ext) => [ext, kind])),
);

const KIND_OF_CATEGORY: Record<string, FileKind> = {
  Photos: "Photo",
  Videos: "Video",
  Audio: "Audio",
  Apps: "App",
  Archives: "Archive",
  Archived: "Archive",
  Directory: "Folder",
};

const extensionOf = (name: string): string => /\.([^./\\]+)$/.exec(name)?.[1].toLowerCase() ?? "";

/** The kind of a file from its name, or from its category when the name does not tell. */
export function fileKindOf(name: string, category?: string): FileKind {
  if (/[\\/]$/.test(name)) return "Folder";
  return KIND_OF_EXTENSION[extensionOf(name)] ?? KIND_OF_CATEGORY[category ?? ""] ?? "Page";
}

type PageStyle = "Pdf" | "Text" | "Word" | "Table" | "Slides" | "Code";

function pageStyleOf(ext: string): { style: PageStyle; hue: string } {
  if (/^(pdf|epub)$/.test(ext)) return { style: "Pdf", hue: HUES.claret };
  if (/^(docx?|odt|rtf|pages)$/.test(ext)) return { style: "Word", hue: HUES.azure };
  if (/^(xlsx?|csv|ods|numbers)$/.test(ext)) return { style: "Table", hue: HUES.pine };
  if (/^(pptx?|odp|key)$/.test(ext)) return { style: "Slides", hue: HUES.ochre };
  if (/^(json|xml|html?|jsx?|tsx?|kt|py|java|css|sh|c|cpp|rs|ya?ml)$/.test(ext)) return { style: "Code", hue: HUES.stone };
  return { style: "Text", hue: /^(txt|md|log)$/.test(ext) ? HUES.pine : HUES.stone };
}

const PAGE_PATH = "M15 5h26l11 11v39a4 4 0 0 1-4 4H15a4 4 0 0 1-4-4V9a4 4 0 0 1 4-4z";

/** A sheet of paper with what its kind of document looks like, and the file's type on its label. */
function Page({ ext, dark }: { ext: string; dark: boolean }) {
  const { style, hue } = pageStyleOf(ext);
  const label = ext.toUpperCase().slice(0, 4);
  const rows = (d: string) => <path d={d} stroke="#000000" strokeOpacity={0.2} strokeWidth={2.2} strokeLinecap="round" fill="none" />;
  return (
    <>
      <path d={PAGE_PATH} transform="translate(1.5 3)" opacity={0.12} />
      <path d={PAGE_PATH} fill={dark ? "#F1ECE0" : "#FFFFFF"} stroke="#000000" strokeOpacity={0.16} />
      <path d="M41 5v8a3 3 0 0 0 3 3h8z" fill={mixHex(hue, "#FFFFFF", 0.6)} stroke="#000000" strokeOpacity={0.12} />
      {style === "Pdf" && (
        <>
          {rows("M17 14h16M17 21h28M17 27h28")}
          <path d="M18 38v-4M24 38v-7M30 38v-5M36 38v-9" stroke={hue} strokeOpacity={0.55} strokeWidth={3.5} />
        </>
      )}
      {style === "Table" && (
        <>
          {rows("M17 14h14")}
          {[0, 1, 2].flatMap((row) =>
            [0, 1, 2].map((col) => (
              <rect key={`${row}${col}`} x={17 + col * 9.6} y={20 + row * 6.6} width={8.4} height={5.2} rx={1} fill={hue} opacity={row === 0 ? 0.6 : 0.22} />
            )),
          )}
        </>
      )}
      {style === "Slides" && (
        <>
          {rows("M17 14h16")}
          <rect x={17} y={20} width={28} height={18} rx={2} fill={hue} opacity={0.24} />
          <circle cx={26} cy={29} r={5} fill={hue} opacity={0.7} />
          <path d="M35 26h6M35 31h4" stroke={hue} strokeOpacity={0.7} strokeWidth={2.2} strokeLinecap="round" />
        </>
      )}
      {style === "Code" && (
        <>
          <path d="M22 18l-5 5 5 5M30 28l5-5-5-5" stroke={hue} strokeOpacity={0.75} strokeWidth={2.6} strokeLinecap="round" strokeLinejoin="round" fill="none" />
          {rows("M17 35h22")}
        </>
      )}
      {(style === "Text" || style === "Word") && rows("M17 14h16M17 21h28M17 27h24M17 33h28")}
      {label && (
        <>
          <rect x={7} y={43} width={label.length * 7.2 + 8} height={13} rx={4} fill={hue} />
          <text
            x={11 + label.length * 3.6}
            y={52.8}
            textAnchor="middle"
            fill="#FFFFFF"
            style={{ fontFamily: "var(--ns-mono)", fontSize: 9.5, fontWeight: 600 }}
          >
            {label}
          </text>
        </>
      )}
    </>
  );
}

/** A small landscape by day, as a photo or the first picture of a video would show it. */
function View({ kind }: { kind: "forest" | "lake" | "dunes" }) {
  const id = useArtId();
  const c = {
    forest: { sky: "#DCE6CC", sun: "#F2C14E", far: "#9DB98A", near: "#789A69" },
    lake: { sky: "#D5E1EC", sun: "#FFFFFF", far: "#9FB6CB", near: "#6F8FAC" },
    dunes: { sky: "#F6DFC2", sun: "#F0884A", far: "#E3B98E", near: "#C98F62" },
  }[kind];
  return (
    <>
      <clipPath id={id}>
        <rect x={1} y={1} width={62} height={62} rx={15} />
      </clipPath>
      <g clipPath={`url(#${id})`}>
        <path d="M0 0h64v64H0z" fill={c.sky} />
        <circle cx={43} cy={22} r={9} fill={c.sun} />
        {kind === "lake" ? (
          <>
            <path d="M0 40L16 20L27 33L36 24L64 46V64H0Z" fill={c.far} />
            <path d="M16 20L10.500 27L15 26L18 28L21.500 26.500Z" fill="#FFFFFF" />
          </>
        ) : (
          <path d="M0 40Q18 26 34 38T64 32V64H0Z" fill={c.far} />
        )}
        <path d="M0 51Q30 39 64 53V64H0Z" fill={c.near} />
        {kind === "forest" && <path d="M14 52l5-13 5 13zM22 54l4-10 4 10z" fill="#4F7350" />}
      </g>
    </>
  );
}

function FileShape({ kind, name, dark }: { kind: FileKind; name: string; dark: boolean }) {
  switch (kind) {
    case "Photo":
      return <View kind={hashSeed(name) % 2 === 1 ? "lake" : "forest"} />;
    case "Video":
      return (
        <>
          <View kind="dunes" />
          <circle cx={32} cy={32} r={12.5} opacity={0.5} />
          <path d="M28.500 26v12l10-6z" fill="#FFFFFF" />
        </>
      );
    case "Archive":
      return (
        <>
          <path d="M8 21L32 10L56 21L32 32Z" fill="#E3C79C" />
          <path d="M8 21L32 32V59L8 47Z" fill="#D0AC78" />
          <path d="M56 21L32 32V59L56 47Z" fill="#B88F5A" />
          <path d="M18 16.500L42 27.500V54.500L46 52.500V25.500L22 14.600Z" fill={HUES.azure} opacity={0.85} />
          <path d="M8 21L32 32L56 21M32 32V59" stroke="#FFFFFF" strokeOpacity={0.4} fill="none" />
        </>
      );
    case "App":
      return (
        <>
          <rect x={7} y={8.5} width={50} height={50} rx={14} opacity={0.12} />
          <rect x={7} y={6} width={50} height={50} rx={14} fill={HUES.pine} />
          <path d="M7 38Q26 26 40 36T57 32V42a14 14 0 0 1-14 14H21A14 14 0 0 1 7 42Z" fill="#FFFFFF" opacity={0.18} />
          <path d="M20 38a12 12 0 0 1 24 0zM23.500 23l3.500 5M40.500 23L37 28" fill="#FFFFFF" stroke="#FFFFFF" strokeWidth={2.2} strokeLinecap="round" />
          <circle cx={27} cy={33.5} r={1.6} fill={HUES.pine} />
          <circle cx={37} cy={33.5} r={1.6} fill={HUES.pine} />
        </>
      );
    case "Program":
      return (
        <>
          <rect x={6} y={12} width={52} height={42} rx={7} opacity={0.12} />
          <rect x={6} y={9} width={52} height={42} rx={7} fill="#FFFFFF" stroke="#000000" strokeOpacity={0.16} />
          <path d="M6 19V16a7 7 0 0 1 7-7H51a7 7 0 0 1 7 7V19Z" fill={HUES.azure} />
          <path d="M32 25v13M26 33l6 6 6-6M22 44h20" stroke={HUES.azure} strokeWidth={3} strokeLinecap="round" strokeLinejoin="round" fill="none" />
        </>
      );
    case "Audio":
      return (
        <>
          <circle cx={40} cy={33} r={20} fill="#1C1B19" />
          <circle cx={40} cy={33} r={14} fill="none" stroke="#FFFFFF" strokeOpacity={0.14} />
          <circle cx={40} cy={33} r={6.5} fill={HUES.rose} />
          <rect x={6} y={11} width={42} height={44} rx={6} fill={mixHex(HUES.rose, "#FFFFFF", 0.55)} />
          <path d="M6 41Q20 28 32 38T48 34V49a6 6 0 0 1-6 6H12a6 6 0 0 1-6-6Z" fill={HUES.rose} />
          <path d="M23 40V24l12-3v15" stroke="#FFFFFF" strokeWidth={2.8} strokeLinecap="round" strokeLinejoin="round" fill="none" />
          <circle cx={20} cy={40} r={3.8} fill="#FFFFFF" />
          <circle cx={32} cy={36.5} r={3.8} fill="#FFFFFF" />
        </>
      );
    case "Folder":
      return <FolderShape />;
    default:
      return <Page ext={extensionOf(name)} dark={dark} />;
  }
}

const FolderBack = () => (
  <path d="M8 16a5 5 0 0 1 5-5h11l5 6h22a5 5 0 0 1 5 5v28a5 5 0 0 1-5 5H13a5 5 0 0 1-5-5z" fill={mixHex(HUES.ochre, "#FFFFFF", 0.18)} />
);

const FolderFront = () => (
  <>
    <path d="M6 29a4 4 0 0 1 4-4.500H54A4 4 0 0 1 58 29L55.500 50.500a5 5 0 0 1-5 4.500H13.500a5 5 0 0 1-5-4.500Z" fill={mixHex(HUES.ochre, "#FFFFFF", 0.45)} />
    <path d="M7 28.500H57" stroke="#FFFFFF" strokeOpacity={0.6} />
  </>
);

const FolderShape = () => (
  <>
    <FolderBack />
    <rect x={15} y={14} width={33} height={26} rx={3} fill="#FFFFFF" transform="rotate(-4 32 26)" />
    <rect x={17} y={18} width={33} height={26} rx={3} fill="#F2ECE0" transform="rotate(3 34 30)" />
    <FolderFront />
  </>
);

/** The picture of a file: its preview when there is one, the cover of its kind otherwise. */
export const FilePicture = React.memo(function FilePicture({
  name,
  category,
  dark,
  size = 42,
  preview,
}: {
  name: string;
  category?: string;
  dark: boolean;
  size?: number;
  preview?: string | null;
}) {
  if (preview) {
    return (
      <img
        src={preview}
        alt=""
        width={size}
        height={size}
        decoding="async"
        draggable={false}
        className="ns-fade-in"
        style={{ width: size, height: size, borderRadius: Math.round(size * 0.24), objectFit: "cover", flexShrink: 0, display: "block" }}
      />
    );
  }
  const kind = fileKindOf(name, category);
  return (
    <svg viewBox="0 0 64 64" data-file={kind} aria-hidden="true" style={{ width: size, height: size, display: "block", flexShrink: 0 }}>
      <FileShape kind={kind} name={name} dark={dark} />
    </svg>
  );
});

/* ---------- Previews of photos ---------- */

/** The longest side of a kept preview: enough for the details pane, light enough to scroll. */
const PREVIEW_SIDE = 400;
const PREVIEWS_KEPT = 200;
const previews = new Map<string, Promise<string | null>>();

/** Decodes a picture once, off the page, and keeps a small copy. The large one is let go. */
async function shrink(url: string): Promise<string> {
  try {
    const image = new Image();
    image.src = url;
    await image.decode();
    const scale = PREVIEW_SIDE / Math.max(image.naturalWidth, image.naturalHeight);
    if (!(scale < 1)) return url;
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(image.naturalWidth * scale));
    canvas.height = Math.max(1, Math.round(image.naturalHeight * scale));
    canvas.getContext("2d")?.drawImage(image, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL("image/webp", 0.82);
  } catch {
    return url;
  }
}

/** A small preview of a photo on this computer, or null when there is none. Read once per file. */
export function loadPreview(path: string): Promise<string | null> {
  const known = previews.get(path);
  if (known) return known;
  if (previews.size >= PREVIEWS_KEPT) previews.delete(previews.keys().next().value as string);
  const loading = desktopApi
    .readImagePreview(path)
    .then((url) => (url ? shrink(url) : null))
    .catch(() => null);
  previews.set(path, loading);
  return loading;
}

/** The preview of one file, once it is there. */
export function usePreview(path: string | null | undefined, sizeBytes: number): string | null {
  const wanted = path && isTauriRuntime() && isPreviewableRasterImage(path, sizeBytes) ? path : null;
  const [shown, setShown] = useState<{ path: string; url: string | null } | null>(null);
  useEffect(() => {
    if (!wanted) return;
    let current = true;
    void loadPreview(wanted).then((url) => {
      if (current) setShown({ path: wanted, url });
    });
    return () => {
      current = false;
    };
  }, [wanted]);
  return shown && shown.path === wanted ? shown.url : null;
}

/* ---------- Empty pages ---------- */

export type PaperObjectName = "progress" | "send" | "history" | "devices" | "files" | "search";

/** One part of the object. It is drawn once on a layer of its own, and only that layer moves. */
function Part({ move, origin, delay, children }: { move?: string; origin?: string; delay?: number; children: React.ReactNode }) {
  return (
    <svg
      viewBox="0 0 370 162"
      width={370}
      height={162}
      aria-hidden="true"
      className={move ? `ns-part ns-part-${move}` : "ns-part"}
      style={{ transformOrigin: origin, animationDelay: delay ? `${delay}s` : undefined }}
    >
      {children}
    </svg>
  );
}

const at = (x: number, y: number, scale: number) => `translate(${x} ${y}) scale(${scale})`;

const Plane = ({ accent, dark }: { accent: string; dark: boolean }) => (
  <>
    <path d="M50-48L-50-6L-16 9Z" fill={dark ? "#F2ECE0" : "#FFFFFF"} />
    <path d="M50-48L-16 9L-10 46Z" fill={mixHex(accent, "#000000", 0.22)} />
    <path d="M50-48L-10 46L4 16Z" fill={accent} />
    <path d="M50-48L4 16L30 30Z" fill={dark ? "#D8D0C2" : "#EFE8DC"} />
  </>
);

/** The paper plane on its own. */
export const PaperPlane = ({ accent, dark }: { accent: string; dark: boolean }) => (
  <svg viewBox="-52 -50 104 98" aria-hidden="true" style={{ display: "block", width: "100%", height: "100%" }}>
    <Plane accent={accent} dark={dark} />
  </svg>
);

const Glass = ({ dark }: { dark: boolean }) => {
  const metal = dark ? "#B4B1A9" : "#3A3835";
  return (
    <>
      <path d="M14 14L30 30" stroke={metal} strokeWidth={8} strokeLinecap="round" />
      <circle r={19} fill="#FFFFFF" fillOpacity={dark ? 0.16 : 0.4} stroke={metal} strokeWidth={5} />
      <path d="M-10-6Q-6-13 2-13" fill="none" stroke="#FFFFFF" strokeWidth={3} strokeLinecap="round" opacity={0.7} />
    </>
  );
};

/** One large paper object on a calm ground, moving as the page it stands for would. */
export const PaperObject = React.memo(function PaperObject({ name, theme }: { name: PaperObjectName; theme: DesktopTheme }) {
  const dark = theme.isDark;
  const accent = theme.accentSolid;
  const paper = dark ? "#F1ECE0" : "#FFFFFF";
  const parts: Record<PaperObjectName, () => React.ReactNode> = {
    progress: () => (
      <>
        <Part>
          <g stroke={theme.textPrimary} strokeWidth={2} strokeLinecap="round" opacity={0.28}>
            {Array.from({ length: 48 }, (_, i) => (
              <path key={i} d="M185 29v7" transform={`rotate(${i * 7.5} 185 82)`} />
            ))}
          </g>
        </Part>
        <Part move="pulse">
          <path d="M178 72v20M192 72v20" stroke={accent} strokeWidth={6} strokeLinecap="round" />
        </Part>
        <Part move="orbit" origin="185px 82px">
          <g transform="translate(185 32) rotate(44) scale(.42)">
            <Plane accent={accent} dark={dark} />
          </g>
        </Part>
      </>
    ),
    send: () => (
      <>
        <Part>
          <Ground x={185} w={56} y={136} dark={dark} />
          <path d="M130 74L185 36L240 74Z" fill={mixHex(accent, "#000000", 0.25)} />
        </Part>
        <Part move="letter">
          <rect x={142} y={42} width={86} height={70} rx={5} fill={paper} stroke="#000000" strokeOpacity={0.14} />
          <path d="M154 58h38M154 68h58M154 78h50" stroke="#000000" strokeOpacity={0.18} strokeWidth={3} strokeLinecap="round" />
          <circle cx={214} cy={57} r={6} fill={accent} opacity={0.8} />
        </Part>
        <Part>
          <path d="M130 74V128a7 7 0 0 0 7 7H233a7 7 0 0 0 7-7V74L185 108Z" fill={accent} />
          <path d="M133 133L178 104M237 133L192 104" stroke="#000000" strokeOpacity={0.18} strokeWidth={2} />
        </Part>
      </>
    ),
    history: () => (
      <>
        <Part>
          <Ground x={170} w={54} y={142} dark={dark} />
        </Part>
        {(["fan2", "fan1", undefined] as const).map((move, i) => (
          <Part key={i} move={move} origin="170px 140px">
            <g transform={at(136 - i * 8, 38 + i * 2, 1.5)}>
              <Page ext={["", "doc", "txt"][i]} dark={dark} />
            </g>
          </Part>
        ))}
        <Part>
          <circle cx={228} cy={104} r={31} opacity={0.12} />
          <circle cx={228} cy={101} r={31} fill={paper} stroke={accent} strokeWidth={5} />
        </Part>
        <Part move="back" origin="228px 101px">
          <path d="M228 101V82" stroke="#1C1B19" strokeWidth={3.6} strokeLinecap="round" />
        </Part>
        <Part move="backslow" origin="228px 101px">
          <path d="M228 101H241" stroke={HUES.claret} strokeWidth={3.6} strokeLinecap="round" />
          <circle cx={228} cy={101} r={3.2} fill="#1C1B19" />
        </Part>
      </>
    ),
    devices: () => (
      <>
        <Part>
          <g transform={at(82, 42, 1.45)}>
            <DeviceShape kind="Laptop" hue={HUES.azure} dark={dark} />
          </g>
          <g transform={at(212, 46, 1.35)}>
            <DeviceShape kind="Phone" hue={HUES.pine} dark={dark} />
          </g>
        </Part>
        {["M188 74q9 13 0 26", "M199 66q15 21 0 42", "M210 58q20 29 0 58"].map((d, i) => (
          <Part key={d} move="wave" delay={i * 0.3}>
            <path d={d} fill="none" stroke={accent} strokeWidth={3} strokeLinecap="round" />
          </Part>
        ))}
        <Part move="seek">
          <Glass dark={dark} />
        </Part>
      </>
    ),
    files: () => (
      <>
        <Part>
          <Ground x={185} w={58} y={140} dark={dark} />
          <g transform={at(121, 12, 2)}>
            <FolderBack />
          </g>
        </Part>
        {(["peek", "peek2"] as const).map((move, i) => (
          <Part key={move} move={move} origin="185px 130px">
            <g transform={at(i === 0 ? 146 : 176, 32, 0.92)}>
              {i === 0 ? <View kind="lake" /> : <Page ext="pdf" dark={dark} />}
            </g>
          </Part>
        ))}
        <Part>
          <g transform={at(121, 12, 2)}>
            <FolderFront />
          </g>
        </Part>
      </>
    ),
    search: () => (
      <>
        <Part>
          <Ground x={185} w={44} y={142} dark={dark} />
          <g transform={at(131, 24, 1.8)}>
            <Page ext="" dark={dark} />
          </g>
        </Part>
        <Part move="seek">
          <Glass dark={dark} />
        </Part>
      </>
    ),
  };
  return (
    <div className="ns-paper-object" data-object={name} aria-hidden="true" style={{ background: theme.primaryContainer }}>
      <div className="ns-paper-stage">
        {[236, 172, 116].map((d, i) => (
          <span key={d} className="ns-paper-ring" style={{ width: d, height: d, background: accent, animationDelay: `${i * -0.9}s` }} />
        ))}
        {parts[name]()}
      </div>
    </div>
  );
});

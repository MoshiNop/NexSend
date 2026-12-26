# Design system

The visual language shared by the Android app, the desktop app and the Web Share page: a paper-coloured page, hairline cards, one accent, and type that does most of the work.

**Contents**

- [Principles](#principles)
- [Color](#color)
- [Type](#type)
- [Shape and spacing](#shape-and-spacing)
- [Motion](#motion)
- [Signature components](#signature-components)
- [Layout](#layout)
- [Accessibility](#accessibility)
- [Where it lives in the code](#where-it-lives-in-the-code)
- [Adding a palette or an accent](#adding-a-palette-or-an-accent)

---

## Principles

1. **One accent.** A single color marks the primary action, the selected device and live progress. Everything else is ink on paper.
2. **Type before decoration.** Large titles and one light figure, the transfer percentage, carry the hierarchy. There are no gradients, glows or illustrations beyond a faint wash of the accent in one corner.
3. **Quiet surfaces.** Cards are a lighter sheet on the page with a hairline edge. On the desktop, light cards add one soft, low shadow; dark cards have none.
4. **Everyday first.** Controls most people need are on the surface; the rest sit behind *Show advanced options*. Nothing a user has switched on is ever hidden from them.
5. **Say it in plain words.** Labels name what happens ("Send later", "Only paired devices"), never how it works. No protocol names, addresses or ports outside the network pages.
6. **A state is a choice in sight.** Whatever can be switched on is shown as one option of a list, so it can be switched to anything else from the same place.
7. **The user chooses the colors.** Mode, surface palette and accent are settings. No screen may assume claret on paper.

## Color

Three independent choices produce a theme: **mode** × **palette** × **accent**. All 48 combinations are tested for contrast.

### Surface palettes

| Palette | Light: page · card · fill | Dark: page · card · fill |
| :-- | :-- | :-- |
| **Paper** (default) | `#EFECE5` · `#FFFEFB` · `#E3DFD6` | `#0B0B0A` · `#1D1D1B` · `#30302C` |
| **Mist** | `#E9ECF0` · `#FFFFFF` · `#DCE1E7` | `#090B0E` · `#1A1E24` · `#2D323A` |
| **Sage** | `#E8ECE3` · `#FDFEFB` · `#DAE0D3` | `#090C09` · `#1A1F1A` · `#2C332C` |
| **Snow** | `#EFEFEF` · `#FFFFFF` · `#E2E2E2` | `#000000` · `#171717` · `#2A2A2A` |

Dark Snow is true black, for OLED screens.

### Accents

| Accent | Light | Dark |
| :-- | :-- | :-- |
| **Claret** (default) | `#A3423F` | `#E08C82` |
| **Ochre** | `#85601E` | `#E2B869` |
| **Pine** | `#2F6B52` | `#7CC7A2` |
| **Azure** | `#2C5F8F` | `#7FB2E3` |
| **Iris** | `#4F4FB0` | `#A3A4F2` |
| **Mulberry** | `#7E3F78` | `#CF94CB` |

The dark form of each accent is lighter, so it reads on a dark card and carries dark text when used as a fill. On Android 12 and later a seventh option, **System colors**, takes the accent from the system's own color scheme.

### Ink and derived colors

| Token | Light | Dark | Use |
| :-- | :-- | :-- | :-- |
| Ink | `#141412` | `#F6F4EE` | Primary text |
| Ink 2, Ink 3 | per palette | per palette | Secondary text; quiet labels |
| Inverse block | `#0E0E0C` | `#F6F4EE` | Selected chips and toasts: a block that inverts with the mode |
| Success | `#2C7152` | `#4FD895` | Verified, completed |
| Error | `#B3261E` | `#FFA198` | Failed, blocked, destructive |
| Warning | `#84601C` | `#E2B869` | Executable-file notices |

The status colors above are the Android values; the desktop uses close equivalents.

Everything else is computed from the three choices, never hand-picked per theme: the hairline and outline are ink at low opacity (plain white at low opacity on the dark desktop); the accent container is the card with 10% (light) or 14% (dark) of the accent mixed in; tinted tiles are the card with a little of their hue.

## Type

Two bundled variable fonts, both under the SIL Open Font License: **Geist** for text and **Geist Mono** for small capital labels and data.

| Role | Face | Android size | Notes |
| :-- | :-- | :-- | :-- |
| Display | Geist Medium | 54 sp | |
| Screen title | Geist Medium | 40 sp | Steps down automatically on narrow screens |
| Headline | Geist Medium | 34 sp | |
| Dial figure | Geist Light | 84 sp | The transfer percentage |
| Item title, button | Geist Medium | 14.5 sp | |
| Body | Geist Regular | 14 sp | |
| Label | Geist Mono Medium | 10.5 sp | Uppercase, widely spaced |

The desktop uses the same faces with a 13.5 px base.

Rules:

- Numbers use tabular figures, so speeds and percentages do not jitter.
- Uppercase mono labels are for short labels and details. **Never uppercase case-sensitive data**: paths, package names, addresses, codes.
- Nothing is downloaded: the fonts ship inside the two apps, and the system font covers scripts they lack. The Web Share page carries its own small copy with Latin letters only.

## Shape and spacing

| Element | Desktop | Notes |
| :-- | :-- | :-- |
| Card | 26 px radius | Hairline edge |
| Panel inside a card | 18 px | |
| Control | 14 px | Inputs, small tiles |
| Buttons, chips, segmented controls, status pills | Fully rounded | |

The Android app follows the same proportions. Spacing is built from multiples of 4.

## Motion

One curve for everything that moves, quick to leave and long to settle:

```css
--ns-ease: cubic-bezier(0.2, 0.8, 0.2, 1);
```

Two springier variants are reserved for small parts that should land with a slight overshoot: `cubic-bezier(0.3, 1.5, 0.5, 1)` for switch thumbs and `cubic-bezier(0.3, 1.7, 0.5, 1)` for check marks.

- Selection changes take about 220 to 250 ms on Android and in the palette and accent pickers. Desktop thumbs and navigation items glide for 350 to 420 ms.
- Only `transform` and `opacity` are animated where possible, so motion stays on the compositor.
- **Reduce motion** is a setting in both apps; the desktop also honours the operating system's preference. It turns animation off rather than slowing it down.

## Signature components

| Component | Where | Description |
| :-- | :-- | :-- |
| **Dock** | Android | A floating pill with four destinations and a round accent **+** in the middle. The active destination expands to show its label |
| **Tick dial** | Transfer | 72 ticks around a large percentage; ticks light up in turn and the leading one takes the accent |
| **Radar** | Home | Concentric rings with nearby devices placed around "you" and a slow sweep in the accent, one turn in 8 seconds. The sweep keeps turning after devices are found, because the app keeps looking. A button above it switches to a plain list, and the choice is kept |
| **Segmented control** | Everywhere | A pill track with a raised thumb for one-of-a-few choices |
| **Option list** | Both apps | One of a few choices with a line of explanation each and a tick on the chosen one: visibility, when files arrive, trust |
| **Panes** | Desktop | The menu of a screen, its view and, where it helps, a details pane. Each scrolls on its own |
| **Skin swatch** | Appearance | A miniature page and card in the palette's colors with a stroke of the current accent. The page is washed with the palette's hue stated plainly (sand for Paper, blue for Mist, green for Sage, white or grey for Snow), so the four are told apart at a glance |
| **Accent dot** | Appearance | A disc of the accent; the chosen one gains a ring and a check |
| **Mono label** | Everywhere | Small uppercase Geist Mono, for section headers and metadata |

## Layout

| Surface | Structure |
| :-- | :-- |
| **Android phone** | Top bar, scrolling content, floating dock. Settings and Network are pushed screens |
| **Android, wide** | A side rail replaces the dock |
| **Desktop** | A frame that never scrolls: sidebar, toolbar, and the panes of the open screen. The window can shrink to 720 × 520, where the sidebar becomes a strip at the bottom; the layout adapts at 1100, 1000, 820 and 600 px |
| **Web Share page** | The Paper landscape fills the screen and stays still while the cards scroll over it. The title is large only while a visitor waits for approval. Two columns of cards, or one below 760 px with the shared files first |

## Accessibility

Contrast is checked by tests for every mode, palette and accent:

| Pair | Minimum |
| :-- | :-- |
| Primary text on page, card and tinted surfaces | 7 : 1 |
| Secondary text on page and card | 4.5 : 1 |
| Accent as text on the card (and on the page, on Android) | 4.5 : 1 |
| Label on an accent-filled button | 4.5 : 1 |
| Icons on tinted tiles | 3 : 1 |

Also:

- Icon-only buttons carry accessible names.
- One-of-many choices expose their selected state to assistive technology.
- Keyboard focus is visible on desktop controls.
- The Android gallery renders each screen at 320 dp wide with a 1.3× font scale and reports clipped or overlapping text.

> [!NOTE]
> A lighter Ochre would look closer to gold, but it fails as text: `#8A6420` reaches only 4.47 : 1 on the Sage page. NexSend uses `#85601E`, which passes on every light page color.

## Where it lives in the code

| Platform | Tokens | Components |
| :-- | :-- | :-- |
| Android | `ui/theme/NexSendTheme.kt` (`SoftSkin`, `SoftAccent`, `SoftColors`, `SoftType`) | `ui/soft/SoftPrimitives.kt`, `ui/soft/SoftVisuals.kt`, `ui/components/ReceiveChoices.kt` |
| Desktop | `src/theme.ts` (`UI_SKINS`, `UI_ACCENTS`, `resolveDesktopTheme`) | `src/styles/nexsend.css`, `src/components/screens/` |
| Web Share | CSS variables at the top of `apps/web-share/index.html` | Same file |
| Engine | `ui_skin`, `ui_accent` and `theme` in `settings.rs` | |

Tests: `SoftDesignSystemTest.kt` on Android and the theme tests in `desktop_ui.test.tsx`.

The Web Share page has its own light, dark and automatic modes in the Paper palette with the Claret accent. It uses the same dunes, paper plane and tick dial as the Android app, drawn as SVG inside the page. It does not follow the host's palette or accent.

## Adding a palette or an accent

1. **Engine.** Add the name to `UI_SKINS` or `UI_ACCENTS` in `crates/nexsend-core/src/settings.rs`. Unknown names fall back to the default, so older apps keep working.
2. **Android.** Add an entry to `SoftSkin` or `SoftAccent` with its light and dark values.
3. **Desktop.** Add the same entry to `UI_SKINS` or `UI_ACCENTS` in `theme.ts`.
4. **Run the tests.** The contrast tests cover the new combinations automatically. If one fails, adjust the color; do not lower the threshold.
5. **Look at it.** Render the Android gallery with `-Pgallery.skin=` or `-Pgallery.accent=`, in light and dark.

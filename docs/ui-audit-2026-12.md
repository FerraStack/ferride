# Interface audit, December 2026

Scope: every Compose screen, dialog, menu, panel, the command palette, the editor chrome and the Settings
editor of the Android app (`android/app/src/main/java/dev/ferride/ui/`), plus the activity and theme
(`MainActivity.kt`, `res/values*/themes.xml`). Base: `main` at the 1.0.0 release preparation.

## How it was done

- Read all UI source files end to end and traced the states: empty, loading, error, long text, large font
  scale, landscape, tablet, IME open, edge-to-edge insets, system bars, TalkBack semantics.
- Opened the screenshots of the last merged pull request that carries a complete set (PR #54, CI run
  `44916720700`, branch `ci-screenshots`, directory `pr-54/44916720700/`), light and dark: phone and tablet
  editor, explorer (+ menu), find, IME, palette, quick open, settings, terminal, welcome, source control (+
  branches, clone, sign-in, empty, SAF), problems, outline, encoding, selection, language samples and the
  emulator shots.
- Evidence is a screenshot file (in that directory) or `file:line` **on the base commit**, before the fixes.
  Line numbers in the Evidence column refer to the base.

Severity: **P0** crash / unusable, **P1** core flow broken, **P2** visible bug, **P3** polish.
**Confirmed** = seen in a screenshot or fully determined by the code path and a unit test.
**Unconfirmed** = derived from the code; it needs a device or emulator (TalkBack, real IME, system bars, large
font scale), which this audit did not run. Those fixes carry a screenshot or semantics test where one is
possible.

Limits of the evidence: the Roborazzi screenshots are JVM renders without system bars, a real IME or TalkBack,
so insets, status bar icon colours and screen reader behaviour cannot be confirmed from them. The emulator
screenshots (`emulator_*`) do show correct insets: the title bar sits below the status bar and the status bar
and activity bar clear the gesture bar (`emulator_editor_dark.png`). That image also shows a system
"launcher isn't responding" dialog over the app; that comes from the CI emulator, not from Ferride.

No P0 (crash / unusable) was found.

## Bugs

| ID | Screen / state | Problem | Evidence | Sev | Where | Status |
|---|---|---|---|---|---|---|
| UI-001 | Settings → Editor: Font Size / Tab Size | A number can't be typed. Each keystroke is clamped to the allowed range and applied at once, which resets the box: deleting the `4` of `14` leaves `1`, which becomes `6`; typing `20` from an empty box gives `6` then `48`. | `SettingsEditor.kt:298-312` (`text.toIntOrNull()?.let(onChange)` → `coerceIn` → `remember(value)` resets the text). Confirmed by trace. | P1 | phone, tablet, light, dark | **Fixed**: only in-range values are applied while typing, leaving the box restores the saved value. Test: `UiAuditTest.numberInputAppliesOnlyValuesInsideTheRange`, `fontSizeCanBeTypedWithATransientOutOfRangeDigit` |
| UI-002 | Editor → Find widget, Find/Replace field, soft keyboard | The keyboard's action key (shown as Search) does nothing: `onSearch = {}`. Enter in VS Code goes to the next match / replaces. | `FindWidget.kt:119`. Confirmed by code. | P2 | phone, light, dark | **Fixed**: Find → next match, Replace → replace current. Test: `UiAuditTest.findFieldSearchKeyMovesToTheNextMatch` |
| UI-003 | Editor → Find widget open, system Back | Back leaves the app: every other overlay has a `BackHandler`, Find has none (only a hardware Esc closes it). | `EditorArea.kt:154-156`, `WorkbenchState.kt:1222-1230` (`escape()` is key-event only). Confirmed by code. | P2 | phone, light, dark | **Fixed**: Back closes Find first. Test: `UiAuditTest.backClosesTheFindWidgetBeforeLeavingTheApp` |
| UI-004 | System bars, theme differs from the system mode | `enableEdgeToEdge()` picks status/navigation bar icon colours from the *system* dark mode, but the workbench theme can differ (Settings → Color Theme, or a user theme): light icons on the light title bar, or dark icons on the dark one. | `MainActivity.kt:209`; no appearance code anywhere in `ui/`. **Unconfirmed** (needs a device). | P2 | phone, tablet | **Fixed**: `SystemBarAppearance` sets the icon colours from the workbench theme. Test: `UiAuditTest.systemBarIconsFollowTheWorkbenchTheme` |
| UI-005 | Light theme, file icons everywhere (explorer, tabs, breadcrumbs, search, SCM, palette) | The badge palette is tuned for dark backgrounds. On the light side bar `JS` (yellow, about 1.5:1), `{}`, shell, `RS`, `M↓` and the grey `⚙`/`≡` are barely readable. | `Common.kt:68-92`; `phone_explorer_light.png` (`RS`, `M↓`, `Cargo.toml`), `tablet_workbench_light.png`. Contrast measured. | P2 | light | **Fixed**: badges are darkened on light themes (≥ 3:1). Test: `UiAuditTest.fileBadgesStayLegibleOnTheLightSideBar`; screenshots `ui_explorer_badges_{light,dark}` |
| UI-006 | Search view, result summary | "1 results in 1 files". | `SideBar.kt:382`. Confirmed. | P3 | all | **Fixed**. Test: `UiAuditTest.searchSummaryUsesTheSingular` |
| UI-007 | Status bar, icon-only items (notifications bell, sync spinner, publish cloud) | No accessible name: TalkBack announces an unlabeled button. | `Bars.kt:309`, `Bars.kt:346`, `Bars.kt:352` (`StatusItem(icon, null)` → `contentDescription = null`). | P2 | phone, tablet | **Fixed**: named "Notifications", "Syncing", "Sync Changes", "Publish Branch". Covered by the status bar screenshots and the semantic names in code |
| UI-008 | Status bar, `LF` (tablet) | Dead button: tapping it does nothing (`{}`), but it is announced and highlighted as a button. | `Bars.kt:304`; `tablet_workbench_light.png`. Confirmed. | P3 | tablet | **Fixed**: plain label (there is no end-of-line picker). |
| UI-009 | Status bar, long branch name or large font | The row has fixed 24 dp height and no shrinking: a long branch name pushes the cursor position, language and bell out of the window; at 150–200 % font the 12 sp text is cut. | `Bars.kt:273`, `Bars.kt:276-288`. **Unconfirmed** (no screenshot of this state existed). | P2 | phone, light, dark | **Fixed**: left group takes the remaining width, the branch label ellipsizes, height grows with the font. Screenshots `ui_status_long_branch_{light,dark}` |
| UI-010 | Title bar command center, long folder name | The folder name is clipped at the pill edge without an ellipsis and runs under the search icon; the pill is fixed 26 dp. | `Bars.kt:250`, `Bars.kt:241`. Confirmed by code. | P3 | phone, tablet | **Fixed** (ellipsis, minimum height) |
| UI-011 | Symbols row above the keyboard | Keys are read as "rightwards arrow", "⇥"…, the alternates popup offset is a hard-coded `-140` **pixels** (overlaps the key on high-density screens), and the keys are 44 dp. | `Bars.kt:450`, `Bars.kt:456`, `Bars.kt:442`; `phone_ime_light.png`. | P2 | phone | **Fixed**: named buttons, popup lift in dp, 48 dp keys |
| UI-012 | Explorer rows, Recent folders on the Welcome page | The tap is a raw pointer gesture (`detectTapGestures`), so there is no click action for a screen reader to trigger; folders don't say open/closed. | `SideBar.kt:210-224`, `WelcomePage.kt:133-146`. **Unconfirmed** (needs TalkBack). | P2 | phone, tablet | **Fixed**: `onClick` action + Expanded/Collapsed state on the same nodes |
| UI-013 | Save-changes dialog (three buttons), Source Control confirm dialog | The buttons sit in a non-wrapping `Row`; at a large font scale or a narrow dialog they run past the dialog edge. | `Workbench.kt:184-189`, `ScmOverlays.kt:91-103`. **Unconfirmed**. | P2 | phone, light, dark | **Fixed**: `DialogButtonRow` (wraps, right-aligned). Screenshots `ui_close_dialog_font150_{light,dark}` |
| UI-014 | Editor area with no tab open | The plain Welcome view doesn't scroll: in landscape (≈ 300 dp of height) or at a large font the five links are cut at the top and bottom; the links are 35 dp high; its tagline ("A code editor for your phone") differs from the Welcome page ("Editing evolved, in your pocket"). | `EditorArea.kt:307-331` vs `WelcomePage.kt:67`. **Unconfirmed** for the landscape cut. | P2 | phone landscape, light, dark | **Fixed**: scrolls, 48 dp rows, one tagline. Screenshots `ui_empty_landscape_{light,dark}` |
| UI-015 | Settings checkboxes, "Remember on this device" | The check mark is the only accessible state (an unchecked box says nothing), the label of the sign-in checkbox doesn't toggle it, and the settings row isn't a checkbox for TalkBack. | `SettingsEditor.kt:263-293`, `ScmOverlays.kt:263-270`. | P2 | all | **Fixed**: toggleable rows with the checkbox role |
| UI-016 | Every Codicon icon without a description (chevrons, tree icons, outline) | The glyph is a private-use character; a screen reader reads it as an unknown symbol. | `Codicons.kt:58-61` (the Text node stays in the merged semantics). | P2 | all | **Fixed**: the glyph text is hidden from accessibility unless a description is given |
| UI-017 | Editor tabs | The selected tab isn't exposed, the unsaved dot has no name, and a very long file name makes the tab as wide as the file name (the close button leaves the screen). | `EditorArea.kt:225-262`. | P3 | all | **Fixed**: tab role + selected, "Unsaved changes", 240 dp maximum with an ellipsis |
| UI-018 | Bottom panel tabs, Problems list | Panel tabs have no tab role / selected state; a long file name in Problems pushes the count badge out and messages are cut without an ellipsis. | `Panel.kt:70`, `Panel.kt:338-340`, `Panel.kt:359-369`; `tablet_problems_light.png`. | P3 | all | **Fixed** |
| UI-019 | Search view | Toggles (Aa, ab, .*) are 24 dp, have no role/state; the query field has no accessible name; long file names and hit lines are clipped without an ellipsis. | `SideBar.kt:430-436`, `SideBar.kt:361-370`, `SideBar.kt:392-394`. | P3 | phone, tablet | **Fixed** (switch role + On/Off, field names, ellipsis) |
| UI-020 | Source Control view | The git status letter (M/A/D/U) is the colour-only cue and is read as a bare letter; group headers don't say expanded/collapsed; the Loading state is a blank view. | `SourceControlView.kt:391`, `SourceControlView.kt:334`, `SourceControlView.kt:151`. | P3 | all | **Fixed** ("Modified", …, Expanded/Collapsed, an indeterminate progress bar while loading). Test: `UiAuditTest.gitStatusLettersAreSpelledOutForScreenReaders` |
| UI-021 | Message toast ("Couldn't open the folder…") | Disappears after 4 s and is never announced by a screen reader. | `Workbench.kt:193-210`. | P3 | all | **Fixed** (polite live region) |
| UI-022 | Cold start in light mode | The window background is hard-coded `#1F1F1F`, so a light-mode user sees a dark flash until the first frame. | `res/values/themes.xml:4`. | P3 | light | **Fixed**: `#FFFFFF`, dark kept in `values-night` |
| UI-023 | Completion popup / hover card close icon | 14 dp and 16 dp touch targets. | `EditorArea.kt:395`, `EditorArea.kt:486`. | P3 | phone, tablet | **Fixed** (32 dp target around the icon) |
| UI-024 | Text fields: command palette, settings search, find, quick input, settings numbers | No accessible name (the placeholder is a separate text node). | `CommandPalette.kt:135`, `SettingsEditor.kt:197`, `FindWidget.kt:112`, `ScmOverlays.kt:150`. | P3 | all | **Fixed** (name = placeholder) |
| UI-025 | Settings dropdown, language Start/Stop/Restart links, tab close | Clickable text/boxes without a role. | `SettingsEditor.kt:331`, `SideBar.kt:487-498`. | P3 | all | **Fixed** |

## Deferred

| ID | Screen / state | Problem | Evidence | Sev | Status |
|---|---|---|---|---|---|
| UI-D1 | Dense desktop-style controls | Touch targets below 48 dp: title bar icons (36), explorer actions (32×28), tree rows (30), status bar (24), panel tabs (36), SCM row actions (28), find widget (26–28), palette rows (~34), selection toolbar (36), Settings inputs (28), tab close (32). | `Bars.kt:217`, `SideBar.kt:192`, `Panel.kt:66`, `FindWidget.kt:56`, `SelectionToolbar.kt:68` | P3 | **Deferred**: the density is the VS Code look the app matches on purpose; enlarging them is a layout redesign, not a bug fix. Only the cheap targets (symbols row, welcome links, popup closers) were enlarged. |
| UI-D2 | All screens | Every user-visible string is a Kotlin literal; `strings.xml` only has `app_name`. | `res/values/strings.xml` | P3 | **Deferred**: the app ships English only; moving ~300 strings to resources is a separate mechanical change. |
| UI-D3 | Drawer, palette, quick input, find | A modal overlay doesn't make the content behind it inert for TalkBack's linear navigation (the scrim only swallows touches). | `Workbench.kt:131-137`, `CommandPalette.kt:94-100`. **Unconfirmed.** | P3 | **Deferred**: needs the overlays restructured into traversal groups; risk of changing focus order for keyboard users. |
| UI-D4 | Phone landscape with panel and IME open | The panel keeps 38 % of the height, leaving the editor almost no room above the keyboard. | `Workbench.kt:107`, `Workbench.kt:120-122`. **Unconfirmed.** | P3 | **Deferred**: needs a layout decision (collapse the panel while typing in the editor). |
| UI-D5 | Explorer, tablet | Files at the root are indented 14 dp less than folder names beside them (file icon column vs chevron column). | `tablet_workbench_light.png` (`Cargo.toml` vs `scripts`) | P3 | **Deferred**: cosmetic; alignment rules differ between VS Code themes. |
| UI-D6 | Welcome page, Recent | The folder location column starts at a different x for every row. | `phone_welcome_light.png` | P3 | **Deferred**: cosmetic. |
| UI-D7 | Symbols row | Undo/Redo sit past the visible keys with no hint that the row scrolls. | `phone_ime_light.png` | P3 | **Deferred**: needs a design for the affordance. |
| UI-D8 | Colours | Some colours are literals outside `LocalWorkbenchColors`: the file badge palette, the scrim (`Color.Black`), bracket colours, the editor's built-in defaults. | `Common.kt:66-94`, `Common.kt:134-138`, `CodeEditorView.kt:90` | P3 | **Deferred**: intentional fixed palettes (the badge palette now adapts to light themes, see UI-005). |
| UI-D9 | Settings, 600–719 dp wide | No table of contents (it appears from 720 dp). | `SettingsEditor.kt:186` | P3 | **Deferred**: design choice. |

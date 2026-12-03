# Jewel Release Notes

## v0.44 (2026-11-26)

| Min supported IJP versions | Compose Multiplatform version |
|----------------------------|-------------------------------|
| 2026.3.1                   | 1.13.0-beta01                 |

### ⚠️ Important Changes

* **[JEWEL-1457](https://youtrack.jetbrains.com/issue/JEWEL-1457)** On macOS, `jewel-int-ui-standalone` now calls the
  native APIs through the JDK's Foreign Function & Memory API instead of JNA
  ([#3751](https://github.com/JetBrains/intellij-community/pull/3751))
  * The POM still declares JNA, so an app that gets JNA through Jewel keeps working. A future release removes this
    dependency. If your app uses JNA, add it to your own dependencies now.
  * Native calls from an unnamed module print a "restricted method" warning unless native access is enabled. Start
    your app with `--enable-native-access=ALL-UNNAMED`, or add `Enable-Native-Access: ALL-UNNAMED` to the manifest of
    an executable JAR.
* **[JEWEL-1472](https://youtrack.jetbrains.com/issue/JEWEL-1472)** `DefaultMarkdownBlockRenderer.resolveImages` no
  longer runs for blocks without images. If you override it, it now sees only blocks that contain at least one image
  ([#3756](https://github.com/JetBrains/intellij-community/pull/3756))
* **[JEWEL-1226](https://youtrack.jetbrains.com/issue/JEWEL-1226)** On Windows and Linux, clicking a scrollbar track
  now pages towards the click instead of jumping to it, matching the Swing scrollbar, which reserves the jump for a
  middle click. Only macOS has a system preference for this. This affects every `VerticalScrollbar` and
  `HorizontalScrollbar`, not only the new indicator
  ([#3637](https://github.com/JetBrains/intellij-community/pull/3637))
* **[JEWEL-1226](https://youtrack.jetbrains.com/issue/JEWEL-1226)** Holding the mouse down on a scrollbar track now
  repeats the scroll every 60 ms instead of every 100 ms, matching the Swing scrollbar in the IDE. This affects
  every `VerticalScrollbar` and `HorizontalScrollbar`, not only the new indicator
  ([#3637](https://github.com/JetBrains/intellij-community/pull/3637))

### New features

* **[JEWEL-1226](https://youtrack.jetbrains.com/issue/JEWEL-1226)** Introduced an experimental
  `Modifier.scrollIndicator()` that draws a Jewel-styled scrollbar over any scrollable content, without the layout
  constraints of a scrollable container. It works with any `ScrollableState` that exposes a `ScrollIndicatorState`,
  including scroll, lazy list, lazy grid, lazy staggered grid, and pager states, and it matches the Swing scrollbar
  behaviour. A collapsed overlay track does not take clicks, and hover expand/collapse waits default to Swing's
  150 ms and 300 ms. See the
  [scroll indicator guide](https://github.com/JetBrains/intellij-community/blob/master/platform/jewel/docs/scroll-indicator.md)
  for usage and guidance on when to prefer a scrollable container instead
  ([#3637](https://github.com/JetBrains/intellij-community/pull/3637))
* **[JEWEL-1226](https://youtrack.jetbrains.com/issue/JEWEL-1226)** `ScrollbarVisibility` gains `expandDelay` and
  `collapseDelay`. The new indicator consumes them. The `WhenScrolling` styles default them to 150 ms and 300 ms.
  `VerticalScrollbar` and `HorizontalScrollbar` do not read them yet
  ([#3637](https://github.com/JetBrains/intellij-community/pull/3637))

### Bug fixes

* **[JEWEL-1459](https://youtrack.jetbrains.com/issue/JEWEL-1459)** `JBPopupRenderer` now measures the popup content
  in an invisible popup window before it shows the popup. It no longer uses reflection on the `ComposePanel` internals
  ([#3715](https://github.com/JetBrains/intellij-community/pull/3715))
* **[JEWEL-1472](https://youtrack.jetbrains.com/issue/JEWEL-1472)** Markdown paragraphs and headings without inline
  images no longer allocate snapshot state when they render. The initial composition of long Markdown documents is
  faster ([#3756](https://github.com/JetBrains/intellij-community/pull/3756))
* **[JEWEL-1473](https://youtrack.jetbrains.com/issue/JEWEL-1473)** Fixed `GitHubAlertProcessorExtension` crashing with
  `StringIndexOutOfBoundsException` when parsing lines with tab-indented list items or blockquotes. Also fixed the
  parsing of alerts indented with up to three spaces or inside tab-indented blocks
  ([#3746](https://github.com/JetBrains/intellij-community/pull/3746))
* **[JEWEL-1475](https://youtrack.jetbrains.com/issue/JEWEL-1475)** `SimpleCodeHighlighter` no longer throws a
  `StackOverflowError` on a code block with a long string, comment, number or CSS identifier. Before, a token of a few
  thousand characters crashed the highlighting thread, and the error reached the composition
  ([#3753](https://github.com/JetBrains/intellij-community/pull/3753))
* **[JEWEL-1475](https://youtrack.jetbrains.com/issue/JEWEL-1475)** The CSS grammar now ends a block comment at the
  first `*/`. Before, a comment that ended in `**/` was not highlighted, or it colored the code up to the next comment
  ([#3753](https://github.com/JetBrains/intellij-community/pull/3753))
* **[JEWEL-1483](https://youtrack.jetbrains.com/issue/JEWEL-1483)** Fixed `Slider` swapping `thumbSize.width` and
  `thumbSize.height` when it calculates its minimum width and vertical track position. Tracks now center vertically on
  non-square thumbs, and the minimum width scales with the thumb width
  ([#3777](https://github.com/JetBrains/intellij-community/pull/3777))
* **[JEWEL-973](https://youtrack.jetbrains.com/issue/JEWEL-973)** Markdown code blocks in the IDE now highlight
  languages from Markdown plugin code fence providers
  ([#3704](https://github.com/JetBrains/intellij-community/pull/3704))
* **[JEWEL-1449](https://youtrack.jetbrains.com/issue/JEWEL-1449)** Fixed the alpha of nested icon layers on the new
  Icons API. A nested layer now multiplies its alpha by the alpha of its parent layer. Before, it ignored the alpha
  of the parent ([#3687](https://github.com/JetBrains/intellij-community/pull/3687))

## v0.43 (2026-11-17)

| Min supported IJP versions | Compose Multiplatform version |
|----------------------------|-------------------------------|
| 2026.3.1                     | 1.13.0-beta01                 |

### ⚠️ Important Changes

* **[JEWEL-1458](https://youtrack.jetbrains.com/issue/JEWEL-1458)** Jewel now builds against **Compose Multiplatform
  1.13.0-beta01** ([#3716](https://github.com/JetBrains/intellij-community/pull/3716))
* **[JEWEL-1295](https://youtrack.jetbrains.com/issue/JEWEL-1295)** If you subclass `DefaultTreeViewPointerEventAction`
  and override `toggleKeySelection` or `onExtendSelectionToKey`, Cmd/Ctrl + click and Shift + click now call your
  overrides, which the tree previously skipped. Check that your overrides behave correctly when the tree calls them
  ([#3675](https://github.com/JetBrains/intellij-community/pull/3675))
* **[JEWEL-225](https://youtrack.jetbrains.com/issue/JEWEL-225)** Source-breaking: the `DefaultComponentStyling`
  constructor has a new `onOffButtonStyle` parameter with no default value. A call without it no longer compiles. Pass
  an `OnOffButtonStyle`, for example `OnOffButtonStyle.light()` or `OnOffButtonStyle.dark()`. `ComponentStyling.light()`
  and `dark()` give the new parameter a default value, so their callers compile unchanged
  ([#3690](https://github.com/JetBrains/intellij-community/pull/3690))

### New features

* **[JEWEL-225](https://youtrack.jetbrains.com/issue/JEWEL-225)** Added the `OnOffButton` component, a toggle that
  matches the IntelliJ Platform's New UI toggle. It paints the platform `toggle*.svg` images, so in the IDE it follows
  the theme's `toggle-*` colors and any toggle images the theme replaces
  ([#3690](https://github.com/JetBrains/intellij-community/pull/3690))
* **[JEWEL-225](https://youtrack.jetbrains.com/issue/JEWEL-225)** Added the `ColorKeyPaletteReplacement` painter hint,
  which recolors SVG elements that name a theme color in a `color-fill-key` or `color-stroke-key` attribute
  ([#3690](https://github.com/JetBrains/intellij-community/pull/3690))
* **[JEWEL-1443](https://youtrack.jetbrains.com/issue/JEWEL-1443)** Added
  `Coil3ImageRendererExtension.withIdeDefaultLoader()` to the Markdown bridge styling module. Its image loader fetches
  remote images using the IDE proxy settings (PAC and automatic detection included), proxy authentication, and trusted
  certificates. Use it instead of `withDefaultLoader()` when Jewel runs inside an IntelliJ Platform application
  ([#3673](https://github.com/JetBrains/intellij-community/pull/3673))
* **[JEWEL-1443](https://youtrack.jetbrains.com/issue/JEWEL-1443)** Added a
  `Coil3ImageRendererExtension.withDefaultLoader(context, imageLoaderBuilder)` overload, so you can customize the
  default image loader, for example by registering your own network fetcher
  ([#3673](https://github.com/JetBrains/intellij-community/pull/3673))

### Bug fixes

* **[JEWEL-1295](https://youtrack.jetbrains.com/issue/JEWEL-1295)** Right-clicking a row in `BasicLazyTree`, `LazyTree`,
  and the selectable lazy columns no longer toggles it or selects a range when Cmd/Ctrl or Shift is held.
  Right-clicking a selected row keeps the current selection, and right-clicking an unselected row selects just that
  row, like in the IntelliJ Platform tree ([#3675](https://github.com/JetBrains/intellij-community/pull/3675))
* **[JEWEL-1295](https://youtrack.jetbrains.com/issue/JEWEL-1295)** `SelectableLazyListState.isKeyboardNavigating` now
  goes back to `false` when the user clicks a row in a selectable lazy column. Previously, it only did that in trees
  ([#3675](https://github.com/JetBrains/intellij-community/pull/3675))
* **[JEWEL-1452](https://youtrack.jetbrains.com/issue/JEWEL-1452)** Fixed the translucent colors in the standalone theme
  palettes (`DefaultColorPalette` and the `IntUiLightTheme`/`IntUiDarkTheme` color palettes). The palette generator
  read the `#RRGGBBAA` theme values as if they had no alpha, so, for example, the Islands `transparent` color was drawn
  as a faint tint, and the dark `toggle-*` colors were wrong. These colors now have the same alpha as in the IntelliJ
  Platform ([#3686](https://github.com/JetBrains/intellij-community/pull/3686))
* **[JEWEL-1454](https://youtrack.jetbrains.com/issue/JEWEL-1454)** Arrow keys now navigate menus rendered by
  `JDialogRenderer`: Up and Down move between menu items instead of the owner window's components, and Right opens a
  submenu. A submenu now receives its keys, instead of its parent menu taking them
  ([#3700](https://github.com/JetBrains/intellij-community/pull/3700))
* **[JEWEL-1454](https://youtrack.jetbrains.com/issue/JEWEL-1454)** Popups rendered by `JDialogRenderer` now close when
  you switch to another application, like the IDE's popups
  ([#3700](https://github.com/JetBrains/intellij-community/pull/3700))
* **[JEWEL-1459](https://youtrack.jetbrains.com/issue/JEWEL-1459)** Fixed the custom popup renderers (`JBPopupRenderer`
  and `JDialogRenderer`) briefly showing popups at screen `(0, 0)` with a `1x1` size before moving and resizing them to
  their target bounds ([#3705](https://github.com/JetBrains/intellij-community/pull/3705))
* **[JEWEL-1462](https://youtrack.jetbrains.com/issue/JEWEL-1462)** Clicking a hovered submenu item in `PopupMenu` now
  keeps the submenu open instead of closing it ([#3710](https://github.com/JetBrains/intellij-community/pull/3710))
* **[JEWEL-1464](https://youtrack.jetbrains.com/issue/JEWEL-1464)** Custom-rendered popups and menus no longer take the
  native window focus from the owner window when they open or when you click inside them
  ([#3712](https://github.com/JetBrains/intellij-community/pull/3712))
* **[JEWEL-1464](https://youtrack.jetbrains.com/issue/JEWEL-1464)** Fixed the `MenuComboBox` popup closing immediately
  when opened with a pre-selected item under the custom popup renderer
  ([#3712](https://github.com/JetBrains/intellij-community/pull/3712))
* **[JEWEL-1464](https://youtrack.jetbrains.com/issue/JEWEL-1464)** Fixed keyboard navigation and `Escape` dismissal
  across nested submenus and popups under `JDialogRenderer` and `JBPopupRenderer`
  ([#3712](https://github.com/JetBrains/intellij-community/pull/3712))
* **[JEWEL-1464](https://youtrack.jetbrains.com/issue/JEWEL-1464)** Clicking a toggle button in the owner window now
  closes an open focusable popup without immediately reopening it
  ([#3712](https://github.com/JetBrains/intellij-community/pull/3712))
* **[JEWEL-1464](https://youtrack.jetbrains.com/issue/JEWEL-1464)** The pressed menu item background now matches the
  focused background color in the standalone and bridge themes
  ([#3712](https://github.com/JetBrains/intellij-community/pull/3712))

### Deprecated API

Binary compatibility is kept. The old signatures below stay as hidden deprecated overloads, so code compiled against
0.42 still runs. Source code cannot call them. See ⚠️ Important Changes for the source migration.

* **[JEWEL-225](https://youtrack.jetbrains.com/issue/JEWEL-225)** `ComponentStyling.light()`/`dark()` and the
  `DefaultComponentStyling` constructor without `onOffButtonStyle`
  ([#3690](https://github.com/JetBrains/intellij-community/pull/3690))

## v0.42 (2026-10-08)

| Min supported IJP versions | Compose Multiplatform version |
|----------------------------|-------------------------------|
| 2026.3 EAP                 | 1.12.1                        |

Jewel 0.42 is the first release targeting exclusively the 2026.3 IntelliJ Platform. As announced in 0.41, this is the
window in which long-deprecated APIs are removed; do not expect this release to be cherry-picked into 2026.2.

### ⚠️ Important Changes

* **[JEWEL-1446](https://youtrack.jetbrains.com/issue/JEWEL-1446)** Jewel now builds against **Compose Multiplatform
  1.12.1**
* **[JEWEL-1323](https://youtrack.jetbrains.com/issue/JEWEL-1323)** The long-deprecated APIs that were removed in 0.40
  and restored in 0.41 for binary compatibility are removed again, this time definitively
  ([#3517](https://github.com/JetBrains/intellij-community/pull/3517))
  * See the [migration guide](#migration-guide-for-removed-apis) below if you still use any of them.
* **[JEWEL-1402](https://youtrack.jetbrains.com/issue/JEWEL-1402)** Removed public APIs that were deprecated before the
  first Jewel release targeting IJP 2026.1 (Jewel 0.32). APIs deprecated in Jewel 0.32–0.41 are unchanged.
  ([#3625](https://github.com/JetBrains/intellij-community/pull/3625))
  * `ui`: the `VerticallyScrollableContainer` and `HorizontallyScrollableContainer` overloads taking `LazyListState` or
    `LazyGridState` were removed; use the overloads taking `ScrollableState`. The hidden `LazyTree` and `TabStrip`
    overloads without `interactionSource` were removed; use the ones that take it.
  * `foundation`: the hidden `BasicLazyTree` and `SelectableLazyColumn` overloads without `interactionSource` were
    removed. The remaining `SelectableLazyColumn` entry points are still deprecated in favour of
    `SingleSelectionLazyColumn` and `MultiSelectionLazyColumn`.
* **[JEWEL-1345](https://youtrack.jetbrains.com/issue/JEWEL-1345)** Removed the deprecated Markdown renderer APIs:
  `MarkdownBlock.HtmlBlock`, the legacy lowercase `MarkdownBlockRenderer.render(...)` overloads, and the legacy
  HTML/thematic-break rendering shims ([#3560](https://github.com/JetBrains/intellij-community/pull/3560))
  * `MarkdownStyling.HtmlBlock` and its factory helpers are deprecated rather than removed, to keep source and binary
    compatibility; the styling they carry is ignored.
* **[JEWEL-1437](https://youtrack.jetbrains.com/issue/JEWEL-1437)** Following the IntelliJ Platform icons API rename,
  the `Icon` composable overload that takes a platform icon descriptor is now `Icon(iconDescriptor: IconDescriptor, …)`
  instead of `Icon(icon: Icon, …)`. Update the parameter name if you pass it by name, and use
  `com.intellij.platform.icons.IconDescriptor` / `iconDescriptor { … }` instead of `Icon` / `icon { … }`
  ([#3644](https://github.com/JetBrains/intellij-community/pull/3644))
  * The `IconKey`-based `Icon` overloads are not affected.
* **[JEWEL-1029](https://youtrack.jetbrains.com/issue/JEWEL-1029)** `MenuMetrics.menuMargin` moved to
  `PopupContainerStyle.metrics.menuMargin` ([#3409](https://github.com/JetBrains/intellij-community/pull/3409))
  * The `MenuMetrics` constructor taking `menuMargin` is now hidden, so existing binaries keep working, but new code
    must use the constructor without it.
  * Migrate reads as well as writes: `MenuMetrics.menuMargin` only returns the value you passed when the instance was
    built with the deprecated constructor. Otherwise, it always returns `PaddingValues()`.
* **[JEWEL-849](https://youtrack.jetbrains.com/issue/JEWEL-849)** `TextField` with `undecorated = true` now renders
  `leadingIcon` and `trailingIcon`, which it previously ignored. If you pass icons to an undecorated text field, they
  will now be visible; remove them to keep the old appearance
  ([#3392](https://github.com/JetBrains/intellij-community/pull/3392))
* **[JEWEL-1440](https://youtrack.jetbrains.com/issue/JEWEL-1440)** Source-breaking: the `onDismissRequest` callback of
  `Popup` and `PopupContainer` now receives the `InputMode` that caused the dismissal
  ([#3662](https://github.com/JetBrains/intellij-community/pull/3662))
  * A lambda literal such as `onDismissRequest = { close() }` compiles unchanged.
  * A value of type `() -> Unit`, such as `::close` or a stored lambda, no longer compiles. Wrap it in a lambda:
    `onDismissRequest = { close() }`.
  * A custom `PopupRenderer` should override the `Popup` overload whose `onDismissRequest` takes an `InputMode`. An
    override of an old overload still compiles with a deprecation warning, and it reports every dismissal as
    `InputMode.Touch`.
* **[IJPL-244729](https://youtrack.jetbrains.com/issue/IJPL-244729)** The bridge functions that create a Compose
  panel, such as `JewelComposePanel` and `compose { }`, now throw a `PluginException` when they run in the backend
  process of an IDE in split mode (remote development). Before, they logged an error. Move the Compose UI of your
  plugin to a frontend module
  ([`bcb99ce5`](https://github.com/JetBrains/intellij-community/commit/bcb99ce51dd55342c787b2876d257cc453a04914))

### New features

* **[JEWEL-1025](https://youtrack.jetbrains.com/issue/JEWEL-1025)** Added `JewelTheme.isIslands`, which tells you whether
  the Islands rendering mode is active. In the bridge, it follows the IDE setting; in standalone, it is always `false`
  ([#3650](https://github.com/JetBrains/intellij-community/pull/3650))
* **[JEWEL-1029](https://youtrack.jetbrains.com/issue/JEWEL-1029)**, **[JEWEL-1230](https://youtrack.jetbrains.com/issue/JEWEL-1230)**
  Added the experimental `MenuComboBox` component, the replacement for `Dropdown`. It is built on the `ComboBox`
  infrastructure and shows standard menu items (icons, keybindings, submenus) in its popup, with better keyboard
  navigation, focus management, and accessibility ([#3409](https://github.com/JetBrains/intellij-community/pull/3409))
  * A new experimental `ComboBox` overload exposes `popupProperties`, `onPopupKeyEvent`, and `useIntrinsicPopupWidth`
    for building similar components.
* **[JEWEL-1029](https://youtrack.jetbrains.com/issue/JEWEL-1029)** `PopupContainer` improvements
  ([#3409](https://github.com/JetBrains/intellij-community/pull/3409)):
  * It can now scroll: pass `maxHeight` to cap its height, and it shows a vertical scrollbar when the content overflows.
  * The new `useIntrinsicWidth` parameter controls width measurement. Set it to `false` for `SubcomposeLayout`-based
    content, such as `LazyColumn`, which can't be measured intrinsically.
  * It accepts `onPreviewKeyEvent` and `onKeyEvent` for key handling.
* **[JEWEL-1029](https://youtrack.jetbrains.com/issue/JEWEL-1029)** New `PopupMenu` overloads take `menuStyle` and
  `popupContainerStyle` separately, so menu item styling no longer has to travel with the container styling
  ([#3409](https://github.com/JetBrains/intellij-community/pull/3409))
* **[JEWEL-849](https://youtrack.jetbrains.com/issue/JEWEL-849)** Added the `SearchTextField` component: a text field
  with the "Search" look and feel that replicates the Swing
  [SearchField](https://plugins.jetbrains.com/docs/intellij/search-field.html)
  ([#3392](https://github.com/JetBrains/intellij-community/pull/3392))
  * The initial release supports the "History" popup and clearing the content.
* **[JEWEL-849](https://youtrack.jetbrains.com/issue/JEWEL-849)** Added the `SearchArea` component, a container that
  filters content as you type ([#3392](https://github.com/JetBrains/intellij-community/pull/3392))
  * Use it instead of `SpeedSearchArea` wherever the content should be filtered, rather than just highlighted.
  * It can also be used to implement the same behavior on your own components.
* **[JEWEL-849](https://youtrack.jetbrains.com/issue/JEWEL-849)** Added the `FilterableLazyColumn` component, which
  combines `SearchArea` and `SelectableLazyColumn` to filter entries as you type
  ([#3392](https://github.com/JetBrains/intellij-community/pull/3392))
* **[JEWEL-1416](https://youtrack.jetbrains.com/issue/JEWEL-1416)** `GroupHeader` now has an `enabled` parameter, and
  `GroupHeaderColors` a `dividerDisabled` color used for the divider when the header is disabled
  ([#3634](https://github.com/JetBrains/intellij-community/pull/3634))
  * `dividerDisabled` defaults to `divider`. In the bridge, it is read from `Group.disabledSeparatorColor`, like Swing's
    `TitledSeparator`.
* **[JEWEL-750](https://youtrack.jetbrains.com/issue/JEWEL-750)** Markdown scroll sync is now continuous and
  bidirectional, and works with both `Markdown` and `LazyMarkdown` previews. The new `ContinuousScrollingSynchronizer`
  follows the editor between block tops instead of jumping from block to block, and `syncScrolling` keeps an editor
  `ScrollState` and a preview in step in both directions. `TextLayoutResult.sourceLineOffsets()` supplies the line
  positions for an editor that is a Compose text field
  ([#3639](https://github.com/JetBrains/intellij-community/pull/3639))
* **[JEWEL-750](https://youtrack.jetbrains.com/issue/JEWEL-750)** `ScrollingSynchronizer.create` now supports
  `LazyListState`, where it previously returned `null` and logged a warning. Use `LazyListState` with `LazyMarkdown`,
  and `ScrollState` with `Markdown` ([#3639](https://github.com/JetBrains/intellij-community/pull/3639))
* **[JEWEL-750](https://youtrack.jetbrains.com/issue/JEWEL-750)** The standalone sample's Markdown demo now syncs the
  editor and the preview ([#3639](https://github.com/JetBrains/intellij-community/pull/3639))

### Bug fixes

* **[JEWEL-991](https://youtrack.jetbrains.com/issue/JEWEL-991)** Menus with submenus no longer freeze the parent menu
  while a submenu is open. Moving the pointer back onto the parent menu arms its items again, like in `JPopupMenu`
  ([#3656](https://github.com/JetBrains/intellij-community/pull/3656))
* **[JEWEL-991](https://youtrack.jetbrains.com/issue/JEWEL-991)** Menu items no longer stay highlighted after the
  pointer leaves the menu, so an open submenu and its parent can no longer show two armed items at once
  ([#3656](https://github.com/JetBrains/intellij-community/pull/3656))
* **[JEWEL-991](https://youtrack.jetbrains.com/issue/JEWEL-991)** Fixed submenus sometimes opening on the wrong side of
  their parent menu when the menu had a left margin ([#3656](https://github.com/JetBrains/intellij-community/pull/3656))
* **[JEWEL-1029](https://youtrack.jetbrains.com/issue/JEWEL-1029)** Disabled `ComboBox`es now expose the disabled state
  and the drop-down list role to accessibility services ([#3409](https://github.com/JetBrains/intellij-community/pull/3409))
* **[JEWEL-1415](https://youtrack.jetbrains.com/issue/JEWEL-1415)** Fixed `InlineBanner` crashing when measured with an
  unbounded width, for example inside a horizontally scrollable parent, or in a `JewelComposePanel` whose Swing host
  asks for its preferred size ([#3632](https://github.com/JetBrains/intellij-community/pull/3632))
* **[JEWEL-919](https://youtrack.jetbrains.com/issue/JEWEL-919)** Checkbox and radio Error/Warning outlines follow
  Swing more closely, including selected and focused states
  ([#3651](https://github.com/JetBrains/intellij-community/pull/3651))
* **[JEWEL-1265](https://youtrack.jetbrains.com/issue/JEWEL-1265)** Speed search in `SpeedSearchableComboBox` now
  highlights the matched item even when the mouse is resting over another row in the popup
  ([#3652](https://github.com/JetBrains/intellij-community/pull/3652))
* **[JEWEL-1436](https://youtrack.jetbrains.com/issue/JEWEL-1436)** Prevent IntelliJ Platform JNA classes from leaking
  into the standalone runtime ([#3645](https://github.com/JetBrains/intellij-community/pull/3645))

### Deprecated API

* **[JEWEL-1029](https://youtrack.jetbrains.com/issue/JEWEL-1029)** Deprecated `Dropdown` in favour of `MenuComboBox`;
  a `ReplaceWith` quick-fix is provided ([#3409](https://github.com/JetBrains/intellij-community/pull/3409))
* **[JEWEL-1029](https://youtrack.jetbrains.com/issue/JEWEL-1029)** Deprecated the older `PopupContainer` and
  `PopupMenu` overloads, `MenuMetrics.menuMargin`, and the `MenuMetrics.defaults(…)` overload taking `menuMargin`; use
  the new variants ([#3409](https://github.com/JetBrains/intellij-community/pull/3409))
* **[JEWEL-1345](https://youtrack.jetbrains.com/issue/JEWEL-1345)** Deprecated `MarkdownStyling.HtmlBlock` and its
  factory helpers; they no longer have any effect ([#3560](https://github.com/JetBrains/intellij-community/pull/3560))
* **[JEWEL-1416](https://youtrack.jetbrains.com/issue/JEWEL-1416)** The `GroupHeader` overload without `enabled` and
  the `GroupHeaderColors` constructor without `dividerDisabled` are now hidden deprecated overloads, kept for binary
  compatibility only; source callers resolve to the new overloads unchanged
  ([#3634](https://github.com/JetBrains/intellij-community/pull/3634))
* **[JEWEL-1440](https://youtrack.jetbrains.com/issue/JEWEL-1440)** The `Popup` and `PopupContainer` overloads with a
  zero-argument `onDismissRequest` are now hidden deprecated overloads, kept for binary compatibility only. The
  `PopupRenderer.Popup` overloads with a zero-argument `onDismissRequest` are deprecated at the warning level, so
  existing renderers still compile ([#3662](https://github.com/JetBrains/intellij-community/pull/3662))

### Migration guide for removed APIs

* `foundation`:
  * The `TextColors` secondary constructor was removed; use the primary constructor, supplying `disabledSelected` and
    `warning`.
  * The `ThemeDefinition` secondary constructor was removed; use the primary constructor, supplying
    `DisabledAppearanceValues`.
* `ide-laf-bridge`:
  * The `TextColors` and `ThemeDefinition` secondary constructors were removed as in `foundation`.
  * Both `bridgePainterProvider` functions were removed; use an `IconKey` with the `Icon` composable instead.
  * The `compose`, `JewelComposePanel`, `composeWithoutTheme`, `JewelComposeNoThemePanel`, and
    `ToolWindow.addComposeTab` overloads without `focusOnClickInside` were removed; use the overloads that provide it.
  * `LocalComponent` was removed; use `foundation`'s `LocalComponent` instead.
  * `Typography.regular`, `Typography.medium`, and `Typography.small` were removed; use the corresponding properties
    from `JewelTheme.typography`.
* `ide-laf-bridge-styling`:
  * The `ProvideMarkdownStyling` overload taking `themeName` was removed; use the overload without it.
  * `InlinesStyling.create` no longer takes `renderInlineHtml`; use the overload without it.
* `int-ui-standalone`:
  * `WhenScrolling.default` was replaced with the no-argument function `WhenScrolling.default()`.
  * `standalonePainterProvider` was removed; use an `IconKey` with the `Icon` composable instead.
* `markdown`:
  * The `Markdown` and `LazyMarkdown` overloads taking `onTextClick` were removed; use the overloads without it.
  * The deprecated lower-case Markdown block-rendering APIs were removed. Migrate `MarkdownBlockRenderer.render(...)`
    and `renderThematicBreak(...)` to the matching `Render*` composables; migrate
    `MarkdownBlockRendererExtension.render(...)` to `RenderCustomBlock(...)`. The replacement APIs do not take
    `onTextClick`, because that callback was ignored.
  * The `InlinesStyling` secondary constructor was removed; use the constructor without `renderInlineHtml`.
* `ui`:
  * `ColorFilter.disabled()` was removed; apply `Modifier.disabledAppearance()` to the component modifier instead.
  * `InformationDefaultBanner`, `SuccessDefaultBanner`, `WarningDefaultBanner`, and `ErrorDefaultBanner` were renamed to
    `DefaultInformationBanner`, `DefaultSuccessBanner`, `DefaultWarningBanner`, and `DefaultErrorBanner`.
  * `InformationInlineBanner`, `SuccessInlineBanner`, `WarningInlineBanner`, and `ErrorInlineBanner` overloads without
    link and icon actions were removed; use `InlineInformationBanner`, `InlineSuccessBanner`, `InlineWarningBanner`, and
    `InlineErrorBanner` with `linkActions` and `iconActions`.
  * `painterResource(resourcePath)` was removed; use an `IconKey` with `Icon` or `Image` instead.
  * The `Tooltip` overload taking `AutoHideBehavior`, and `AutoHideBehavior` itself, were removed; configure
    `TooltipAutoHideBehavior` through `TooltipStyle.autoHideBehavior`.
  * The legacy `SimpleListItem` overloads were removed. Use `ListItemState` or the current `selected`/`active`
    overloads, with `colorFilter` and `painterHints` as needed.
  * `MenuManager` and `LocalMenuManager` were removed; obtain the `MenuController` through `LocalMenuController.current`.
  * `MenuSeparator`, `MenuItemState`, `MenuItemState.of()`, `MenuSubmenuItem`, and `MenuItemColors.*For` are now
    internal.
  * All `TextStyle.copyWithSize()` functions were removed. To derive resized default, editor, or console typography, use
    `JewelTheme.typography.rememberDefaultTextStyle`, `rememberEditorTextStyle`, or `rememberConsoleTextStyle`; apply
    unrelated custom `TextStyle` properties separately as needed.
  * The `ChipMetrics` secondary constructor without `minSize` was removed; use the constructor that supplies it.
  * The `TooltipMetrics` secondary constructor and `defaults` function were removed; use the versions that supply
    `regularDisappearDelay` and `fullDisappearDelay`.
  * The no-argument `AwtColor.toRgbaHexString()` and `Color.toRgbaHexString()` overloads were removed; use
    `toRgbaHexString(omitAlphaWhenFullyOpaque = true)` to retain their former behaviour.
  * `Color.fromRGBAHexStringOrNull(rgba)` was removed; use `Color.fromRgbaHexStringOrNull(rgba)`.
  * The `org.jetbrains.jewel.ui.component.Typography` object was removed. Use the `Typography` API exposed through
    `JewelTheme.typography`.

## v0.41 (2026-09-15)

| Min supported IJP versions | Compose Multiplatform version |
|----------------------------|-------------------------------|
| 2026.2.3                   | 1.12.0                        |

Note that packaged Jewel Standalone apps can crash with `NoSuchMethodError: kotlinx.coroutines.BuildersKt.runBlockingK$default`
if you compile against coroutines 1.11.0 or newer, because the Icons API modules pull in the IntelliJ Platform fork of
`kotlinx-coroutines-core`. We're working with IJPL on a fix. Workaround until that is fixed upstream:

```kotlin
dependencies {
    modules {
        module("org.jetbrains.intellij.deps.kotlinx:kotlinx-coroutines-core-jvm") {
            replacedBy("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm", "The IJP fork lags upstream")
        }
    }
}
```

### ⚠️ Important Changes

* **[JEWEL-1413](https://youtrack.jetbrains.com/issue/JEWEL-1413)** Jewel now builds against **Compose Multiplatform
  1.12.0** ([#3631](https://github.com/JetBrains/intellij-community/pull/3631))
* **[JEWEL-1277](https://youtrack.jetbrains.com/issue/JEWEL-1277)** `TableBlock`, `TableRow`, `TableHeader`, and
  `TableCell` are now correctly annotated as experimental ([#3556](https://github.com/JetBrains/intellij-community/pull/3556))
* **[JEWEL-1322](https://youtrack.jetbrains.com/issue/JEWEL-1322)** the `Markdown` composable now takes its default block
  renderer from `LocalMarkdownBlockRenderer` instead of creating a plain renderer with no extensions, and the block renderer
  is the single source of Markdown styling, including the spacing between blocks. ([#3591](https://github.com/JetBrains/intellij-community/pull/3591))
  * If you call `Markdown()` outside `ProvideMarkdownStyling` and relied on the old implicit default, it might now error out
    as it should have done from the beginning. To fix it, wrap the call in `ProvideMarkdownStyling` or pass a `blockRenderer`
    explicitly.
* **[JEWEL-1323](https://youtrack.jetbrains.com/issue/JEWEL-1323)** Restored the deprecated APIs that were accidentally
  removed in 0.40. This broke binary compatibility for plugins already compiled against 0.39 or 0.40 — we are deeply
  sorry about this. We will remove them (and other long-deprecated APIs) definitively in 0.42, which will be the first
  Jewel release targeting exclusively the 2026.3 IJPL.
  * In the future, deprecated APIs will only be removed in Jewel versions targeting a new major IJPL, and only while it
    is in EAP. There will be no breaking API changes on Jewel versions landing in IJPL Beta, RC, or Stable versions.
  * That was already our policy, but due to a huge backlog in shippable PRs built since the beginning of 2026 due to
    various issues with the JetBrains infrastructure and a few organisational hurdles, it was shipped at the wrong time
    and cherry-picked into a Jewel version meant for a stable IJPL version. That was a mistake and we're trying to
    improve our processes to avoid this happening again.
  * The [readme](README.md) has also been updated to reflect the current policy and stability guarantees.
* **[JEWEL-1396](https://youtrack.jetbrains.com/issue/JEWEL-1396)** Custom popup renderers now honor
  `PopupProperties.dismissOnBackPress`, which they previously ignored
  ([#3622](https://github.com/JetBrains/intellij-community/pull/3622))
  * This only impacts users with the native popups flag enabled in `JewelFlags` (off by default)
  * A popup that sets it to `false` is no longer dismissed by Escape, and no longer consumes the key unless it is
    focusable.
  * Popups that relied on the previous unconditional Escape dismissal should set it explicitly.
* **[JEWEL-1404](https://youtrack.jetbrains.com/issue/JEWEL-1404)** `ImageSourceResolver.ResolveCapability.AbsolutePath`
  and `RelativePath` now return `null` when a destination can't be parsed as a path, rather than letting
  `InvalidPathException` escape `resolve()`. ([#3624](https://github.com/JetBrains/intellij-community/pull/3624))
  * When available, now a failing resolution falls through to the next available capability in the chain.

### New features

* **[JEWEL-1050](https://youtrack.jetbrains.com/issue/JEWEL-1050)** Added `grayOrDefault`, `blueOrDefault`,
  `greenOrDefault`, `redOrDefault`, `yellowOrDefault`, `orangeOrDefault`, `purpleOrDefault`, and `tealOrDefault`
  accessors to `ThemeColorPalette`. They fall back to Jewel's built-in default palette when the current Look and Feel
  provides no color for the requested index, so third-party or incomplete themes no longer need their own copy of the
  default values just to get a sensible fallback. ([#3592](https://github.com/JetBrains/intellij-community/pull/3592))
* **[JEWEL-1050](https://youtrack.jetbrains.com/issue/JEWEL-1050)** `ThemeColorPalette.isIslands` is now public, so you
  can tell whether a palette uses the Islands color key format ([#3592](https://github.com/JetBrains/intellij-community/pull/3592))
* **[JEWEL-1150](https://youtrack.jetbrains.com/issue/JEWEL-1150)** Added the `GotItTooltip` component: a balloon popup
  with a rich body DSL (text, link, and shortcut segments), an optional header, primary and secondary buttons, a step
  indicator, timeout auto-dismiss, and keyboard escape support. ([#3451](https://github.com/JetBrains/intellij-community/pull/3451))
  * See the Jewel component showcase for the available customizations
* **[JEWEL-1239](https://youtrack.jetbrains.com/issue/JEWEL-1239)** Markdown images that fail to load now render as
  clickable hyperlinks instead of falling back to raw Markdown syntax.
  ([#3579](https://github.com/JetBrains/intellij-community/pull/3579))
* **[JEWEL-1277](https://youtrack.jetbrains.com/issue/JEWEL-1277)** Added YAML front matter support for Markdown
  documents; front matter renders as a key-value table. ([#3556](https://github.com/JetBrains/intellij-community/pull/3556))
  * Note that nested tables are not supported yet.
  * If you notice issues with front matter parsing or rendering do let us know by filing an issue.
* **[JEWEL-1313](https://youtrack.jetbrains.com/issue/JEWEL-1313)**, **[JEWEL-1391](https://youtrack.jetbrains.com/issue/JEWEL-1391)**
  in standalone, `ProvideMarkdownStyling` now defaults to `SimpleCodeHighlighter` instead of `NoOpCodeHighlighter`, so
  fenced code blocks are highlighted automatically. ([#3503](https://github.com/JetBrains/intellij-community/pull/3503),
  [#3617](https://github.com/JetBrains/intellij-community/pull/3617))
  * Supported languages: Kotlin, Java, C, CSS, HTML, JavaScript, JSX, JSON, Python, Shell, SQL and YAML — request more by
    filing a feature request on [YouTrack](https://youtrack.jetbrains.com), project `JEWEL`.
  * Pass an explicit `codeHighlighter` to opt out or to substitute another implementation.
  * Bridge implementation was already using the IDE's syntax highlight machinery, nothing changes there.
  * Custom grammars can be supplied through `additionalGrammars`, which are searched before the built-in
    ones and can therefore override them
* **[JEWEL-1345](https://youtrack.jetbrains.com/issue/JEWEL-1345)** Custom Markdown block renderers can now override
  attributed HTML-block rendering through `RenderHtmlBlockWithAttributes`, and image-only paragraph rendering through
  `RenderImagesOnlyParagraph` ([#3547](https://github.com/JetBrains/intellij-community/pull/3547))

### Bug fixes

* **[JEWEL-1050](https://youtrack.jetbrains.com/issue/JEWEL-1050)** Fixed an issue looking up an entry in the LaF palette
  with a gap in the middle of its color sequence (for example, declaring `Gray1` and `Gray3` but not `Gray2`); it would
  return the wrong color for the missing index instead of falling back to a sensible default
  ([#3592](https://github.com/JetBrains/intellij-community/pull/3592))
* **[JEWEL-1193](https://youtrack.jetbrains.com/issue/JEWEL-1193)** Hoverable components without a dedicated active
  color now show their hover appearance correctly; a hovered but unfocused component used to fall back to its active
  appearance ([#3416](https://github.com/JetBrains/intellij-community/pull/3416))
* **[JEWEL-1322](https://youtrack.jetbrains.com/issue/JEWEL-1322)** Bridge Markdown table stripes and alert colors now
  follow IDE theme switches instead of staying on the theme that the IDE/app started with
  ([#3591](https://github.com/JetBrains/intellij-community/pull/3591))
* **[JEWEL-1369](https://youtrack.jetbrains.com/issue/JEWEL-1369)** Fixed icon stroking rendering incorrectly: icons
  drawn from filled shapes were blanked out entirely, icons authored with `stroke` rather than `fill` were left in their
  authored gray, and stroking was silently skipped for icons carrying no explicit SVG patcher. Stroking now recolors
  both the `fill` and the `stroke` attribute, matches palette colors case-insensitively (including keyword spellings
  such as `black`), and renders identically in the Swing and Compose frontends
  ([#3585](https://github.com/JetBrains/intellij-community/pull/3585))
* **[JEWEL-1370](https://youtrack.jetbrains.com/issue/JEWEL-1370)** Writing a color into a color attribute from an
  `SvgPatcher` now also normalizes the paired opacity attribute — `fill-opacity` for `fill`, and likewise for `stroke`,
  `stop-color`, and `flood-color`: the written color's alpha moves onto it, and it is removed when that color is opaque.
  ([#3588](https://github.com/JetBrains/intellij-community/pull/3588))
  * Custom patchers that relied on the document's authored opacity surviving will see it replaced.
  * This aligns the behaviour to the IntelliJ Platform's SVG patcher.
* **[JEWEL-1370](https://youtrack.jetbrains.com/issue/JEWEL-1370)** Stroked icons rendered through the new
  cross-frontend icons API now behave like the legacy `IconLoader` path: icons shipping a hand-authored `_stroke.svg`
  variant are resolved and recolored in the Compose frontend too, a shape's authored `fill-opacity` or `stroke-opacity`
  no longer shades the stroke color, a translucent stroke color is no longer written into `fill` or `stroke` as
  `#RRGGBBAA`, and three-digit shorthands such as `#fff` now match the stroke palette
  ([#3588](https://github.com/JetBrains/intellij-community/pull/3588))
* **[JEWEL-1387](https://youtrack.jetbrains.com/issue/JEWEL-1387)** Fixed native macOS window-chrome color and
  full-screen-button updates for standalone Jewel applications running on JBR 25
  ([#3598](https://github.com/JetBrains/intellij-community/pull/3598))
* **[JEWEL-1388](https://youtrack.jetbrains.com/issue/JEWEL-1388)** The native macOS window handle is now resolved
  through Compose's `ComposeWindow.windowHandle` instead of `sun.misc.Unsafe` and reflection into the JDK-internal
  `sun.awt` and `sun.lwawt.macosx` classes ([#3604](https://github.com/JetBrains/intellij-community/pull/3604))
  * This resolves warnings about terminally-deprecated API usage when running on JBR 25
* **[JEWEL-1389](https://youtrack.jetbrains.com/issue/JEWEL-1389)** Removed unnecessary redraws in
  `CircularProgressIndicator` ([#3599](https://github.com/JetBrains/intellij-community/pull/3599))
* **[JEWEL-1396](https://youtrack.jetbrains.com/issue/JEWEL-1396)** The first Escape press in a speed-searchable
  ComboBox now clears the speed-search query, and the second closes the popup, matching IJPL's Swing behaviour
  ([#3610](https://github.com/JetBrains/intellij-community/pull/3610))
* **[JEWEL-1396](https://youtrack.jetbrains.com/issue/JEWEL-1396)** Standalone custom popups route Escape key to the
  appropriate popup renderer, preserving focusable menu behavior and preventing Escape from leaking to host dialogs
  ([#3610](https://github.com/JetBrains/intellij-community/pull/3610))
* **[JEWEL-1396](https://youtrack.jetbrains.com/issue/JEWEL-1396)** Fixed Escape not closing a `ComboBox` or
  `EditableComboBox` popup while the pointer was over the component; the key was also swallowed, so it could not
  reach the surrounding dialog ([#3622](https://github.com/JetBrains/intellij-community/pull/3622))
* **[JEWEL-1396](https://youtrack.jetbrains.com/issue/JEWEL-1396)** Fixed `GotItTooltip` not closing on Escape in the
  IDE, where the key was consumed by the popup renderer before the tooltip's own handler could run
  ([#3622](https://github.com/JetBrains/intellij-community/pull/3622))
* **[JEWEL-1404](https://youtrack.jetbrains.com/issue/JEWEL-1404)** The IDE theme bridge no longer swallows
  `ProcessCanceledException` while retrying to read theme data ([#3624](https://github.com/JetBrains/intellij-community/pull/3624))

### Deprecated API

* **[JEWEL-1239](https://youtrack.jetbrains.com/issue/JEWEL-1239)** Deprecated
  `ImageRendererExtension.renderImageContent`; use `renderImage` instead, which provides explicit loading, success, and
  failed states ([#3579](https://github.com/JetBrains/intellij-community/pull/3579))
* **[JEWEL-1322](https://youtrack.jetbrains.com/issue/JEWEL-1322)** Deprecated the `markdownStyling` parameter on
  `Markdown` and `LazyMarkdown`; pass a `MarkdownBlockRenderer` that already carries the styling instead, normally
  through `ProvideMarkdownStyling` ([#3591](https://github.com/JetBrains/intellij-community/pull/3591))

## v0.40 (2026-08-11)

| Min supported IJP versions | Compose Multiplatform version |
|----------------------------|-------------------------------|
| 2026.2.2                   | 1.11.0                        |

### ⚠️ Important Changes

* **[JEWEL-1323](https://youtrack.jetbrains.com/issue/JEWEL-1323)** Removed a batch of APIs that had been deprecated for
  more than six months ([#3517](https://github.com/JetBrains/intellij-community/pull/3517)). These APIs were restored
  in 0.41 and removed again in 0.42; see the [0.42 migration guide](#migration-guide-for-removed-apis) if you still use
  any of them.

### New features

* **[JEWEL-1275](https://youtrack.jetbrains.com/issue/JEWEL-1275)** Scrollable containers and scrollbars now accept an
  optional `ScrollbarAdapter`, allowing custom scrollbar thumb sizing and positioning for scrollable content
  ([#3561](https://github.com/JetBrains/intellij-community/pull/3561))
* **[JEWEL-1317](https://youtrack.jetbrains.com/issue/JEWEL-1317)** Added portable typography APIs through
  `JewelTheme.typography`, providing default, editor, and console text styles derived with a requested size, weight, or
  style ([#3567](https://github.com/JetBrains/intellij-community/pull/3567))

### Bug fixes

* **[JEWEL-1319](https://youtrack.jetbrains.com/issue/JEWEL-1319)** Improved `CircularProgressIndicator` performance by
  drawing the spinner directly on a `Canvas` instead of generating and decoding SVG frames
  ([#3563](https://github.com/JetBrains/intellij-community/pull/3563))
* **[JEWEL-1355](https://youtrack.jetbrains.com/issue/JEWEL-1355)** Fixed `SpeedSearchableLazyColumn` selection when
  filtering removes the previously selected item. Selection now starts with the topmost visible match; if no match is
  visible, it scans forward below the viewport and then wraps to the first match from the top
  ([#3564](https://github.com/JetBrains/intellij-community/pull/3564))
* **[JEWEL-1359](https://youtrack.jetbrains.com/issue/JEWEL-1359)** Fixed intermittent Compose paste-action update
  errors in the IDE ([#3570](https://github.com/JetBrains/intellij-community/pull/3570))

### Deprecated API

* **[JEWEL-1275](https://youtrack.jetbrains.com/issue/JEWEL-1275)** Deprecated the `VerticallyScrollableContainer`,
  `HorizontallyScrollableContainer`, `VerticalScrollbar`, and `HorizontalScrollbar` overloads without an `adapter`
  parameter ([#3561](https://github.com/JetBrains/intellij-community/pull/3561))

## v0.39.1 (2026-07-24)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version |
|----------------------------|-------------------------------|--------------------|
| 2026.2                     | 1.11.0                        | 0.39.1-262.9437.29 |

### Bug fixes

* **[JEWEL-1374](https://youtrack.jetbrains.com/issue/JEWEL-1374)** The published Jewel Standalone POMs now declare the
  Icons API modules (`icons-api`, `icons-api-rendering`, `icons-impl`) as transitive dependencies. A plain
  `implementation("org.jetbrains.jewel:jewel-int-ui-standalone:…")` now boots `IntUiTheme` without extra wiring —
  previously it failed at startup with `NoClassDefFoundError: com/intellij/platform/icons/IconManager`

## v0.39 (2026-07-14)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version |
|----------------------------|-------------------------------|--------------------|
| 2026.2                     | 1.11.0                        | 0.39.0-262.9437.21 |

### ⚠️ Important Changes

* **[JEWEL-993](https://youtrack.jetbrains.com/issue/JEWEL-993)** By default, scrollbars in scrollable containers and tabs
  on macOS now respect the visibility option chosen in the user's macOS settings. To change the behaviour, provide a fixed
  style, either `ScrollbarVisibility.WhenScrolling` or `ScrollbarVisibility.AlwaysVisible`
  ([#3407](https://github.com/JetBrains/intellij-community/pull/3407))
* **[JEWEL-1257](https://youtrack.jetbrains.com/issue/JEWEL-1257)** `ThemeColorPalette` now supports the Islands
  palette format, which changes how palette colours are indexed ([#3523](https://github.com/JetBrains/intellij-community/pull/3523))
* **[JEWEL-1290](https://youtrack.jetbrains.com/issue/JEWEL-1290)** `*DefaultBanner` no longer fills the available
  width by default; it now wraps its content instead. If you want banners to span the full width, be sure to add
  `modifier = Modifier.fillMaxWidth()` ([#3466](https://github.com/JetBrains/intellij-community/pull/3466))

### New features

* **[JEWEL-1257](https://youtrack.jetbrains.com/issue/JEWEL-1257)** Added support for the Islands colour palette format
  in `ThemeColorPalette` ([#3523](https://github.com/JetBrains/intellij-community/pull/3523))
  * `ThemeColorPalette` now includes a new `isIslands` parameter to distinguish between Islands and non-Islands theme
    palettes, and its colour accessors support both classic and Islands indexing schemes
  * `BridgeThemeColorPalette` now parses Islands palette keys, too, when applicable
  * When using colour accessors, use the native index scheme for the palette: classic themes use `1, 2, 3, …`, while
    Islands themes use `10, 20, 30, …`. For example, the Islands equivalent of `blueOrNull(1)` is `blueOrNull(10)`, and
    `redOrNull(3)` becomes `redOrNull(30)`
  * Note that at the time of writing the official Islands themes also contain the non-Islands palette entries, but that
    is not guaranteed to be the case for third-party themes or in the future
  * Contrary to non-Islands palettes, the Islands palette is identical in both light and dark themes, and semantic tokens
    are layered on top of it; semantic tokens are not officially supported yet in Jewel, but you can read them from LaF
* **[JEWEL-1267](https://youtrack.jetbrains.com/issue/JEWEL-1267)** Added support for sized images in Markdown
  rendering — HTML `<img>` tags with `width` and `height` attributes, and GitLab flavoured Markdown image attribute blocks
  (`{width=100 height=5px}`) are now parsed and rendered at the specified dimensions, with proportional scaling when
  only one dimension is provided. ([#3527](https://github.com/JetBrains/intellij-community/pull/3527))
  * For now, only pixel/unitless dimensions are supported. Percent sizing is ignored
* **[JEWEL-1285](https://youtrack.jetbrains.com/issue/JEWEL-1285)** A new variation of `Popup` is available that takes
  a `windowShape` factory, letting you apply a custom shape to the window that holds the popup
  ([#3449](https://github.com/JetBrains/intellij-community/pull/3449))
  * This is only useful when the `jewel.customPopupRender` system property flag is enabled, your project runs as a
    standalone app (IJP plugins are unaffected), and `compose.interop.blending` is not enabled
  * Keep in mind that clipping the window to a shape has limitations: Swing's `WindowTranslucency` can't render concave
    corners properly, so depending on your shape you may see jagged edges. For this reason, it's highly encouraged to
    also enable `compose.interop.blending` in your system properties

### Bug fixes

* **[JEWEL-1075](https://youtrack.jetbrains.com/issue/JEWEL-1075)** `VerticallyScrollableContainer` and
  `HorizontallyScrollableContainer` no longer crash with `IllegalArgumentException` when placed inside a layout that
  queries intrinsic measurements ([#3471](https://github.com/JetBrains/intellij-community/pull/3471))
* **[JEWEL-1138](https://youtrack.jetbrains.com/issue/JEWEL-1138)** Markdown images now scale to fit the available
  width and adjust their vertical space accordingly ([#3525](https://github.com/JetBrains/intellij-community/pull/3525))
* **[JEWEL-1205](https://youtrack.jetbrains.com/issue/JEWEL-1205)** Menu items now have the correct size when rendered in
  Presentation Mode ([#3419](https://github.com/JetBrains/intellij-community/pull/3419))
* **[JEWEL-1287](https://youtrack.jetbrains.com/issue/JEWEL-1287)** Fixed `LazyTree` multi-selection highlights so
  adjacent selected rows merge into a continuous selection block ([#3452](https://github.com/JetBrains/intellij-community/pull/3452))
* **[JEWEL-1290](https://youtrack.jetbrains.com/issue/JEWEL-1290)** The paddings for `*DefaultBanner` components are now
  customizable ([#3466](https://github.com/JetBrains/intellij-community/pull/3466))
* **[JEWEL-1327](https://youtrack.jetbrains.com/issue/JEWEL-1327)** Markdown ordered lists no longer crash when the list
  starts with `0`. For number formats such as roman and alphabetical, an item with index `0` renders as `0` and then
  continues in the expected format (i.e., `i` for roman, `a` for alphabetical)
  ([#3552](https://github.com/JetBrains/intellij-community/pull/3552))
* **[IJPL-176416](https://youtrack.jetbrains.com/issue/IJPL-176416)** Improved standalone icon rendering with fading
  animated icons and better interop with the old animated icons

### Deprecated API

* **[JEWEL-1257](https://youtrack.jetbrains.com/issue/JEWEL-1257)** The `ThemeColorPalette` constructor without the
  `isIslands` parameter was removed from the visible API; specify `isIslands` when constructing palettes
  ([#3523](https://github.com/JetBrains/intellij-community/pull/3523))
  * The API is retained for binary compatibility for the time being, but please migrate as soon as possible
* **[JEWEL-1285](https://youtrack.jetbrains.com/issue/JEWEL-1285)** `Popup` components without the `windowShape`
  parameter are now deprecated ([#3449](https://github.com/JetBrains/intellij-community/pull/3449))

## v0.38.1 (2026-07-24)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version  |
|----------------------------|-------------------------------|---------------------|
| 2026.2 beta 1              | 1.11.0                        | 0.38.1-262.8665.354 |

### Bug fixes

* **[JEWEL-1374](https://youtrack.jetbrains.com/issue/JEWEL-1374)** The published Jewel Standalone POMs now declare the
  Icons API modules (`icons-api`, `icons-api-rendering`, `icons-impl`) as transitive dependencies. A plain
  `implementation("org.jetbrains.jewel:jewel-int-ui-standalone:…")` now boots `IntUiTheme` without extra wiring —
  previously it failed at startup with `NoClassDefFoundError: com/intellij/platform/icons/IconManager`

## v0.38 (2026-06-30)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version  |
|----------------------------|-------------------------------|---------------------|
| 2026.2 beta 1              | 1.11.0                        | 0.38.0-262.8665.351 |

### ⚠️ Important Changes

* **[JEWEL-1225](https://youtrack.jetbrains.com/issue/JEWEL-1225)** Jewel now targets CMP `1.11.0`, which comes with
  its [own set of breaking changes](https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.11.0). This
  means that from Jewel `0.38+`, it'll be transitively binary-incompatible with artifacts compiled against CMP `1.10.x`
  and lower ([#3496](https://github.com/JetBrains/intellij-community/pull/3496))
* **[JEWEL-1332](https://youtrack.jetbrains.com/issue/JEWEL-1332)** Jewel now targets IntelliJ Platform `2026.1.2`,
  Kotlin `2.3.20`, and JDK `25`

### New features

* **[IJPL-176416](https://youtrack.jetbrains.com/issue/IJPL-176416)** Added support for the new IntelliJ Platform
  Icons API. Two new `Icon` composable overloads draw an icon of that API: one takes a
  `com.intellij.platform.icons.Icon`, and one builds the icon in an `IconDesigner` block. `IconDesigner.iconKey()`
  adds a Jewel `IconKey` to such an icon
  ([`ac6cdbcb`](https://github.com/JetBrains/intellij-community/commit/ac6cdbcb7b74a9fe51b17c8290e5eb0a62307179))
* Added the experimental `Modifier.resizeHostOnContentSizeChange()` to the bridge. It keeps the hosting
  `JewelComposePanel` and its `JBPopup` sized to fit the Compose content
  ([`28b225e3`](https://github.com/JetBrains/intellij-community/commit/28b225e3e061d59660f0e220929cc244a134ee12))

### Bug fixes

* **[JEWEL-1225](https://youtrack.jetbrains.com/issue/JEWEL-1225)** Updated several components for CMP `1.11.0`
  behaviour changes ([#3496](https://github.com/JetBrains/intellij-community/pull/3496))
  * `SelectableLazyColumn` and `ListComboBox` now use `Key.MoveHome` in line with the updated CMP API
  * `EditableComboBox` focus handling now matches CMP `1.11.0`'s default focus clearing behaviour
  * Text context menu actions now respect the actual `enabled` state exposed by CMP
* **[IJPL-176416](https://youtrack.jetbrains.com/issue/IJPL-176416)** Fixed standalone icon rendering so icons react
  correctly to theme, scaling, and update events after the new Icons API changes
  ([`f5b0e05a`](https://github.com/JetBrains/intellij-community/commit/f5b0e05a9faab6566a7dfa2773db574171b66c35))

## v0.37 (2026-06-02)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version                      |
|----------------------------|-------------------------------|-----------------------------------------|
| 2026.1.3                   | 1.10.0                        | 0.37.0-261.26222.65, 0.37.0-262.4852.51 |

### ⚠️ Important Changes

* **[JEWEL-1212](https://youtrack.jetbrains.com/issue/JEWEL-1212)** introduces a behavioural breaking change for list-based combo
  boxes ([#3384](https://github.com/JetBrains/intellij-community/pull/3384)):
  * The default sizing behaviour for `ListComboBox`, `EditableListComboBox`, and `SpeedSearchableComboBox` popup has changed from
    pixel-based to row-count-based. Popups now default to displaying 10 rows.
  * You can adjust this global default via `ComboBoxMetrics.maxPopupRowCount` or override it per component.
  * Note that `ComboBoxMetrics.maxPopupHeight` is no longer used as a fallback for these list-based wrappers when their internal
    `maxPopupHeight` is unspecified. It now only applies to standard `ComboBox` components using custom `popupContent`.
  * If your implementation requires a fixed pixel height rather than dynamic row-based sizing, you must continue passing a value to the
    `maxPopupHeight` parameter at the component level.
* **[JEWEL-1228](https://youtrack.jetbrains.com/issue/JEWEL-1228)** `InlineBanner` no longer fills the available width by default; it now
  wraps its content instead. If you want banners to span the full width, be sure to add
  `modifier = Modifier.fillMaxWidth()` ([#3390](https://github.com/JetBrains/intellij-community/pull/3390))
* **[IJPL-244729](https://youtrack.jetbrains.com/issue/IJPL-244729)** The bridge functions that create a Compose panel, such as
  `JewelComposePanel` and `compose { }`, now log an error when they run in the backend process of an IDE in split mode (remote
  development). The backend does not support Compose UI: move the Compose UI of your plugin to a frontend module. This change is
  only in the 0.37 builds for IJP 2026.1
  ([`ada20fe7`](https://github.com/JetBrains/intellij-community/commit/ada20fe702d740c0d402b7e988552d5d1efb83e2))

### New features
*
* **[JEWEL-938](https://youtrack.jetbrains.com/issue/JEWEL-938)** Added `SingleSelectionLazyColumn` and `MultiSelectionLazyColumn` with
  dedicated typed state and remember APIs ([#3450](https://github.com/JetBrains/intellij-community/pull/3450))
  * These model explicitly the selection mode (single vs multiple) and replace the plain `SelectableLazyColumn` + selection type parameter
  * We also added initial selection support (`initialSelectedKey`/
    `initialSelectedKeys`) ([#3450](https://github.com/JetBrains/intellij-community/pull/3450))
* **[JEWEL-1131](https://youtrack.jetbrains.com/issue/JEWEL-1131)** Added the new `Badge` component, which is designed to highlight
  promotions, stability level, and new features ([#3365](https://github.com/JetBrains/intellij-community/pull/3365))
* **[JEWEL-1184](https://youtrack.jetbrains.com/issue/JEWEL-1184)** Added a variant of both `DefaultSplitButton` and `OutlinedSplitButton`
  components that let you handle the secondary click however you need to, instead of forcing you to use a predefined
  `Popup` ([#3408](https://github.com/JetBrains/intellij-community/pull/3408))
* **[JEWEL-1228](https://youtrack.jetbrains.com/issue/JEWEL-1228)** Now it's possible to customize the corner size and the padding of the
  `InlineBanner` components ([#3390](https://github.com/JetBrains/intellij-community/pull/3390))

### Bug fixes
*
* **[JEWEL-938](https://youtrack.jetbrains.com/issue/JEWEL-938)** Fixed `SelectableLazyColumn` multi-selection edge-case behaviour for
  non-contiguous selection extension with keyboard ([#3450](https://github.com/JetBrains/intellij-community/pull/3450))
* **[JEWEL-1148](https://youtrack.jetbrains.com/issue/JEWEL-1148)** Fixed a memory leak in
  `LazyTree` ([#3468](https://github.com/JetBrains/intellij-community/pull/3468))
  * It used to retain references to each and every single entry in the list
  * This greatly improves memory usage and CPU usage for the component
* **[JEWEL-1256](https://youtrack.jetbrains.com/issue/JEWEL-1256)** Fix incremental parsing for Markdown tables when the user is typing them
  in editor mode ([#3428](https://github.com/JetBrains/intellij-community/pull/3428))
* **[JEWEL-1276](https://youtrack.jetbrains.com/issue/JEWEL-1276)** Fixed focusable popups stealing key-window status on macOS, which caused
  the parent window title bar to appear inactive when a popup was shown via
  `JDialogRenderer` ([#3476](https://github.com/JetBrains/intellij-community/pull/3476))
  * This only affects standalone mode with Jewel native popups enabled (see `JewelFlags`)
* **[JEWEL-1286](https://youtrack.jetbrains.com/issue/JEWEL-1286)** Fixed two Markdown rendering issues
  * `MarkdownStyling.dark` now uses the correct colours for `BlockQuote` and
    `HtmlBlock` ([#3501](https://github.com/JetBrains/intellij-community/pull/3501))
  * `MarkdownStyling.dark` now derives its own `inlinesStyling` from the correct
    `baseTextStyle` ([#3501](https://github.com/JetBrains/intellij-community/pull/3501))
* **[JEWEL-1293](https://youtrack.jetbrains.com/issue/JEWEL-1293)** Fixed `SimpleListItem` colours in dark mode to use the dark IntelliJ UI
  palette ([#3500](https://github.com/JetBrains/intellij-community/pull/3500))
* **[JEWEL-1244](https://youtrack.jetbrains.com/issue/JEWEL-1244)** Fixed `ListComboBox` and `EditableListComboBox` ignoring a
  `selectedIndex` that the caller changes after the first composition. The selection in the list now follows the new value when the
  popup is closed ([#3418](https://github.com/JetBrains/intellij-community/pull/3418))
* **[JEWEL-1298](https://youtrack.jetbrains.com/issue/JEWEL-1298)** Fixed two density issues in the native popups of standalone
  ([#3475](https://github.com/JetBrains/intellij-community/pull/3475))
  * Fixed `JDialogRenderer` incorrectly using `LocalDensity` for AWT coordinate conversion, causing popups to appear at the wrong
    position or size when the app overrides the Compose density
  * Fixed `ProvideValuesFromOtherContext` swallowing caller-provided composition locals (such as `LocalDensity`) in favor of
    `ComposePanel` defaults
* **[JEWEL-1307](https://youtrack.jetbrains.com/issue/JEWEL-1307)** Fixed a crash when the user selects text across a `Tooltip` or
  another popup that is inside a `SelectionContainer`. The content of a `Popup` is no longer a part of the selection
  ([#3491](https://github.com/JetBrains/intellij-community/pull/3491))

### Deprecated API

* **[JEWEL-938](https://youtrack.jetbrains.com/issue/JEWEL-938)** Deprecated legacy  `SelectableLazyColumn` entry points in favor of explicit
  single/multi selection lazy column APIs ([#3450](https://github.com/JetBrains/intellij-community/pull/3450))
* **[JEWEL-938](https://youtrack.jetbrains.com/issue/JEWEL-938)** Deprecated legacy 2-arg
  `rememberSelectableLazyListState(...)` ([#3450](https://github.com/JetBrains/intellij-community/pull/3450))
  * Use `rememberSingleSelectionLazyListState` and `rememberMultiSelectionLazyListState`
    APIs instead
* **[JEWEL-1228](https://youtrack.jetbrains.com/issue/JEWEL-1228)** `BannerMetrics` constructor has been deprecated in favor of the new
  constructor that takes `borderWidth`, `cornerSize` and
  `paddingValues` ([#3390](https://github.com/JetBrains/intellij-community/pull/3390))
  * `BannerMetrics.Companion.default(borderWidth: Dp)` has been deprecated in favor of
    `BannerMetrics.Companion.default(borderWidth: Dp, cornerSize: CornerSize, paddingValues: PaddingValues)`
* **[JEWEL-1302](https://youtrack.jetbrains.com/issue/JEWEL-1302)** The `VerticallyScrollableContainer` and
  `HorizontallyScrollableContainer` overloads that take a `ScrollState` and no `userScrollEnabled` are now hidden deprecated
  overloads, kept for binary compatibility only. Source callers resolve to the overloads with `userScrollEnabled` unchanged
  ([#3484](https://github.com/JetBrains/intellij-community/pull/3484))

## v0.36 (2026-04-27)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version  |
|----------------------------|-------------------------------|---------------------|
| 2025.3.4, 2026.1.1         | 1.10.0                        | 0.36.0-261.24374.85 |

### ⚠️ Important Changes

* [**JEWEL-1024**](https://youtrack.jetbrains.com/issue/JEWEL-1024) Added 'dismissOnLoseFocus' property to SpeedSearchArea, allowing users to choose if they want to keep the input visible on lose focus ([#3361](https://github.com/JetBrains/intellij-community/pull/3361))
  * This is important for cases that you want to use SpeedSearch as a filter
* [**JEWEL-1024**](https://youtrack.jetbrains.com/issue/JEWEL-1024) [Binary breaking change!] The `isVisible` property in `SpeedSearchArea` changed from `val` to `var`, adding a setter to the ABI. Code that implements this type against an older version will fail with `AbstractMethodError` at runtime once the setter is called (plain usage/reading `isVisible` is unaffected). Recompile against this version ([#3361](https://github.com/JetBrains/intellij-community/pull/3361))


### New features

* [**JEWEL-1024**](https://youtrack.jetbrains.com/issue/JEWEL-1024) Added support for filtering Collections using SpeedSearchMatcher ([#3361](https://github.com/JetBrains/intellij-community/pull/3361))
  * Check the '.filter()' extension functions available in the 'org.jetbrains.jewel.foundation.search' package

* [**JEWEL-368**](https://youtrack.jetbrains.com/issue/JEWEL-368) Added `Modifier.clientRegion` to simplify creating a custom title bar ([#3362](https://github.com/JetBrains/intellij-community/pull/3362))

### Bug fixes

* [**JEWEL-1024**](https://youtrack.jetbrains.com/issue/JEWEL-1024) Fixed an issue in `SelectableLazyColumn`s where it was not triggering the `onSelectedIndexesChange` lambda when the selection is changed by `SpeedSearch` ([#3361](https://github.com/JetBrains/intellij-community/pull/3361))
* [**JEWEL-1258**](https://youtrack.jetbrains.com/issue/JEWEL-1258) Fixed missing `remember` keys in `DefaultMarkdownBlockRenderer` and `GitHubTableBlockRenderer` that caused stale `onUrlClick` callbacks and `enabled` state when these values changed ([#3432](https://github.com/JetBrains/intellij-community/pull/3432))
* [**JEWEL-368**](https://youtrack.jetbrains.com/issue/JEWEL-368) Fixed custom title bar mouse event (drag/press) not moving the window some times ([#3362](https://github.com/JetBrains/intellij-community/pull/3362))
* [**JEWEL-921**](https://youtrack.jetbrains.com/issue/JEWEL-921) A series of modifiers are now more performant, since they now use `Modifier.Node` API: ([#3423](https://github.com/JetBrains/intellij-community/pull/3423))
  * `trackWindowActivation`
  * `trackComponentActivation`
  * `trackActivation`
  * `onActivated`
  * `border`
* [**JEWEL-1303**](https://youtrack.jetbrains.com/issue/JEWEL-1303) Fixed two potential sources of infinite recompositions:
  * `TextStyle` instances in `IntUiTypography` were being re-allocated on every recomposition instead of being cached ([#3486](https://github.com/JetBrains/intellij-community/pull/3486))
  * `StandalonePainterHintsProvider` and `BridgePainterHintsProvider`/`BridgeMessageResourceResolver` were being re-allocated on every recomposition of `IntUiTheme` and `SwingBridgeTheme` ([#3486](https://github.com/JetBrains/intellij-community/pull/3486))

### Other

* [**JEWEL-1297**](https://youtrack.jetbrains.com/issue/JEWEL-1297) Update Jewel release flow and Metalava API compatibility checks ([#3465](https://github.com/JetBrains/intellij-community/pull/3465))

## v0.35 (2026-03-30)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version                        |
|----------------------------|-------------------------------|-------------------------------------------|
| 2025.3.3, 2026.1.1         | 1.10.0                        | 0.35.0-253.33813.55, 0.35.0-261.23567.198 |

### ⚠️ Important Changes

* **IJPL-159489** The XML parser that patches SVG icons no longer accepts a DOCTYPE declaration, and it does not load external entities or external DTDs. An SVG icon that has a DOCTYPE declaration no longer loads when a painter hint patches it, such as a palette or a stroke hint. This change is only in the 0.35 builds for IJP 2026.1 ([`d8932b7a`](https://github.com/JetBrains/intellij-community/commit/d8932b7abfbfc3e2aa00254ae027fc656dc7ac34))

### New features

* **JEWEL-1069** Added a new button variant called `SlimButton`, which has both `DefaultSlimButton` and `OutlinedSlimButton` styles ([#3360](https://github.com/JetBrains/intellij-community/pull/3360))

### Bug fixes

* **JEWEL-1223** [JEWEL-1223](https://youtrack.jetbrains.com/issue/JEWEL-1223) "java.lang.IllegalArgumentException: Header cannot be empty" when editing an HTML table ([#3382](https://github.com/JetBrains/intellij-community/pull/3382))
* **JEWEL-1272** [JEWEL-1272](https://youtrack.jetbrains.com/issue/JEWEL-1272) Fix FencedCodeBlock Binary Compatibility Crash ([#3437](https://github.com/JetBrains/intellij-community/pull/3437))
* **JEWEL-1280** [JEWEL-1280](https://youtrack.jetbrains.com/issue/JEWEL-1280) Jewel painter: catch Exception instead of RuntimeException in tryLoadingResource ([#3443](https://github.com/JetBrains/intellij-community/pull/3443))
* **JEWEL-1284** Fixed `SelectableLazyColumn` selecting items on click and on initial focus even when `SelectionMode.None` was set ([#3446](https://github.com/JetBrains/intellij-community/pull/3446))
* **JEWEL-1059** Enabling the custom popup renderer (`-Djewel.customPopupRender=[true|false]`) now renders the popups as expected on Windows. This change is only in the 0.35 builds for IJP 2026.1 ([#3348](https://github.com/JetBrains/intellij-community/pull/3348))
* **JEWEL-1263** Fixed `NoClassDefFoundError: com.sun.jna.Library` in standalone applications by including JNA as a transitive dependency in `jewel-int-ui-standalone` ([#3436](https://github.com/JetBrains/intellij-community/pull/3436))

## v0.34 (2026-02-17)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version   |
|----------------------------|-------------------------------|----------------------|
| 2025.3.3, 2026.1 EAP       | 1.10.0                        | 0.34.0-253.31033.149 |

### ⚠️ Important Changes

* **JEWEL-1221** TabStrip is not using the HorizontallyScrollableContainer as it mandates some behavior that should not apply to the TabStrip ([#3376](https://github.com/JetBrains/intellij-community/pull/3376))
  * All functionality should remain the same
* **JEWEL-741** [Source breaking change!] The `mimeType: MimeType?` parameter name from `FencedCodeBlock` class was changed to `language: String?`, which takes the raw string for the code block language identifier. This won't introduce binary nor behavioural changes since `MimeType` is a value class that is seen as `String?` by the compiler ([#3171](https://github.com/JetBrains/intellij-community/pull/3171))
* **JEWEL-954** Added popup advertisement support with new `PopupAd` component, `PopupAdStyle` theming, and `adContent` parameter to `PopupContainer` and `Menu` components ([#3358](https://github.com/JetBrains/intellij-community/pull/3358))
* **JEWEL-1224** Bumped CMP version to 1.10.0

### New features

* **JEWEL-741** Markdown code blocks fall back to TextMate token-based highlighting when semantic highlighting is unavailable and the TextMate plugin is installed. ([#3171](https://github.com/JetBrains/intellij-community/pull/3171))
* **JEWEL-954** Popups now have an ad content slot in which can be used to add a helper text to the menu ([#3358](https://github.com/JetBrains/intellij-community/pull/3358))
* **JEWEL-992** Input Fields: Added automatic cursor hiding on macOS when typing. The cursor hides while typing and reappears when the mouse moves, matching the native macOS behavior seen in IntelliJ Platform text fields ([#3372](https://github.com/JetBrains/intellij-community/pull/3372))

### Bug fixes

* **JEWEL-1188** Fixed caret not moving when clicking in an editable combo box text field while its popup is visible ([#3352](https://github.com/JetBrains/intellij-community/pull/3352))
* **JEWEL-1199** JewelComposePanelWrapper now handles focus on Swing Interop components without stealing the focus when it gets clicked/focused ([#3368](https://github.com/JetBrains/intellij-community/pull/3368))
* **JEWEL-1240** Fixed improper positioning of the scrollbar in undecorated `TextArea`s ([#3391](https://github.com/JetBrains/intellij-community/pull/3391))
* **JEWEL-741** Fixed a bug where the mime type string for the Go language was actually returning MimeType.YAML ([#3171](https://github.com/JetBrains/intellij-community/pull/3171))
* **JEWEL-741** Fixed a bug where the `displayName` wasn't returning the correct display name for mime types that also defined a `role` ([#3171](https://github.com/JetBrains/intellij-community/pull/3171))
* **JEWEL-1189** Fixed the `ListComboBox` popup clipping its items at the top and bottom edges while the list scrolls. The content padding is now a part of the scrollable list ([#3375](https://github.com/JetBrains/intellij-community/pull/3375))
* **JEWEL-1213** Fixed the scrollbar of a scrollable `PopupContainer` drawing outside the rounded corners of the popup ([#3379](https://github.com/JetBrains/intellij-community/pull/3379))
* **JEWEL-1222** Fixed a crash in the scrollable containers with an always-visible scrollbar when the available size is smaller than the scrollbar ([#3389](https://github.com/JetBrains/intellij-community/pull/3389))

### Deprecated API

* **JEWEL-741** `MimeType` value class has been deprecated, along with all of its functions, variables and extensions ([#3171](https://github.com/JetBrains/intellij-community/pull/3171))
* **JEWEL-741** `CodeHighlighter.highlight(code: String, mimeType: MimeType?)` has been deprecated. Please use `highlight(code: String, language: String)` ([#3171](https://github.com/JetBrains/intellij-community/pull/3171))

## v0.33 (2025-12-19)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version |
|----------------------------|-------------------------------|--------------------|
| 2025.3.2, 2026.1 EAP       | 1.10.0-rc01                   | 0.33.0-253.29795   |

Last release of 2025, with plenty of fixes and new features. See you in 2026! 👋

### ⚠️ Important Changes

* **JEWEL-941** If a Markdown paragraph contains only image components, it will use a `FlowRow` with `Image`s instead of inlines in `Text` ([#3285](https://github.com/JetBrains/intellij-community/pull/3285))
    * This allows for better performance and for some nice visual polish, too
* **JEWEL-1058** The default Markdown image resolver is now capable of resolving local images by a relative path from the source file, or by absolute path ([#3292](https://github.com/JetBrains/intellij-community/pull/3292))
* **JEWEL-1136** ComboBoxes now only use the width required by the label if no width modifier is applied to them ([#3301](https://github.com/JetBrains/intellij-community/pull/3301))
    * Note that it's highly recommended to set a fixed width to ensure UI consistency (i.e., always apply one of these modifiers: `width`, `widthIn`, `fillMaxWidth`, `weight`, ...)
* **JEWEL-1185** Bumped CMP version to 1.10.0-rc01 ([#3329](https://github.com/JetBrains/intellij-community/pull/3329))

### New features

* **JEWEL-876** Improved default string resources handling for standalone ([#3293](https://github.com/JetBrains/intellij-community/pull/3293))
    * We implemented the new `DynamicBundle` API to support loading string from resources in standalone
    * This API is modeled after the IJPL's version of the same name
* **JEWEL-1007** Updated `ComboBox` padding values to better match Swing ([#3290](https://github.com/JetBrains/intellij-community/pull/3290))
* **JEWEL-1058** Introduced `ImageSourceResolver.default`, which allows setting the resolver capabilities (e.g., external URIs, .jar resources, and local images), as well as whether to log resolve issues ([#3292](https://github.com/JetBrains/intellij-community/pull/3292))
* **JEWEL-1070** Annotated UI text parameters with the `@Nls` annotations for better IJPL tooling support ([#3331](https://github.com/JetBrains/intellij-community/pull/3331))
* **JEWEL-1072** Added the experimental `EmbeddedToInlineCssStyleSvgPatchHint` painter hint to support rendering SVG files with embedded CSS class selectors exported from vector graphics editors ([#3335](https://github.com/JetBrains/intellij-community/pull/3335))
    * Converts CSS <style> blocks with .className selectors to inline style attributes during SVG loading
    * Supports CSS cascade (multiple classes, inline style precedence), minified CSS, comments, CDATA sections, and URL references for gradients/patterns
    * Interactive showcase demo added to Icons panel demonstrating the feature
    * For more information, see the `EmbeddedToInlineCssStyleSvgPatchHint` documentation and the [PR](https://github.com/JetBrains/intellij-community/pull/3335)
* **JEWEL-1074** Support center and right alignment in HTML blocks embedded in Markdown ([#3313](https://github.com/JetBrains/intellij-community/pull/3313))
* **IJPL-212347** `TextField` and `TextArea` now support the IDE Undo and Redo actions in the bridge ([`5954f467`](https://github.com/JetBrains/intellij-community/commit/5954f4674d9e7b95669cadc9fa6625337961f880))

### Bug fixes

* **JEWEL-553** Fixed `TabStrip` scrollbar to better align with Swing's ([#3289](https://github.com/JetBrains/intellij-community/pull/3289))
  * In particular, `TabStrip` now only shows the scrollbar when the container is hovered
* **JEWEL-941** Fixed Markdown images taking up too much space when they fail to load ([#3285](https://github.com/JetBrains/intellij-community/pull/3285))
* **JEWEL-1007** Fixed `ListComboBox` to now visually match Swing when the list is empty ([#3290](https://github.com/JetBrains/intellij-community/pull/3290))
* **JEWEL-1057** Fixed a bug in decorated window action icons (close, maximize, and minimize) where they weren't properly showing on Linux targets ([#3310](https://github.com/JetBrains/intellij-community/pull/3310))
* **JEWEL-1061** Fixed several issues with buttons, most of which only impact split buttons ([#3283](https://github.com/JetBrains/intellij-community/pull/3283))
    * Fixed a bug with `*SplitButton`s where the chevron would get squashed if the button wasn't wide enough to fit both the main and secondary content
    * Fixed a bug with `*SplitButton`s where the divider height was limited, and would not grow with the button's height if it gets taller than the minimum height
    * Fixed several bugs with `*Button` colours in standalone, especially in the disabled state, to realign them with Swing
    * Fixed the semantics role of the secondary action in `*SplitButton`s to be the same as in Swing
    * Fixed the modifier passed to `*SplitButton`s being applied to the wrong level, causing all sorts of unexpected behaviour (e.g., if you set a height, the button's visual height would not grow)
* **JEWEL-1067** Fixed synchronised scrolling behavior for Markdown ([#3287](https://github.com/JetBrains/intellij-community/pull/3287))
* **JEWEL-1143** Fixed missing support for hovered and pressed states in `TextField` and `TextArea` styling ([#3334](https://github.com/JetBrains/intellij-community/pull/3334))
    * Note that, due to [JEWEL-1193](https://youtrack.jetbrains.com/issue/JEWEL-1193), the hover state _for now_ only works on focused text fields/areas
* **JEWEL-1146** Fixed a Markdown issue where HTML images would not get rendered when there's nothing else in a paragraph ([#3311](https://github.com/JetBrains/intellij-community/pull/3311))
* **JEWEL-1155** Fixed a Markdown tables issue where a cell's content would draw beyond the cell bounds when it's too wide for the cell ([#3317](https://github.com/JetBrains/intellij-community/pull/3317))
* **JEWEL-1163, JEWEL-1165** Fixed context menu issues with native custom renderer ([#3324](https://github.com/JetBrains/intellij-community/pull/3324))
    * Fixed the positioning logic on `BasicTextField`s context menus
    * Fixed spurious calls to `onGloballyPositioned` when the popup container (Swing `JDialog`, or IJP's `JBPopup`) gets dismissed
    * Fixed issues where the "Key Up" event from the click that displayed the popup was immediately dismissing it
* **JEWEL-1161** Updated the shadow colors of menus and popup containers in the bridge to match the ones in standalone ([#3323](https://github.com/JetBrains/intellij-community/pull/3323))

### Deprecated API

* **JEWEL-1067** `ScrollingSynchronizer#scrollToLine` is now marked as non-extendable (`@ApiStatus.NonExtendable`), in favor of new methods `ScrollingSynchronizer#scrollToCoordinate` and `ScrollingSynchronizer#findYCoordinateToScroll` ([#3287](https://github.com/JetBrains/intellij-community/pull/3287))

## v0.32.1 (2025-12-01)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version   |
|----------------------------|-------------------------------|----------------------|
| 2025.3, (2026.1)           | 1.10.0-alpha01                | 0.32.1-253.28294.285 |

Hotfix release for an issue introduced by CMP 1.10.0-alpha01.

### Bug fixes
* **JEWEL-1160** Disabled the (broken) new context menus API introduced in Compose Foundation
  * The CMP flag was enabled in 1.10.0-alpha01 and causes context menus to be broken across Jewel, as we do not support
    the new API yet (we're still missing work on the CMP side to be able to adopt it)
  * CMP disables the flag in 1.10.0-alpha03, but we've postponed bumping the CMP version to the 0.33 release due to other
    issues in later CMP 1.10.0 builds that need to be addressed
* **JEWEL-1158, JEWEL-1159** Fixed multiple issues with text context menus ([#3322](https://github.com/JetBrains/intellij-community/pull/3322))
  * Fixed a crash with the context menu when a `SelectionContainer` has no selection
    * The copy/cut context menu items should not show/be enabled in that case, but due to [CMP-9329](https://youtrack.jetbrains.com/issue/CMP-9329) the copy menu is always visible
    * When the copy or cut actions are clicked, there is a crash
    * Making sure the actions are disabled if visible when the selection is empty fixes the issue
  * Fixed a bug where, in the IDE, the `BasicTextField` context menu would not show a Paste action when it should
    * This was because of an undocumented CMP requirement causing an internal casting to fail
  * Fixed a bug where the context menu could show as empty in some cases, such as the one described above.
    * Now, it checks whether it's empty before showing; it only shows if there are any items.
    * As an additional cosmetic improvement, we now show a divider in the context menu between _Cut_/_Copy_/_Paste_, and _Select All_.
  * Fixed a cosmetic issue where the disabled shortcuts and icons in menu items were not appropriately looking disabled.

## v0.32 (2025-11-25)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version   |
|----------------------------|-------------------------------|----------------------|
| 2025.3, (2026.1)           | 1.10.0-alpha01                | 0.32.0-253.28294.205 |

This is a small release, not too much going on. But we still shipped a big improvement to Markdown rendering, which now supports some basic HTML too!

### ⚠️ Important Changes

* **This version is not available on IJP 252** since there has not been any 252 release since the Jewel 0.31 release.
  * The upcoming IJP 2026.1 will include all changes from this version.
* The CMP version is now [1.10.0-alpha01](https://kotlinlang.org/docs/multiplatform/whats-new-compose-110.html) (new major version)
* **JEWEL-1043** A few deprecated Markdown APIs have been hidden to promote new non-deprecated overloads ([#3267](https://github.com/JetBrains/intellij-community/pull/3267))
  * The change is non-breaking, both in terms of binary and source compatibility
* **IJPL-214896** The Compose Runtime dependency has been moved out of the `intellij.libraries.compose.foundation.desktop` module and into the `intellij.libraries.compose.runtime.desktop` module
  * You will likely need to add that to your plugin's `plugin.xml` dependencies
  * If you use Jewel in a plugin built through the IntelliJ Platform Gradle plugin, you'll also need to add a `bundledModule` dependency entry until the plugin includes it in the `composeUI` helper
* **JEWEL-982** `Popup`, `PopupManager`, and `PopupRenderer` are now stable APIs. They are no longer marked as experimental ([#3268](https://github.com/JetBrains/intellij-community/pull/3268))
* **JEWEL-1032** SplitButtons and ComboBoxes pop-ups are now allowed to grow over the owner's width ([#3262](https://github.com/JetBrains/intellij-community/pull/3262))
  * You can still limit the pop-up width to always match the owner width by passing the `Dp.Hairline` in the `maxPopupWidth` property
  * Note that this is not true for "ListComboBoxes" as they use a Lazy component, which always occupies the whole width
    * If you want to allow the pop-up to grow, just use the `maxPopupWidth` parameter with a bigger value
* **JEWEL-1052** `DataProviderNode` is now annotated as internal Jewel API (and no longer deprecated) as it was always supposed to be ([#3277](https://github.com/JetBrains/intellij-community/pull/3277))
* **JEWEL-1052** Several deprecated API with source-compatible overloads have been hidden ([#3277](https://github.com/JetBrains/intellij-community/pull/3277))
  * Note: source compatibility can always be broken if you try hard enough, but this only affects cases where it should not be an issue for anyone, and on APIs deprecated since at least Jewel 0.29

### New features

* **JEWEL-966** Added `overflow`, `softWrap`, and `maxLines` parameters (in a non-breaking way) to `CheckboxRow`, `TriStateCheckboxRow`, and `RadioButtonRow` overloads that take in a string parameter instead of a slot. This allows users to easily ellipsize/set a max height on those overloads without having to go to the slot-based versions ([#3281](https://github.com/JetBrains/intellij-community/pull/3281))
* **JEWEL-1018** Added `SpeedSearchableComboBox` component that supports speed search ([#3250](https://github.com/JetBrains/intellij-community/pull/3250))
  * It is available inside a `SpeedSearchArea` and has a similar syntax to a normal `ListComboBox`
* **JEWEL-1043** Added initial support for basic HTML in the Markdown renderer ([#3267](https://github.com/JetBrains/intellij-community/pull/3267))
  * Supported tags: `h1..6`, `b`/`strong`, `i`/`em`, `s`/`strike`/`del`, `p`, `br`, `code`, `pre`, `ol`/`ul`/`li`, `a`, `img`, `table`/`th`/`tr`/`td`
  * Supported scroll syncing for code blocks and lists
  * Attributes and custom CSS styling are out of scope of this feature
  * Known issue: ordered and unordered list items use the top-level style regardless of their actual level (JEWEL-1056)
  * Known issue: horizontal alignments are not supported yet (JEWEL-1074)
* **JEWEL-1028** Added `toolwindowBackground` to Jewel global colours ([#3275](https://github.com/JetBrains/intellij-community/pull/3275))
* **JEWEL-1032** All ComboBoxes API now have parameters to control the pop-up ([#3262](https://github.com/JetBrains/intellij-community/pull/3262)). They are:
  * `maxPopupHeight` - Defines the maximum height for pop-up
  * `maxPopupWidth` - Defines the maximum width for the pop-up
    * This property will always be coerced to have at least the same width as the owner
  * `popupModifier` - Modifier applied to the pop-up container that can be used to control other properties
* **IJPL-207124** Compose text fields in the IDE now support the Paste from History action ([`14b8795b`](https://github.com/JetBrains/intellij-community/commit/14b8795be5b3456946005a1b7eabe840119c7c39))

### Bug fixes
* **JEWEL-1013, JEWEL-1016** Fixed missing popup shadows for CMP-based popups ([#3253](https://github.com/JetBrains/intellij-community/pull/3253))
  * This does not affect native popups, as they delegate the shadow drawing to the OS and they always had the correct shadow
* **JEWEL-1033** Fixed all `*Icon*Button` components to properly look disabled when their `enabled` parameter is set to false ([#3278](https://github.com/JetBrains/intellij-community/pull/3278))
* **JEWEL-1052** Fixed a stack overflow issue when using a deprecated `BasicLazyTree` overload ([#3277](https://github.com/JetBrains/intellij-community/pull/3277))
* **JEWEL-1054** Fixed a race condition with selection management in the dropdown component if used in a non-canonical way ([#3286](https://github.com/JetBrains/intellij-community/pull/3286))

### Deprecated API

* **JEWEL-1032** Deprecated all SplitButtons and ComboBoxes composables that don't support `maxPopupWidth` or `popupModifier` ([#3262](https://github.com/JetBrains/intellij-community/pull/3262))
* **JEWEL-1037** Deprecated unsafe accessors for `ThemeColorPalette` to avoid users running into crashes at runtime and added exhaustive KDoc documentation to the class to explain why ([#3282](https://github.com/JetBrains/intellij-community/pull/3282))
* **JEWEL-1052** `MenuItemColors` styling APIs using the deprecated-to-hide `MenuItemState` APIs have been deprecated-to-hide, too ([#3277](https://github.com/JetBrains/intellij-community/pull/3277))

## v0.31 (2025-10-14)

| Min supported IJP versions | Compose Multiplatform version | Standalone Version                    |
|----------------------------|-------------------------------|---------------------------------------|
| 2025.2.4, 2025.3 EAP       | 1.9.0                         | 0.31.0-253.28086.58, 0.31.0-252.27409 |

### ⚠️ Important Changes

* **IJP 251 is no longer supported** as of this release. Jewel policy remains to support the current stable version and the upcoming IJP version.
* **JEWEL-996** Updated Compose Multiplatform version to 1.9.0 stable ([#3241](https://github.com/JetBrains/intellij-community/pull/3241))
* **JEWEL-1030** A few methods/composable functions that received new parameters, but kept the source compatibility, had their deprecation level changed to `Hidden` ([#3255](https://github.com/JetBrains/intellij-community/pull/3255))
  * Methods that got hidden are:
    * `JewelComposeNoThemePanel` (method without `focusOnClickInside`)
    * `JewelComposePanel` (method without `focusOnClickInside`)
    * `compose` (methods without `focusOnClickInside`)
* **IJPL-190638** Removed the deprecated `thenIf` modifier from `org.jetbrains.jewel.ui.util`. Use the one in `org.jetbrains.jewel.foundation.modifier` ([`30908c54`](https://github.com/JetBrains/intellij-community/commit/30908c542d43a741f03e8be1c001d530b772ccc0))

### New features

* **JEWEL-146** Created `SpeedSearchArea` container to provide [speed search](https://www.jetbrains.com/help/idea/speed-search-in-the-tool-windows.html) functionality
  * Speed search is implemented for `SelectableLazyColumn` (in ([#3214](https://github.com/JetBrains/intellij-community/pull/3214))) and `Tree` (in ([#3242](https://github.com/JetBrains/intellij-community/pull/3242))) components
  * `ComboBox`es are not yet supported, but should be in 0.32
  * By default, it does IDE-like "smart matching", implemented by `SpeedSearchMatcher.patternMatcher()`
  * A more classical substring matching behaviour is also optionally available via `SpeedSearchMatcher.substringMatcher()`
  * You can implement `SpeedSearchMatcher` to provide your own matching logic
* **JEWEL-964** Added a `PopupMenu` variant that takes a `PopupPositionProvider` as parameter ([#3202](https://github.com/JetBrains/intellij-community/pull/3202))

### Bug fixes

* **JEWEL-146** Fixed an issue in the `LazyListState.visibleItemsRange` and  `SelectableLazyListState.visibleItemsRange` methods that were returning one more item than they should have ([#3214](https://github.com/JetBrains/intellij-community/pull/3214))
* **JEWEL-146** Fixed potential crashes in the IDE when reading `ComboBox.padding`, `TabbedPane.tabInsets`, and `SpeedSearch.borderInsets` from the LaF ([#3235](https://github.com/JetBrains/intellij-community/pull/3235))
* **JEWEL-174** Fixed toolwindows in the IDE not getting focused when clicking in an empty area or a non-focusable child composable ([#3228](https://github.com/JetBrains/intellij-community/pull/3228))
* **JEWEL-857** Fixed `SimpleListItem`'s semantics to ensure screen readers will read the content description from the children elements ([#3227](https://github.com/JetBrains/intellij-community/pull/3227))
* **JEWEL-857** Fixed `SelectableLazyColumn`'s semantics to ensure screen readers will read the content description from the children elements ([#3227](https://github.com/JetBrains/intellij-community/pull/3227))
* **JEWEL-857** Fixed `SelectableLazyColumn`'s semantics to ensure screen readers will read the selected/unselected state of items correctly ([#3227](https://github.com/JetBrains/intellij-community/pull/3227))
  * If the list uses multiple selection mode, items will be considered as checkboxes
  * If the list uses single selection mode, items will be considered as radio buttons
* **JEWEL-914** Fixed the `Chip` component's appearance in the IDE ([#3239](https://github.com/JetBrains/intellij-community/pull/3239))
* **JEWEL-952** Fixed an issue with menus where multiple sub-menus could be opened at the same time ([#3201](https://github.com/JetBrains/intellij-community/pull/3201))
* **JEWEL-953** Fixed keyboard navigation on custom native popups, in both standalone and the IDE ([#3208](https://github.com/JetBrains/intellij-community/pull/3208))
  * Now, clicking the left arrow only closes the top level
  * Also fixes incorrect popup focus forcing in the IDE
* **JEWEL-953** Fixed keyboard navigation on custom native popups in standalone to cycle around like it does the IDE ([#3208](https://github.com/JetBrains/intellij-community/pull/3208))
* **JEWEL-953** Fixed behaviour when `dismissOnClickOutside = false` for custom native popups in standalone ([#3208](https://github.com/JetBrains/intellij-community/pull/3208))
* **JEWEL-961,JEWEL-984** Fixed issues where `ListComboBox`es were not making focused entries fully visible on keyboard navigation ([#3237](https://github.com/JetBrains/intellij-community/pull/3237))
* **JEWEL-961,JEWEL-984** Fixed issues with string-based `ListComboBox`es not closing when pressing enter ([#3237](https://github.com/JetBrains/intellij-community/pull/3237))
* **JEWEL-961,JEWEL-984** Fixed issues in `ListComboBox`es scrolling to only move by one item at a time, to match Swing implementations ([#3237](https://github.com/JetBrains/intellij-community/pull/3237))
* **JEWEL-962** Fixed `ListComboBox` to properly scroll to ensure the selected item is visible when first opening the popup ([#3243](https://github.com/JetBrains/intellij-community/pull/3243))
* **JEWEL-962** Fixed `ListComboBox` to properly reset the scroll position when the popup is dismissed ([#3234](https://github.com/JetBrains/intellij-community/pull/3234))
* **JEWEL-1001** Fixed the text line height calculation in the IDE when the IDE zoom level is not 100% ([#3236](https://github.com/JetBrains/intellij-community/pull/3236))
* **JEWEL-1002** Fixed an issue that required explicitly providing a theme `instanceUuid` in standalone themes and could cause crashing at startup ([#3216](https://github.com/JetBrains/intellij-community/pull/3216))
* **JEWEL-1006** Fixed an issue in the custom popup renderer in standalone that was incorrectly triggering the "click outside" callback when a submenu was clicked ([#3238](https://github.com/JetBrains/intellij-community/pull/3238))

### Deprecated API

* **JEWEL-146** Deprecated `SelectableLazyColumn` overload that does not accept an `interactionSource` as parameter ([#3214](https://github.com/JetBrains/intellij-community/pull/3214))

## v0.30 (2025-09-04)

| Supported IJP versions | Compose Multiplatform version | Standalone Version                 |
|------------------------|-------------------------------|------------------------------------|
| 2025.2.2+, 2025.1.5+   | 1.9.0-beta03                  | 0.30.0-252.26252, 0.30.0-251.28458 |

### ⚠️ Important Changes

* **JEWEL-892** All Jewel internal and experimental APIs are now also annotated with the corresponding `ApiStatus` annotation ([#3136](https://github.com/JetBrains/intellij-community/pull/3136))
  * This means they'll be correctly identified as such by all JetBrains tooling, including the Plugin DevKit and Marketplace.
* **JEWEL-896** Extracted Coil dependency as a separate library out of the Markdown Images extension, so other plugins can use it too ([`6d9016a`](https://github.com/JetBrains/intellij-community/commit/6d9016a))
* **JEWEL-897** Experimental API `renderImagesContent` renamed to `renderImageContent` (singular) ([#3145](https://github.com/JetBrains/intellij-community/pull/3145))
* **JEWEL-915** Removed the experimental `JewelToolWindowNoThemeComposePanel` and `composeForToolWindowWithoutTheme` APIs — they were identical to the non-`ToolWindow` variants ([#3143](https://github.com/JetBrains/intellij-community/pull/3143))
* **JEWEL-920** The default `Indication` has been set to a no-op implementation in both standalone and bridge, instead of the previous default implementation we inherited from Compose ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
  * We handle visual states separately from the `Indication` API, and as such this would only cause visual issues when using certain modifiers (e.g., `selectable`)
* **JEWEL-920** The experimental slot-based `ComboBox` overload has changed in a **breaking** way by reordering its parameters ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
* **JEWEL-949** All the experimental `*.render` Markdown renderer APIs have been renamed and have lost the `onTextClick` parameter (non-breaking change) ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
  * They now all have a default implementation that delegates to the new counterparts, ignoring `onTextClick`
* **JEWEL-949** The experimental `Markdown` and `LazyMarkdown` composables have lost the `onTextClick` parameter (non-breaking change) ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
* **JEWEL-949** The experimental API `ImageRendererExtension.renderImagesContent` was renamed to `renderImageContent` (singular "image") in a **breaking** manner ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
* **JEWEL-949** The experimental `GitHubTableBlockRenderer` has been made private ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
* **JEWEL-963** The 'int-ui-decorated-window' is now obsolete and will be removed in the future ([#3175](https://github.com/JetBrains/intellij-community/pull/3175))
  * Please update your dependencies to use the 'decorated-window' library directly
* **JEWEL-963** The 'decorated-window' module does not include the copies from Classes/Interfaces/Methods of JBR-Api ([#3175](https://github.com/JetBrains/intellij-community/pull/3175))
  * If you need access to any JBR-Api method, please use the official library instead - https://github.com/JetBrains/JetBrainsRuntimeApi
* **JEWEL-967** Updated CMP version to 1.9.0-beta03 ([#3188](https://github.com/JetBrains/intellij-community/pull/3188))
* **JEWEL-972** Updated dividers so they are not accessible by screen readers ([#3182](https://github.com/JetBrains/intellij-community/pull/3182))
* **JEWEL-980** `LocalMessageResourceResolverProvider` was not marked as experimental, but should have. This has been rectified ([#3191](https://github.com/JetBrains/intellij-community/pull/3191))
* **JEWEL-985** `JewelTheme.instanceUuid` and `LocalThemeInstanceUuid` are now stable ([#3193](https://github.com/JetBrains/intellij-community/pull/3193))
* **IJPL-200569** Internal classes generated by Compose Compiler Plugin are no longer considered part of the public API ([`161c8f7`](https://github.com/JetBrains/intellij-community/commit/161c8f7))
* **IJPL-174837** Moved Jewel Showcase sample to the DevKit plugin so it's available in the IDE by default (253+) ([`62c5e21`](https://github.com/JetBrains/intellij-community/commit/161c8f7))

### New features

* **JEWEL-286** Added support for `IconButton`s with a transparent background ([#3129](https://github.com/JetBrains/intellij-community/pull/3129))
  * Use a regular `IconButton` and set its style to the new `JewelTheme.transparentIconButtonStyle`
* **JEWEL-686** Added new `Default*Banner` and `Inline*Banner` components with support for automatically hiding the overflowing actions into a dropdown menu ([#3124](https://github.com/JetBrains/intellij-community/pull/3124))
* **JEWEL-875** Added new slot-based API variants to the default banner that accept a Composable as content, getting feature parity with inline banners ([#3132](https://github.com/JetBrains/intellij-community/pull/3132))
* **JEWEL-873** Added experimental support for Popups using a native window to standalone, too ([#3153](https://github.com/JetBrains/intellij-community/pull/3153))
  * Like for the bridge counterpart shipped in 0.29.0, this **experimental** feature is enabled via `JewelFlags`
  * This feature allows your popups to draw outside your Compose Panel/Window
  * The implementation is based on `JDialog` and requires one of the following conditions to work:
    * Use the JetBrains Runtime;
    * Enabled the `compose.interop.blending` system property;
    * Set the LaF flag `Panel.background` to a transparent value;
  * If none of the requirements are met, it falls back to the Compose implementation to avoid UI glitches
  * Please report any bugs and issues you find in both the standalone and bridge implementations!
* **JEWEL-877** Added a `Brush.cssLinearGradient()` API that allows you to create CSS-like linear gradients ([#3121](https://github.com/JetBrains/intellij-community/pull/3121))
  * More info in [this article](https://blog.sebastiano.dev/say-hi-like-youre-ai-gradient-text-in-compose-for-desktop/)
* **JEWEL-897** You can now include local images in your Markdown content. Simply add your image files (like PNGs, JPGs, or SVGs) to your `src/main/resources` folder and reference them directly. For example, to display `my-logo.png` located in `src/main/resources/images/`, you would write: `![My Logo](images/my-logo.png)` ([#3145](https://github.com/JetBrains/intellij-community/pull/3145))
* **JEWEL-911** Added `warning` and `disabledSelected` colors to `TextColors` ([#3144](https://github.com/JetBrains/intellij-community/pull/3144))
* **JEWEL-913** Added a factory function for `InlineMarkdownRenderer` to help you create an inline Markdown renderer ([#3156](https://github.com/JetBrains/intellij-community/pull/3156))
* **JEWEL-920** Added a simpler Boolean-based variant to `Modifier.outline()` ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
* **JEWEL-943** Added new `InfoText` component to easily show info-styled text ([#3172](https://github.com/JetBrains/intellij-community/pull/3172))
* **JEWEL-948** Added a new overload for scrollable containers that takes a more general `ScrollableState` parameter, that can be used with all lazy containers, as well as non-lazy containers that want to own their scroll modifier ([#3166](https://github.com/JetBrains/intellij-community/pull/3166))
* **JEWEL-940** The current Jewel API version is available at runtime through the `JewelBuild.apiVersionString` property ([#3179](https://github.com/JetBrains/intellij-community/pull/3179))
* **JEWEL-942** Created a new MarkdownText component to allow the use of markdown to easily format text ([#3185](https://github.com/JetBrains/intellij-community/pull/3185))
  * This method is similar to the "Text" component, but adds the parsing feature
  * Note that providing a markdown text that renders another component (such as a heading) may cause crashes
* **JEWEL-947** Added a new `Image` composable that uses Jewel's `IconKey`-based icon loading pipeline to safely load non-icon images in both standalone and bridge modes ([#3180](https://github.com/JetBrains/intellij-community/pull/3180))
* **JEWEL-950** Added a new overload for `ScrollState`-based scrollable containers that allows users to disable scrolling entirely ([#3168](https://github.com/JetBrains/intellij-community/pull/3168))

### Bug fixes

* **JEWEL-842** Fixed the Markdown editor font ligatures settings to match user's IDE settings with all fonts ([#3163](https://github.com/JetBrains/intellij-community/pull/3163))
  * We were only enabling/disabling the `liga` feature, now we also toggle `calt`.
  * Swing/the JBR uses the same two OpenType features, even though there are others too.
* **JEWEL-854** Scrollbars are now hidden from the accessibility context, preventing focus by screen readers ([#3154](https://github.com/JetBrains/intellij-community/pull/3154))
* **JEWEL-879** Fixed `Link` not updating its state correctly (hovering, clicking, focusing, etc.) when it is disabled and re-enabled ([#3128](https://github.com/JetBrains/intellij-community/pull/3128))
* **JEWEL-901** Fixed an issue in the experimental native `Popup` implementation where you needed two clicks to open the popups a second time ([#3131](https://github.com/JetBrains/intellij-community/pull/3131))
  * The popup was properly getting destroyed on dismissal, but the underlying node wasn't, causing this issue.
* **JEWEL-911** Fixed `TextColors.info` not being properly set in Darcula ([#3144](https://github.com/JetBrains/intellij-community/pull/3144))
  * This PR made reading global colours more resilient and accurate in general
* **JEWEL-916** Fixed a crash in the IntelliJ UI Inspector caused by unexpected null values in `AccessibleContext` when inspecting Jewel UI ([#3142](https://github.com/JetBrains/intellij-community/pull/3142))
* **JEWEL-917** Fixed a crash with malformed IDE themes that do not declare the `Button.arc` LaF key ([#3147](https://github.com/JetBrains/intellij-community/pull/3147))
* **JEWEL-918** Fixed the checkbox and radio button appearance in the IDE when using the Darcula theme ([#3148](https://github.com/JetBrains/intellij-community/pull/3148))
* **JEWEL-920** Fixed a bug in `BasicLazyTree` where the item background state was not properly remembered ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
* **JEWEL-920** Fixed a bug in `ListComboBox` where changing the `itemKeys` parameter value would not be picked up by the component until it exited and re-entered the composition ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
* **JEWEL-920** Fixed a bug in `CircularProgressIndicator` where changing the `frameRetriever` parameter value would not be picked up by the component until it exited and re-entered the composition ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
* **JEWEL-920** Fixed a bug where the `PopupMenu` was over-remembering some internal state ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
* **JEWEL-936** Fixed scrollable containers with `AlwaysVisible` reserving space for the scrollbar even when the content is smaller than the viewport and the scrollbar is not visible ([#3158](https://github.com/JetBrains/intellij-community/pull/3158))
* **JEWEL-936** Fixed a small bug in height calculation for horizontal scrollable containers in edge conditions ([#3158](https://github.com/JetBrains/intellij-community/pull/3158))
* **JEWEL-936** Fixed scrollbar appearance and behaviour in standalone mode on Windows and Linux ([#3158](https://github.com/JetBrains/intellij-community/pull/3158))
* **JEWEL-946** Fixed `SimpleListItem` colours in standalone and bridge ([#3160](https://github.com/JetBrains/intellij-community/pull/3160))
* **JEWEL-946** Fixed incorrect application of the "active" state in `ListComboBox` items ([#3160](https://github.com/JetBrains/intellij-community/pull/3160))
* **JEWEL-949** Fixed a bug that made it impossible to select text in a Markdown paragraph that contains one or more links ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
* **JEWEL-949** Fixed a bug where disabled fenced code blocks in Markdown would look "lighter" than indented code blocks ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
* **JEWEL-967** Fixed the Images Markdown extension artifact to correctly declare it depends on Coil3 ([#3188](https://github.com/JetBrains/intellij-community/pull/3188))
* **JEWEL-968** Fixed the Markdown console font ligatures settings to match user's IDE settings with all fonts ([#3178](https://github.com/JetBrains/intellij-community/pull/3178))
* **JEWEL-976** Fixed a `ArrayIndexOutOfBoundsException` in `ListComboBox` when passing an out-of-bounds selected index ([#3184](https://github.com/JetBrains/intellij-community/pull/3184))
* **JEWEL-985** Fixed a number of APIs that were missing the experimental annotations, or were improperly annotated as such: ([#3193](https://github.com/JetBrains/intellij-community/pull/3193))
  * `LocalCodeHighlighter` and `NoOpCodeHighlighter`
  * `LocalPopupRenderer`
* **JEWEL-986** Added missing CMP Resources transitive dependency to the `ui` module's POM ([#3195](https://github.com/JetBrains/intellij-community/pull/3195))
  * Removed unnecessary dependency on the autolink, strikethrough, and images extensions from the bridge styling module
  * Added missing dependency on the tables extension to the standalone styling module
* **JEWEL-989** Fixed `plugin.xml` dependencies for the Markdown styling modules — both standalone and bridge ([#3197](https://github.com/JetBrains/intellij-community/pull/3197))
* **JEWEL-354** Fixed theme-dependent values not updating when the theme changes without a change of `isDark`. The standalone theme and the Markdown styling now use `JewelTheme.instanceUuid` as the `remember` key ([#3155](https://github.com/JetBrains/intellij-community/pull/3155))
* **JEWEL-869** Fixed `SelectableLazyColumn` not updating its items when state that its content block reads changes ([#3112](https://github.com/JetBrains/intellij-community/pull/3112))

### Deprecated API

* **JEWEL-686** Deprecated `Banner` APIs that had a composable slot for the actions. Migrate to the versions with `linkActions` and `iconActions` parameters ([#3124](https://github.com/JetBrains/intellij-community/pull/3124))
* **JEWEL-920** Deprecated several APIs in `Menu.kt` that were left public by mistake so they can be made private as they should, in the future ([#3161](https://github.com/JetBrains/intellij-community/pull/3161))
* **JEWEL-948** Deprecated `LazyListState`- and `LazyGridState`-based APIs for scrollable containers as they can be trivially migrated to the new `ScrollableState`-based APIs ([#3166](https://github.com/JetBrains/intellij-community/pull/3166))
* **JEWEL-949** Deprecated all `MarkdownBlockRenderer.render` APIs in favour of the new APIs with better naming, and no `onTextClick` parameter ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
* **JEWEL-949** Deprecated `Markdown` and `LazyMarkdown` overloads with the `onTextClick` parameter ([#3162](https://github.com/JetBrains/intellij-community/pull/3162))
* **JEWEL-985** Deprecated `LocalMenuManager` as `MenuManager` is also deprecated ([#3193](https://github.com/JetBrains/intellij-community/pull/3193))
* **JEWEL-939** Restored the previous signatures of several APIs to keep binary compatibility ([#3164](https://github.com/JetBrains/intellij-community/pull/3164))
  * As deprecated overloads: the `ThemeDefinition` constructor, `JewelTheme.lightThemeDefinition()` and `darkThemeDefinition()`, `ProvideMarkdownStyling` with `themeName`, the `Ordered` and `Unordered` Markdown list styling factories, `TabStrip` without `interactionSource`, and the `TooltipMetrics` constructor and `defaults` without the two disappear delays
  * With no deprecation: the `MarkdownProcessor` constructor without `languageRecognizer`, and the `MarkdownBlock.ListItem` constructor without `level`

## v0.29 (2025-07-22)

| Supported IJP versions | Compose Multiplatform version | Standalone Version                 |
|------------------------|-------------------------------|------------------------------------|
| 2025.2.1+, 2025.1.4.1+ | 1.8.2                         | 0.29.0-252.24604, 0.29.0-251.27828 |

### ⚠️ Important Changes

* **IJP 243 is no longer supported** as of this release. Jewel policy remains to support the current stable version and the upcoming IJP version.
* **JEWEL-97** We added _very_ experimental support for native popups in the IDE, based on `JBPopup`. You can enable this feature via the new
  `JewelFlags` API (may take effect only after a recomposition), but we do not recommend doing so
  yet ([#3105](https://github.com/JetBrains/intellij-community/pull/3105))
  * This has no effect in standalone; we'll work on that in the future.
  * This flag means all usages of the Compose `Popup` component, such as tooltips and menus, will render in separate native windows.
  * Enabling this flag _will_ have impacts on several aspects of your application and UI unit tests.
* **JEWEL-464** The standalone build does not have IJP icons inside anymore, you need to bring your own icons. In standalone, you can add a dependency
  on [`com.jetbrains.intellij.platform:icons`](https://mvnrepository.com/artifact/com.jetbrains.intellij.platform/icons)
  instead. ([#3097](https://github.com/JetBrains/intellij-community/pull/3097))
* **JEWEL-504** The "CMP 1.7.1+ blank toolwindow" bug workaround has been removed as the issue does not reproduce in Compose 1.8.1+. Please let us
  know if it still reproduces for you! ([#3083](https://github.com/JetBrains/intellij-community/pull/3083))
* **JEWEL-798** Updated the default `Tooltip` component auto-hide behavior to match Swing (auto-hide after 10 seconds). To restore the previous
  behaviour, please use the `AutoHideBehavior.Never` option in the style. ([#3085](https://github.com/JetBrains/intellij-community/pull/3085))
* **JEWEL-832** Several Markdown APIs that had mistakenly not been annotated as experimental have been marked as
  experimental ([#3077](https://github.com/JetBrains/intellij-community/pull/3077))
  * Several of these experimental Markdown APIs have incompatibly changed in this release; if you use custom Markdown rendering and customise the
    styling or parsing, you may have to manually fix breakages in affected code.
* **JEWEL-837** The `Typography` APIs have changed. The new way to access typography is via `JewelTheme.typography` instead of directly accessing
  the (now deprecated) `Typography` object. The `[...].ui.component.Typography` API is deprecated and should be replaced by `JewelTheme.typography`.
  Automatic replacement is provided. ([#3073](https://github.com/JetBrains/intellij-community/pull/3073))
* **IJPL-158073** We've introduced a new `compose { }` API for IJ bridge users to easily inject Compose UI in a Swing layout. It is an alias for the
  existing `JewelComposePanel`. We also provide `composeWithoutTheme { }`, an alias for
  `JewelComposeNoThemePanel`. ([#3099](https://github.com/JetBrains/intellij-community/pull/3099))

### New features

* **JEWEL-97** Added support to use `JBPopup` API for `Popup`s, `Tooltip`s and `Menu`s. This allows popups to grow larger than, and go outside the
  composable area, if needed ([#3105](https://github.com/JetBrains/intellij-community/pull/3105))
* **JEWEL-525** Added level-based bullet points and ordered items styling, up to the third level. This closely mirrors how Markdown lists are rendered
  in IJ and GitHub. ([#3063](https://github.com/JetBrains/intellij-community/pull/3063))
* **JEWEL-558** Added support for contrast scrollbars in the bridge ([#3019](https://github.com/JetBrains/intellij-community/pull/3019))
* **JEWEL-472** Added an extension to load images in Markdown, using Coil3 ([#2924](https://github.com/JetBrains/intellij-community/pull/2924))
* **JEWEL-766** Added support for navigating tabs in a `TabStrip` with left/right
  arrows ([#3016](https://github.com/JetBrains/intellij-community/pull/3016))
* **JEWEL-776** Added a `ContextMenuItemOption` API to provide icons and shortcut data (a hint and the actual keystroke) to menu
  items ([#3091](https://github.com/JetBrains/intellij-community/pull/3091))
* **JEWEL-788** Added API to customize code language detection in
  `MarkdownProcessor` ([#3054](https://github.com/JetBrains/intellij-community/pull/3054))
* **JEWEL-812** Added an improved clipboard that delegates to the IDE's clipboard in the bridge, instead of to AWT's
  clipboard ([#3050](https://github.com/JetBrains/intellij-community/pull/3050))
* **JEWEL-827** Enabled full keyboard navigation in the tab-strip component ([#3066](https://github.com/JetBrains/intellij-community/pull/3066))
* **JEWEL-845** Added a context menu with two default options when right-clicking `ExternalLink`, like the Swing
  equivalents ([#3107](https://github.com/JetBrains/intellij-community/pull/3107))
* **JEWEL-870** Markdown headings now render inline images
  ([#3113](https://github.com/JetBrains/intellij-community/pull/3113))
* **IJPL-188624** Added a single `intellij.platform.compose.markdown` module to include all Markdown dependencies, including extensions
  ([`bad53dd9`](https://github.com/JetBrains/intellij-community/commit/bad53dd9))

### Bug fixes

* **JEWEL-640** Fixed undecorated `TextField` and `TextArea` to show placeholders (if they have
  any) ([#3111](https://github.com/JetBrains/intellij-community/pull/3111))
* **JEWEL-797** Improved `Tooltip` delay duration when appearing and disappearing to better match the
  IDE ([#3029](https://github.com/JetBrains/intellij-community/pull/3029))
* **JEWEL-803** Fixed a crash in `ThemeColorPalette` with IJ themes that have no palette
  defined ([#3015](https://github.com/JetBrains/intellij-community/pull/3015))
* **JEWEL-809** Fixed fullscreen mode for decorated windows on macOS ([#3034](https://github.com/JetBrains/intellij-community/pull/3034))
* **JEWEL-817** Fixed `iconClass` parameter defaults for `*IconActionButton` to use
  `iconKey.iconClass` ([#3046](https://github.com/JetBrains/intellij-community/pull/3046))
* **JEWEL-818** Fixed crashes with malformed third-party themes (e.g., Material) that declare invalid values, by hardening the bridge LaF reading
  logic ([#3072](https://github.com/JetBrains/intellij-community/pull/3072))
* **JEWEL-819** Fixed crash in Markdown when editing while using
  `MarkdownMode.EditorPreview` ([#3051](https://github.com/JetBrains/intellij-community/pull/3051))
* **JEWEL-821** Fixed Jewel Maven publications to include all transitive
  dependencies ([#3056](https://github.com/JetBrains/intellij-community/pull/3056))
* **JEWEL-827** Fixed horizontal scroll issues in the `TabStrip` component ([#3066](https://github.com/JetBrains/intellij-community/pull/3066))
* **JEWEL-829** Fixed bridge theme not working correctly after JEWEL-558 ([#3062](https://github.com/JetBrains/intellij-community/pull/3062))
* **JEWEL-830** Fixed editor `TextStyle` line height being too short in bridge ([#3064](https://github.com/JetBrains/intellij-community/pull/3064))
* **JEWEL-836** Fixed `SegmentedControlButton` in bridge to align with specs and
  Swing ([#3103](https://github.com/JetBrains/intellij-community/pull/3103))
* **JEWEL-837** Fixed default text styles height in standalone ([#3073](https://github.com/JetBrains/intellij-community/pull/3073))
* **JEWEL-840** Fixed styling not always updating in bridge (e.g., when the editor font
  changes) ([#3078](https://github.com/JetBrains/intellij-community/pull/3078))
* **JEWEL-843** Improved disabled appearance for icons; now it looks exactly like the IntelliJ
  counterpart ([#3094](https://github.com/JetBrains/intellij-community/pull/3094))
* **JEWEL-852** Fixed crash with keyboard navigation on `ComboBox`es ([#3106](https://github.com/JetBrains/intellij-community/pull/3106))
* **JEWEL-868** Fixed parameter value leak in `Modifier.onHover` and
  `Modifier.onMove` ([#3116](https://github.com/JetBrains/intellij-community/pull/3116))
* **JEWEL-874** Fixed `reverseLayout` behaviour for non-lazy `ScrollableContainer`
  variants ([#3118](https://github.com/JetBrains/intellij-community/pull/3118))
* **IJPL-175720** Fixed Markdown scrolling sync to handle multiple identical blocks
  correctly ([#2990](https://github.com/JetBrains/intellij-community/pull/2990))

### Deprecated API

* **JEWEL-776** `MenuManager` is now deprecated. You should use `MenuController` or `BaseMenuController`. This new interface now handles shortcut key
  presses ([#3091](https://github.com/JetBrains/intellij-community/pull/3091))
* **JEWEL-798** The `Tooltip` composable with an `AutoHideBehavior` argument was deprecated; please use the version without it, and set the behavior
  in the
  style parameter instead ([#3085](https://github.com/JetBrains/intellij-community/pull/3085))
* **JEWEL-837** `org.jetbrains.jewel.ui.component.Typography` and related API have been deprecated, please migrate usages to
  `org.jetbrains.jewel.ui.Typography` and `JewelTheme.typography` ([#3073](https://github.com/JetBrains/intellij-community/pull/3073))
* **JEWEL-843** `ColorFilter.Companion.disabled()` was deprecated. Avoid using this function and use the `disabledAppearance()` modifier instead to
  make something look disabled ([#3094](https://github.com/JetBrains/intellij-community/pull/3094))

## v0.28 (2025-05-16)

| Supported IJP versions             | Compose Multiplatform version | Standalone Version                                                     |
|------------------------------------|-------------------------------|------------------------------------------------------------------------|
| 2025.2 EAP1+, 2025.1.1+, 2024.3.6+ | 1.8.0-alpha04                 | 0.28.0-243.27100, 0.28.0-251.26137, 0.28.0-252.12274, 0.28.0-252.15920 |

> [!IMPORTANT]
> Jewel 0.28 is the first Jewel version to be published since the migration into the IJP codebase.
> Users of the library are expected to use the **bundled dependencies** when running in the IJP, and the
> Maven artefacts for running in non-IJP scenarios (standalone).
>
> A sample setup using the IJP Gradle plugin is available [here](https://github.com/rock3r/jewel-ijp-template).
> If you need to support IJP 243.5 or lower, you'll need to use the bridge Maven artefacts. An example is available
> in that repository's [`243-and-251-compat`](https://github.com/rock3r/jewel-ijp-template/tree/243-and-251-compat) branch.

### New versioning scheme and Maven coordinates

Starting from Jewel 0.28, artefacts are published to Maven Central. It is no longer necessary to add a custom repository to your project to access
Jewel artefacts. You can remove the `https://packages.jetbrains.team/maven/p/kpm/public` repository from your builds.

Artefact IDs are also changing, removing the `-[ijpVersion]` suffixes. Now, the target IJP version is included in the version number. The new version
format is: `[jewelVersion]-[ijpBuild]`. The `jewelVersion` tells you that a certain set of features and APIs are available, and the `ijpBuild` tells
you which IJP build this was derived from. For example, `0.28-243.15667` means that the artifact contains the Jewel `0.28` features and APIs, and was
built from the IJP `243.15567` build. From the `ijpBuild` you can derive two pieces of information; the first is that this artefact is targeting IJP
243, and the second is that it is guaranteed to work for 243 builds with ID >= 15567.

As mentioned in the Jewel readme, if you're building a purely non-IJP app with Jewel, it's always recommended to use the version with the highest
`jewelVersion` and `ijpBuild`s, as to get the latest version of Jewel with all the features supported in standalone mode. If, however, you are using
the standalone artefacts in conjunction with bridge artefacts, you must always use the same version of the standalone and bridge artefacts to avoid
incompatibilities. An example use case is using standalone artefacts in UI unit tests to avoid having to spin up the entire IJ platform, which can
cause flakiness and obscure issues in UI tests.

> [!NOTE]
> For standalone projects, until [JEWEL-821] is resolved, you'll need to add a custom repository to your build, in order to let Gradle find the
> custom-built `skiko-awt-runtime-all` dependency:
>
> ```kotlin
> maven("https://cache-redirector.jetbrains.com/intellij-dependencies")
> ```
>
> You will also need to add the required transitive dependencies that have erroneously marked as _runtime_ in the POMs. For example, for
`int-ui-standalone`, you need to add:
>
> ```toml
> jewel-ui = { module = "org.jetbrains.jewel:jewel-ui", version.ref = "jewel" }
> jewel-foundation = { module = "org.jetbrains.jewel:jewel-foundation", version.ref = "jewel" }
> kotlin-stdlib = { module = "org.jetbrains.kotlin:kotlin-stdlib", version.ref = "kotlin" }
> skiko-awt = { module = "org.jetbrains.skiko:skiko-awt", version = "0.9.2" }
> ```

### Binary and source compatibility

Artefacts with the same `jewelVersion` number are generally binary and source compatible with each other across IJP versions, with the exception of
deprecated and scheduled-for-removal APIs, which can be removed in newer versions.

Jewel APIs marked as experimental can change at any time and no guarantees are made on their binary and source compatibility. We'll try to minimise
these changes as much as possible, but by using these APIs you acknowledge there might be disruptions. APIs marked as internal must never be used by
clients and are subject to change at any point without notice, and no compatibility guarantees of any kind are made about them.

### New Features & Bug Fixes

**Dependency Updates:** Key dependencies have been updated, including Compose to 1.8.0-alpha04 and Gradle to
8.13. ([#2927](https://github.com/JetBrains/intellij-community/pull/2927), [#2992](https://github.com/JetBrains/intellij-community/pull/2992))

**New Features & Improvements:**

* **UI Components:**
  * `ListComboBox` component family expanded with `EditableComboBox` and generic variants. Includes fixes for selection clearing and popup closing
    behavior. ([#2965](https://github.com/JetBrains/intellij-community/pull/2965), [#2952](https://github.com/JetBrains/intellij-community/pull/2952))
  * Added new Banner components (Default and Inline) with info, success, warning, and error
    variants. ([#3012](https://github.com/JetBrains/intellij-community/pull/3012), [#711](https://github.com/JetBrains/jewel/pull/711), [#2906](https://github.com/JetBrains/intellij-community/pull/2906))
  * Added slot APIs to `GroupHeader`. ([#719](https://github.com/JetBrains/jewel/pull/719))
  * Added `SplitButton` component. ([#2909](https://github.com/JetBrains/intellij-community/pull/2909))
* **Markdown:**
  * Added support for strikethrough, tables (GFM), synchronized scrolling, and modifiers for block
    renderers. ([#2915](https://github.com/JetBrains/intellij-community/pull/2915), [#2913](https://github.com/JetBrains/intellij-community/pull/2913), [#2908](https://github.com/JetBrains/intellij-community/pull/2908), [#2993](https://github.com/JetBrains/intellij-community/pull/2993))
  * Fixed issues with nested inlines and table block
    inheritance. ([#2994](https://github.com/JetBrains/intellij-community/pull/2994), [#2941](https://github.com/JetBrains/intellij-community/pull/2941))
* **Accessibility:** Improved accessibility, including iterations on Tree a11y and investigation into
  limitations. ([#2928](https://github.com/JetBrains/intellij-community/pull/2928), [#2976](https://github.com/JetBrains/intellij-community/pull/2976),
  JEWEL-756)
* **Misc:**
  * Massive KDOC improvements across public APIs. ([#2935](https://github.com/JetBrains/intellij-community/pull/2935))
  * Tuned logging configuration. ([#704](https://github.com/JetBrains/jewel/pull/704))

**Notable Bug Fixes:**

* Fixed indeterminate state not working in Checkboxes. ([#705](https://github.com/JetBrains/jewel/pull/705))
* Fixed excessive recompositions in
  `SelectableLazyColumn`. ([#2905](https://github.com/JetBrains/intellij-community/pull/2905), [#723](https://github.com/JetBrains/jewel/pull/723))
* Fixed disabled state colors for dropdown menu
  items. ([#2904](https://github.com/JetBrains/intellij-community/pull/2904), [#717](https://github.com/JetBrains/jewel/pull/717))
* Fixed `DecoratedWindow` behavior on Windows. ([#2920](https://github.com/JetBrains/intellij-community/pull/2920))
* Fixed modifier handling in `Link`. ([#2942](https://github.com/JetBrains/intellij-community/pull/2942))
* Fixed incorrect index assignment in `toggleKeySelection`. ([#2900](https://github.com/JetBrains/intellij-community/pull/2900))
* Fixed wrong registry key for `TooltipMetrics` delay. ([#3011](https://github.com/JetBrains/intellij-community/pull/3011))
* Fixed git hooks on non-Windows OSes. ([#2943](https://github.com/JetBrains/intellij-community/pull/2943))
* Fixed log paths in run configurations. ([#2996](https://github.com/JetBrains/intellij-community/pull/2996))

### Breaking Changes

* Removed deprecated and scheduled for removal APIs. ([#2998](https://github.com/JetBrains/intellij-community/pull/2998))
* Renamed the `extension` module and package to `extensions`. Renamed `Alert` class to
  `GitHubAlert`. ([#2995](https://github.com/JetBrains/intellij-community/pull/2995))
* Reallocated styles in appropriate files (may require import updates). ([#2910](https://github.com/JetBrains/intellij-community/pull/2910))
* Rewritten and cleaned up `ListComboBox` internals (behavior should be consistent, but internal structure
  changed). ([#2912](https://github.com/JetBrains/intellij-community/pull/2912), [#715](https://github.com/JetBrains/jewel/pull/715))

### Deprecated API

* Deprecated `Dropdown` component; use `ListComboBox` instead. ([#2911](https://github.com/JetBrains/intellij-community/pull/2911))
* Moved the `thenIf` modifier function from `ui` to `foundation` module. ([#2923](https://github.com/JetBrains/intellij-community/pull/2923))
* Introduced new stateless `ListComboBox` variants; older stateful ones may be deprecated
  later. ([#2955](https://github.com/JetBrains/intellij-community/pull/2955))
* Removed context receivers from `KeyActions`. ([#3014](https://github.com/JetBrains/intellij-community/pull/3014))

## Earlier versions (0.27 and lower)

Please refer to the [releases page](https://github.com/JetBrains/jewel/releases) on the (archived) Jewel repository.

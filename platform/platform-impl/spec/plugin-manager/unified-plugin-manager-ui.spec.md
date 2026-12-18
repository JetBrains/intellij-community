---
name: Unified Plugin Manager UI
description: Stable behavior for the unified Plugins page, its sources, and its navigation.
targets:
  - ../../src/com/intellij/ide/plugins/PluginCategoryPromotionProvider.kt
  - ../../src/com/intellij/ide/plugins/PluginManagerConfigurable.kt
  - ../../src/com/intellij/ide/plugins/PluginManagerConfigurableTreeRenderer.java
  - ../../src/com/intellij/ide/plugins/UnifiedPluginsPageFeature.kt
  - ../../src/com/intellij/ide/plugins/UnifiedPluginsPageSession.kt
  - ../../src/com/intellij/ide/plugins/marketplace/statistics/UnifiedPluginSearchStatistics.kt
  - ../../src/com/intellij/ide/plugins/marketplace/statistics/collectors/PluginManagerFUSCollector.kt
  - ../../src/com/intellij/ide/plugins/marketplace/statistics/collectors/PluginManagerMPCollector.kt
  - ../../src/com/intellij/ide/plugins/marketplace/statistics/enums/UnifiedPluginSearchFilterKind.kt
  - ../../src/com/intellij/ide/plugins/newui/ListPluginComponent.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginDetailsPageComponent.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginImagesComponent.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginUpdateModeButton.kt
  - ../../src/com/intellij/ide/plugins/newui/SearchQueryParser.kt
  - ../../src/com/intellij/ide/plugins/newui/SearchWords.kt
  - ../../src/com/intellij/ide/plugins/unified/LegacyPluginDetailsPresenter.kt
  - ../../src/com/intellij/ide/plugins/unified/PluginRowReconciler.kt
  - ../../src/com/intellij/ide/plugins/unified/PluginRowView.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginInstallHistory.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginInternalSourceCoordinator.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginInventory.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginLocalDataProvider.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinator.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProvider.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinator.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginRepositoryCache.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinator.kt
  - ../../src/com/intellij/ide/plugins/unified/LegacyPluginRowFactory.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginFocusBorder.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginRowEventHandler.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageController.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageActions.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinator.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageState.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageStatistics.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageView.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsQuery.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActions.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsSearchToolbar.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginManagerConfigurableRoutingTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginManagerConfigurableTreeRendererTest.kt
  - ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageFeatureTest.kt
  - ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt
  - ../../testSrc/com/intellij/ide/plugins/marketplace/statistics/UnifiedPluginSearchStatisticsTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginDetailsPageComponentTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginImagesComponentTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginRowRenderKeyTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginUnknownUpdateSourceWarningTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginUpdateModeButtonTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInternalSourceCoordinatorTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInventoryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginGetsUpdatesFilterTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalDataProviderTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinatorTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProviderTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinatorTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositoryCacheTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinatorTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRowEventHandlerTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageStateTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsQueryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActionsTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchToolbarTest.kt
---

# Unified Plugin Manager UI

Status: Active

## Purpose

The unified Plugins page presents installed and available plugins from several sources in one searchable page.

This specification defines stable page behavior. [Plugin Operations](./plugin-operations.spec.md) defines changes to installed plugins.

[Plugin Loading Problems](./plugin-loading-problems.spec.md) defines loading explanations and offered recovery actions.

## Scope

This specification covers the page structure, section model, search, source loading, and product extensions.

### Goals

- Give each plugin source an independent section and loading state.
- Keep search results consistent with the latest query.
- Define stable section membership and product extension behavior.

### Non-goals

- This specification does not define incidental insets, exact spacing, or Swing implementation classes.
- This specification does not define the rollout mechanism.
- This specification does not assign classes to architecture layers.
- This specification does not define loading problem classification or notification reporting.

## Page Structure

- The Plugins page must use one search field for all sources.
- The page must show source sections on the left and details for an explicit selection on the right.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `session renders the unified shell and supports compatibility search`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `compatible multi selection renders every row and details occurrence`
  )

- The default list width must be half of the available width, up to 350 scaled pixels.
- Pane minimum widths must take priority when the page is too narrow for the default split.
- The default split must follow page resizing until the user moves the divider.
- The page must save the user's split proportion and restore it when the page reopens.
- The details pane must have a minimum width of 220 scaled pixels.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `default split caps the list at 350 scaled pixels`;
    `nested layout does not save the default split`;
    `user split proportion persists across views and resizes`
  )

- With the standalone dialog switch enabled, the toolbar, File menu, action search, and local welcome buttons must open the unified Plugins page without the Settings tree.
- The Settings tree must keep Plugins.
- The standalone entry-point dialog must prefer a content width of 900 scaled pixels and use its own saved window size.
- The standalone entry-point dialog must show Apply so users can save plugin changes without closing it.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageFeatureTest.kt (
    `standalone dialog is available when its switch is enabled`;
    `standalone dialog switch restores the Settings route`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginManagerConfigurableRoutingTest.kt (
    `standalone entry point prefers a wider unified page`;
    `entry point opens a standalone dialog with Apply and its own size key`;
    `welcome entry point keeps the Settings route when the switch is off`
  )

Untested: Product welcome buttons on a remote backend keep the Settings route because the standalone dialog does not forward to the frontend.

- Visible sections must show Installed, Bundled, Suggested or Marketplace, Internal, and custom repositories in that order.
- On the standalone unified IDE, show Bundles after Bundled and before Suggested or Marketplace when bundles are available.
- A ready section with no items must not leave a placeholder.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `sections use semantic order and preserve custom repository order`;
    `default ready sections are hidden`
  )

- The page must show custom repository results and loading states when the query is empty.
- A custom repository or repository catalog failure must remain visible without a query.
- An active Repository filter must keep each selected repository visible after a successful empty result.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `session shows repository rows with and without a query`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `custom repository shows loading and failure without a query`;
    `repository filter keeps its empty selected repository visible`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `repository catalog failure remains visible without a query`
  )

## Section Membership

- Installed must contain plugins that have no bundled origin on any available side.
- Bundled must contain plugins that have a bundled origin on at least one available side.
- A staged descriptor must replace runtime presentation without losing the bundled origin.
- The inventory must keep a plugin apart when any side marks it as an implementation detail.
- Installed and Bundled must show an implementation-detail plugin only when `/built-in` is the effective installed filter.
- `/built-in` must show only implementation-detail plugins, in the section that matches their bundled origin.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInventoryTest.kt (
    `custom plugin stays in installed section with its side facts`;
    `staged descriptor supersedes runtime presentation and keeps bundled origin`;
    `implementation detail plugin is kept apart when either side marks it hidden`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalDataProviderTest.kt (
    `implementation detail plugins get items by their section`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `built-in filter shows only implementation detail plugins`
  )

- The user must be able to enable and disable an implementation-detail plugin that `/built-in` shows.
- Apply must disable an implementation-detail plugin that the user disables directly.
- Apply must keep an implementation-detail plugin enabled when only a dependency change disables it.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/ImplementationDetailPluginEnablementTest.kt (
    `implementation detail plugin allows disable`;
    `apply disables implementation detail plugin that the user disables`;
    `apply keeps implementation detail plugin that a dependency change disables`;
    `enable of implementation detail plugin cancels its direct disable`
  )

- Several physical entries with one plugin ID must produce one inventory item.
- That item must use local presentation and retain the bundled origin from every available side.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInventoryTest.kt (
    `same id on both sides prefers local presentation and retains remote bundled origin`
  )

- When the page shows local sections, remote sections must exclude bundled plugins and plugins installed before this page session.
- This exclusion must use the complete local inventory before the page applies query filters.
- When a source filter hides local sections, the active remote sections can show these plugin IDs.
- A plugin installed during this page session must remain in matching Marketplace, Suggested, and custom repository results through Apply.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `local plugins are excluded from Marketplace and repository sections`;
    `Suggested limits results after excluding local plugins`;
    `repository filter shows local plugins when local sections are hidden`;
    `Marketplace selection stays on a scheduled install`;
    `source rows keep an install through Apply`
  )

- Suggested must show project suggestions, then Staff Picks, then results from an empty Marketplace query.
- Suggested must show at most 20 plugins after it applies the local exclusion.
- Suggested must keep one result per plugin ID and prefer the result from the first group that contains it.
- Suggested must publish each group as soon as that group and all preceding groups finish loading.
- Suggested must keep successful results when one suggestion source fails.
- Suggested must not report custom repository errors as Suggested errors.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProviderTest.kt (
    `merged suggestions keep source priority and partial errors`;
    `project suggestions publish first even when Staff Picks load first`;
    `merged suggestions load Staff Picks when project suggestions are empty`;
    `merged suggestions isolate a failed source`;
    `merged suggestions omit only custom repository errors`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinatorTest.kt (
    `Suggested shows project suggestions Staff Picks and Marketplace results in order`
  )

- Marketplace must keep one stable occurrence for each plugin ID.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProviderTest.kt (
    `normalization keeps one stable occurrence per plugin id`
  )

- An internal group must use the title and plugins that the product provides.
- The page must omit Internal when the product provides no internal group.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInternalSourceCoordinatorTest.kt (
    `internal group is enriched and published with its custom title`;
    `missing internal group does not publish a section or enrich data`
  )

## Search and Navigation

- Settings search must find the Plugins page by an installed plugin's name or description.
- Action search must omit the Plugins page options for plugin names and descriptions.
  [@test] ../../testSrc/com/intellij/ide/ui/search/PluginSearchableOptionContributorTest.kt (
    `Settings search finds Plugins by installed plugin name and description`
  )

- An empty query must make local, Suggested, Internal, and custom repository sources eligible.
- A general nonempty query must replace Suggested with Marketplace.
- An Installed navigation request must search local plugins without starting other source searches.
- A Marketplace navigation request must keep local sections unfiltered and search Marketplace.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `query scope changes source intent without changing visible query`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginManagerConfigurableRoutingTest.kt (
    `unified Installed navigation applies immediately`;
    `deprecated tab methods navigate the unified page`
  )

- An initial Marketplace navigation must start its search without loading Suggested.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `initial Marketplace navigation skips Suggested loading`
  )

- An installed filter or update-source constraint must exclude Marketplace, Internal, and custom repository results.
- A repository filter must show only the selected custom repositories.
- Text, Vendor, Category, and Tag constraints must apply to each eligible source under that source's rules.
- Enabled and Disabled filters must use the applied plugin state. Pending session changes and errors must not change their results.
- A query with installed-status and Repository constraints must leave every filtered source ready and empty.
- Suggested, Staff Picks, and Internal commands must route only to their applicable sources.
- The last installed filter in a query must take effect.
- Search controls must preserve unrelated manual query terms.
- Relevance must be the default sort when the query has no supported sort command.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsQueryTest.kt
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `category filter applies to each locally projected source`;
    `installed state filters use applied state across session changes`;
    `repository filter targets one cached section and keeps local sections unfiltered`;
    `installed and repository constraints leave every filtered source ready and empty`
  )

- `/getsUpdates` must select only Installed and Bundled plugins that allow updates.
- A bundled plugin must permit bundled updates to match `/getsUpdates`.
- Ignore Updates must exclude a plugin from `/getsUpdates`. Manual Update and Auto-Update must permit it.
- Disabled plugins and plugins without an available update must remain eligible for `/getsUpdates`.
- `/getsUpdates` must combine with other filters and remain in the query when search controls change.
- The Filter menu must omit `/getsUpdates`.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginGetsUpdatesFilterTest.kt (
    `installed parser recognizes getsUpdates without a text query`;
    `getsUpdates includes only local plugins that allow updates`;
    `getsUpdates combines with the unknown source without changing the source filter`;
    `getsUpdates uses the current update exclusions`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsQueryTest.kt (
    `getsUpdates routes only to local sections and combines with the installed filter`;
    `search controls preserve getsUpdates`
  )

- The action in the notification for a missing update source must open Installed.
- Its query must put the filter for an unknown update source first and `/getsUpdates` second.

Untested: No focused test verifies the notification action's Installed navigation and query filter order.

- The filter control must offer Tag, Vendor, Category, Repository, and installed-status filters.
- Vendor must appear beside Tag, before the Installed separator.
- Repository choices must appear only when repository values exist.
- Tag, Vendor, Category, and Repository filters must allow multiple selections.
- Installed-status filters must allow one optional selection.
- Installed-status choices must include Update available, Enabled, Disabled, Invalid, Updated bundled, and Built-in.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActionsTest.kt (
    `filter actions reflect snapshot and emit semantic intents`;
    `repository filter is hidden without repository values`;
    `installed actions share an optional radio selection`
  )

- Update available must include only plugins enabled in the current settings session.
- Enabling or disabling a plugin must update this filter before Apply or restart.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `update filter follows session enablement with cached disabled updates`
  )

- Update available must exclude a plugin while its update source change is pending.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `pending source changes suppress row details and Update All availability`
  )

- An empty search field must show `Search all plugins` and the Filter control.
- The Filter control must show a selected state while a represented filter is active.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `search renders placeholder and ordered focusable controls`
  )

- An active filter value must remain available when the current source facts do not contain it.
- Tag choices must put all Marketplace tags first and retain their Marketplace order.
- Marketplace tag choices must contain all Marketplace tags.
- The highest plugin count must come first, with tag name as the tie-breaker.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `filter options combine unfiltered source metadata and selected absent values`;
    `filter options put all Marketplace tags before other tags`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProviderTest.kt (
    `Marketplace tags keep all values in count order`;
    `Marketplace tags use name order for equal counts`
  )

- Vendor choices must contain all Marketplace vendors and retain vendors from other available sources.
- Installed and Bundled vendors must come first. Each vendor group must use name order without case sensitivity.
- Local and selected vendor choices must remain available while the Marketplace catalog loads or fails.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `vendor options put local vendors before all Marketplace vendors`;
    `local vendor options remain available without a Marketplace catalog`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActionsTest.kt (
    `local vendor actions remain enabled while the catalog loads`
  )

- The Filter popup must stay responsive with thousands of vendor choices.
- The time to open Filter must not grow with the number of vendor choices.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActionsTest.kt (
    `large vendor catalogs update without EDT access`;
    `opening Filter does not read choices from closed submenus`
  )

- An empty facet submenu must keep a visible, disabled loading or empty-list placeholder.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActionsTest.kt (
    `empty facet submenus keep visible disabled placeholders`
  )

- A selected vendor with spaces and a hyphen must remain one Marketplace organization constraint, without a text constraint.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProviderTest.kt (
    `Marketplace preserves a selected vendor with spaces and a hyphen`
  )

- A long Repository choice must expose its full value in its accessible description and popup tooltip.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActionsTest.kt (
    `long repository action exposes full value as description and popup tooltip`
  )

- Marketplace must translate Category filters to tag constraints without changing the text query.
- Equal Category and Tag filters must produce one Marketplace tag constraint.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProviderTest.kt (
    `Marketplace maps category filters to tags without changing text search`;
    `Marketplace does not duplicate equal category and tag filters`
  )

- The sort control must offer Relevance, Downloads, Rating, Name, and Updated as one required selection.
- The sort control must appear only when the current route contains a sortable source.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsSearchActionsTest.kt (
    `sort actions use radio group order and emit one selection`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `search renders placeholder and ordered focusable controls`
  )

- Earlier rows may remain visible while filtering runs. They must not set the new query's order or automatic selection.
- The first projected result for a query revision must set the plugin order in each section.
- Relevance must initially place local plugins with errors before healthy plugins.
- Without text terms, Installed relevance must place enabled plugins before disabled plugins within each error group.
- Without text terms, Bundled relevance must place enabled plugins before disabled plugins within each category and error group.
- Text search in Installed, Bundled, Internal, and custom repositories must match a case-insensitive substring in the plugin name, description, or ID.
- Relevance must score name matches highest, followed by description matches and plugin ID matches.
- Within each match type, relevance must favor the match that covers a larger fraction of the field.
- With text terms, relevance must use match scores before enabled state within each error group.
- Enabled plugins must win a match score tie.
- Later results in the same query revision must retain the relative order of plugins that remain in a section.
- In the default Installed list, new install groups must appear first, in reverse order of scheduling.
- This order must survive closing and reopening the Plugins page during the same IDE run.
- An IDE restart must clear this order. A reopened page must show only the plugins in its inventory from earlier installs.
- In that list, new dependencies must follow their main plugin if it is present. An existing main plugin must keep its relative position.
- Installed must expand when a matching scheduled install is outside the preview.
- A manual collapse must take precedence during the active installs.
- Other new plugins must append. A plugin that leaves and returns must resume its retained position.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `Marketplace selection stays on a scheduled install`;
    `scheduled installs and dependencies show progress in Installed`;
    `recent installs keep their order when the page reopens`
  )
- In Suggested, these rules apply separately to project suggestions, Staff Picks, and Marketplace results.
- In expanded Bundled, a new plugin must append in its category. A new category must append after existing categories.
- The first collapsed and expanded Bundled results may set separate orders to keep categories together.
- An explicit sort must override both local priorities and control Marketplace ordering. Custom repositories must retain their source order.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `new query ignores previous repository order until projection finishes`;
    `repeating a repository query restores its relevance order`;
    `local relevance prioritizes errors and enabled plugins while explicit sorts override priorities`;
    `text search ranks match scores before enabled state`;
    `installed relevance ranks name, description, and plugin ID matches`;
    `sort controls primary Marketplace without suppressing cached filtering`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `query revision keeps local row order across repeated refreshes`;
    `new plugins append, returning plugins resume, and a new query resets order`;
    `Suggested keeps the order within each group on refresh`;
    `expanded Bundled appends new plugins inside their category`
  )

- Search history must persist across page views.
- The standard history actions must update the query through the normal search path.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `search history popup is enabled and history persists across views`;
    `search history shortcuts navigate queries through the normal callback`
  )

- The Plugins search field must be the preferred focus component.
- A Spotlight search must update the query without moving Settings focus.
- A direct Settings search request must move focus to the Plugins search field.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `session renders the unified shell and supports compatibility search`;
    `Spotlight search applies its query without requesting focus`
  )

- The search field must preserve the header background around its rounded outline when focus changes.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `search focus repaint preserves header background around field`
  )

- The latest page input, Settings search action, or navigation request must win over an older deferred request.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `stale Settings clear does not replace Marketplace navigation`;
    `explicit empty Settings request clears Marketplace navigation`;
    `page input invalidates a pending Settings action`;
    `only the latest pending Settings action applies`
  )

- Enter in the Plugins search field must consume the event and keep Settings open.

Untested: Community tests verify the Enter handler, but they do not verify the Settings dialog result.

## Search Reporting

- Each nonempty query must emit one unified search event after all eligible sources settle.
- Filter selection, filter removal, and sort changes must use the same reporting path as typed queries.
- An unchanged query must not emit another search event or advance the search index.
- A newer query must replace an older pending search before its sources settle.
- A pending query projection must not count as settled.
- The event must report the query shape, filter kinds, source kinds, effective sort, and each section result count.
- The event must distinguish `/outdated`, `/enabled`, `/disabled`, `/invalid`, and `/updatedBundled`.
- Only the effective installed-state command must count.
- The event must distinguish `/bundled`, `/userInstalled`, `/downloaded`, and `/getsUpdates`.
- Repeated filters must count once.
- Attribute kinds must include `UPDATE_SOURCE` without its value.
- Source modes and sort must use their existing fields, not filter kinds.
- The event must not report filter values or repository identities.
- A session start event must identify the unified page.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `session reports each non-empty search after all sources settle`;
    `session reports filter selection removal and sort changes`;
    `session reports each installed menu filter with and without text`;
    `session reports only the latest menu query after pending sources settle`;
    `session started identifies the unified page`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/marketplace/statistics/UnifiedPluginSearchStatisticsTest.kt (
    `MP collector inherits the unified schema`;
    `unified schemas validate precise filter kinds`;
    `unified search reports bounded controls sources and section counts`;
    `filter kinds distinguish commands with and without text`;
    `filter kinds include attribute families without values`;
    `filter kinds keep only effective installed state and deduplicate commands`;
    `source modes and sort do not add filter kinds`
  )

- Clearing a nonempty query must emit one search-reset event.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `clearing a non-empty query records one search reset`
  )

- A plugin card event must report its position in the complete section result, not only the rendered rows.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `row group keeps the full section order`
  )

## Source Loading

- Each source must load independently from other sources.
- A completed source must update its section without waiting for other sources.
- A result from an obsolete query or source revision must not replace a current result.
- Local filtering must inspect all source items, including items beyond the display limit.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinatorTest.kt
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinatorTest.kt
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinatorTest.kt (
    `catalog refresh removes a repository and rejects its late completion`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `search includes plugins beyond the section display limit`
  )

- A hidden page must defer source rendering.
- When the page becomes visible, it must render the latest source state.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `page replays source state when it first becomes visible`
  )

## Page Interaction

- A loading section must show a loading state instead of a result count.
- A collapsed section must limit visible items and offer an expansion action when more items exist.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt

- A collapsed section header must show “Show more” on hover or keyboard focus.
- The header must use the space for its title and count while “Show more” is hidden.
- An expanded section header must show “Show less” when the section can collapse.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `section header reveals Show more on hover and keyboard focus`
  )

- A collapsed section with hidden plugins must offer an expansion row after the preview.
- The expansion row must show the hidden count when the count is known and within the display limit.
- A collapsed preview must use “Show more” when the count is unavailable or exceeds the display limit.
- An expanded section that can collapse must offer “Show less” after its plugins, except for Suggested.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `section footer expands and collapses a plugin preview`;
    `loading icon replaces count while retaining items`;
    `large section count shows the display limit`
  )

- Manual expansion must keep selected plugins and their details.
- Manual collapse must keep selected plugins that remain visible and remove selections it hides.
- Plugin details must follow the retained selection.
- A section must keep its expansion state if it temporarily leaves the page during the same session.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `manual expansion keeps the selected plugin`;
    `manual collapse removes hidden selections and keeps visible selections`;
    `Bundled collapse uses the collapsed row order for selection`;
    `expansion persists while a section is absent`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `section expansion keeps details for retained selection`
  )

- With the default density, a collapsed section must show at most three plugins.
- An expanded section must show at most 1,000 plugins without truncating its source inventory.
- A larger result count must appear as `1000+`.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `collapsed section projects three items and loading replaces count`;
    `large sections cap display without truncating inventory`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `large section count shows the display limit`
  )

- Suggested and Marketplace must start expanded.
- A manual collapse of either section must remain effective during later source updates.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `Suggested and Marketplace start expanded and preserve manual collapses`
  )

- A query that targets only local sections must expand Installed and Bundled.
- A Repository filter must expand each selected custom repository section.
- Automatic expansion must preserve the selection.
- A manual collapse must remain effective while text, facets, or sorting change in the same automatic expansion context.
- A navigation scope change must preserve that collapse while an explicit local filter stays active.
- A changed local filter or update source must start a new automatic expansion context.
- A newly selected repository must expand. An unchanged selected repository must retain its manual collapse.
- When an automatic expansion context ends, each section must restore its session expansion state.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `installed filter expands local sections without changing the Installing section`;
    `local automatic collapse follows its semantic filter context`;
    `Installed navigation scope does not restart an explicit local filter context`;
    `update source value starts a new local automatic expansion context`;
    `repository filters expand new sections and retain collapses for selected repositories`
  )

- Search controls and section expansion actions must be keyboard reachable and have accessible names.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `search renders placeholder and ordered focusable controls`;
    `expandable section header supports mouse keyboard hover and focus`
  )

- Up and Down must navigate plugin rows, expandable section headers, Bundled category headers, and visible expansion rows in display order.
- Up and Down on a focused enablement switch must change the row selection without toggling the switch.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `Tab order uses one plugin row and arrows reach the headers`;
    `arrow order includes both footer actions and expansion keeps the preview focus`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `Space dispatches the row action and switch arrows navigate rows`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `Select All renders plugins from expanded related sections`
  )

- Up and Down must visit the Marketplace link after the Suggested rows when the link is visible.
- Moving to the link with an arrow key must clear the plugin selection.
- Down from the search field must focus the selected plugin or the first item in the arrow order.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `arrows move between Suggested rows the Marketplace link and the next section`
  )

- Typing a printable character in the plugin list must focus the search field and append the character to the query.
- Space, Enter, and shortcuts with Ctrl or Meta must stay with the focused control.
- Text fields in the list must receive their own input.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `typing in the list appends to the search while the page is attached`
  )

- The settings gear must be a Tab stop.
- Tab must visit one plugin row before it leaves the list for details.
- The last selected row must be the list's row stop. Without a selection, the first rendered row must be that stop.
- Tab must skip section headers, category headers, expansion rows, row controls, and the Marketplace link.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `Tab order uses one plugin row and arrows reach the headers`;
    `Marketplace link follows Suggested rows in arrow order and stays outside Tab order`
  )

- Right on a section header must expand it. Left must collapse it.
- Enter and Space must activate the focused section header or expansion row.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `Right expands a section header and Left collapses it`;
    `expandable section header supports mouse keyboard hover and focus`
  )

- Expanding from the footer with the keyboard must move focus to the last preview plugin if it is available.
- Collapsing from the footer with the keyboard must move focus to the section header.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `arrow order includes both footer actions and expansion keeps the preview focus`
  )

- A focused plugin row outside the selection must show a keyboard focus outline.
- Section headers and Bundled category headers must use the hover highlight for keyboard focus.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `unified rows use stable island selection geometry`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `expandable section header supports mouse keyboard hover and focus`
  )

- A plugin enablement toggle must retain its component and focus during a compatible row refresh.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `unified rows use toggle for plugin enablement`
  )
- An enablement change must update local rows and refresh derived row data without reloading local inventory.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinatorTest.kt (
    `enablement change updates rows without reloading inventory`;
    `enablement change survives an in-flight refresh`
  )

- A primary mouse press on row content must apply row selection before release.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `primary mouse press selects the plugin before release`
  )

- Activating row content must select the plugin without invoking its primary action.
- Enter on a focused row must invoke its primary action without changing the selection.
- Space on a focused, eligible installed plugin row must invoke its enablement action when no update or restart is available.
- Space must use the current selection when it contains the focused plugin. Otherwise, it must use only the focused plugin
  without changing the selection.
- Row action controls must run their action without activating the row.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `Enter invokes the primary action without selecting the plugin`;
    `Space dispatches the row action and switch arrows navigate rows`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRowEventHandlerTest.kt (
    `buttons and their children are action controls`;
    `ordinary row content remains row activation content`
  )

- Right-click must request a row context menu on all platforms.
- Control-click must request a context menu on macOS and toggle selection on other platforms.
- Command-click must toggle selection on macOS.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRowEventHandlerTest.kt (
    `control click requests a context menu only on macOS`;
    `toggle selection modifier follows platform conventions`
  )

- Multi-selection may span Installed and Bundled.
- It may separately span Internal, Suggested, Marketplace, and custom repositories.
- Selecting a plugin from the other group must replace the incompatible selection.
- The details panel must receive all compatible selected plugins.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `selection spans compatible local sections but not operation modes`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `compatible multi selection renders every row and details occurrence`
  )

- Copy must put one line per selected plugin on the clipboard in the format `name (id, version)`.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Copy includes the name ID and version of every selected plugin`
  )

- An independent source update must preserve the current explicit selection or explicitly cleared selection.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `remote completion does not steal local selection`;
    `remote completion does not replace explicitly cleared selection`;
    `installing publication preserves empty selection across later source updates`
  )

- A source refresh must update the selected plugin's details without requiring reselection.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `selected details receive an update after repository refresh`
  )

- The details panel closes without an error while a request runs.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginDetailsPageComponentTest.kt (
    `the detached details panel ignores an update source result`
  )

- When a new search query sets a default selection, the selected row must be visible below the sticky header.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `new query reveals its default selection after the previous anchor disappears`;
    `new query moves its selected anchor below the sticky header`
  )

- Keyboard navigation must reveal the focused row below the sticky header.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `keyboard navigation reveals a row below the sticky header`
  )

- An explicit reveal must scroll the selected row into view below the sticky header.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `explicit reveal scrolls a selected row below the sticky header`
  )

- When a source refresh replaces a visible selected row, the row must remain visible below the sticky header.
- A source refresh by itself must not scroll to a selected row outside the viewport.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `source refresh reveals a replaced selected row below the sticky header`;
    `source refresh does not reveal a replaced offscreen selected row`
  )

- Shift-selection may cross section headers but must skip plugins from the other selection group.
- Select All must expand visible sections in the focused plugin's selection group.
- It must select all displayed plugins in those sections, up to each section's 1,000-plugin limit.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `Select All expands local sections and selects their displayed plugins`;
    `Select All expands remote sections but stops at the display limit`;
    `Select All expands selected custom repositories`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `Space dispatches the row action and switch arrows navigate rows`
  )

Untested: No focused test verifies Shift-selection across sections.

- The page must show the standard empty status when no section is visible.
- Accessible result announcements must distinguish loading, completion, and failure.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `no visible sections show the standard empty status`;
    `result announcements describe loading completion and errors`
  )

- When the end of an expanded section is visible, the next section must follow its last row or footer with the standard gap.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `suggested follows the Bundled footer after scrolling through the section`
  )

- The current section header must remain visible while its rows scroll.
- The next section header must replace it without duplicating its controls.
- A sticky expansion control must remain functional.
- Moving a header into or out of its sticky position must preserve its keyboard highlight.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `sticky header is pushed off by the next section without duplicating controls`;
    `sticky expansion control collapses its section`;
    `sticky header preserves its keyboard highlight`
  )

- A section header must remain visible after the first layout, a section replacement, and a resize.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `initial layout keeps the repository header visible`;
    `new repository header stays visible after a section replacement`
  )

- The count must remain visible when the title is shortened and in both expansion states.
- The gap before the expansion action must be at least the gap between the title and the count.
- The title, count, and expansion action text must share a baseline.
- The title must use a trailing ellipsis if the full title does not fit beside the count and any visible action.
- A shortened title must expose its full value as its accessible name and tooltip.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `repository header gives the title room until it reveals Show more`;
    `expansion control projects all items and emits semantic intent`;
    `long non-repository section title uses trailing ellipsis`
  )

- A section insertion, removal, expansion, or row height change must preserve the visible plugin offset.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `inserting and removing a section preserves visible occurrence offset`;
    `expanding a preceding section preserves visible occurrence offset`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `installing row height change preserves a later visible occurrence`;
    `reordered real rows preserve the top visible occurrence after a height change`;
    `same query refreshes preserve real-row order and visible offset`
  )

## Presentation

- The header must show Search, the settings gear, and Update All in that order.
- Search must shrink before a header action is clipped.
- The unified page must hide the shared Settings progress and Reset controls.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `search keeps its maximum with internal controls and shrinks for header actions`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginManagerConfigurableRoutingTest.kt (
    `unified page hides shared header status controls`;
    `unified header keeps controls after the title`
  )

- Install, Update, and Restart actions must use the secondary button style in unified rows and details.
- In Islands, secondary row buttons must use the theme's border color for accented surfaces.
- A row button with a custom border color must use that color.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `unified host uses secondary plugin action buttons`
  )

- Suggested must show a “More on JetBrains Marketplace” link after its plugin rows.
  The link requires a successful load, all Suggested plugin rows to be visible, and the default Marketplace to be active.
- The expanded Suggested section must reserve its footer for the Marketplace link.
- The link must show an external link arrow and open the Marketplace home page in the browser.
- Enter and Space on the focused link must open the Marketplace home page.
- The link must use muted text.
- The link must match the expansion row's height and spacing above it.
- The link and the expansion row must use the same rounded highlight for hover and keyboard focus.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `Marketplace link follows Suggested rows in arrow order and stays outside Tab order`;
    `Marketplace link requires all Suggested results to be visible and loaded`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Suggested links to the default Marketplace and hides the link for an override`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `Marketplace link uses section hover and focus and opens from the full row`
  )

- Unified rows and details must show visible plugin tags as accessible badges.
- A plugin that requires an unavailable product edition must add the applicable Ultimate or Pro tag.
- Paid, Ultimate, and Pro tags must use the blue secondary type.
- Freemium and Purchased tags must use the green secondary type. Other tags must use the neutral secondary type.
- A compact row must hide neutral tags and show at most the first colored tag.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `unified tag panels use badge colors and legacy panels keep tag components`;
    `unified host uses marketplace badge tags in rows and details`;
    `unified rows hide gray tags`;
    `unified installed rows keep the first colored tag`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalDataProviderTest.kt (
    `bulk product restriction adds a product tag`
  )

- The page must use the 32-pixel icon density and compact rows by default.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageFeatureTest.kt (
    `density variant uses 32 pixel icons by default`;
    `density variant selects 32 pixel icons`
  )

- Plugin names in the list must use regular font weight.

Untested: No focused test verifies the font weight of plugin names.

- A row refresh must preserve all customized tags.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginRowRenderKeyTest.kt (
    `all tags are constructor presentation`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `unified row uses tags captured by its render key`
  )

- A plugin error must extend below the action column and use the available row width.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `unified error spans the action column`
  )

- A section error must start at the same left position as a plugin icon.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `section failure renders a scoped retry action`
  )

- Plugin details must use single-row tabs and offer an overflow menu when the tabs do not fit.
- The unified details tab strip must use the Plugins page background.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `details page spacing is enabled only for the unified page`
  )

- Additional Info must let users select text and copy it with the standard shortcut.
- This applies to the plugin ID, version, rating, download count, size, date, required plugins, and internal repository field.

Untested: No focused test verifies text selection and copying in Additional Info.

- The first action in unified plugin details must show its complete focus outline.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `unified details actions align their visible leading edge`
  )

- Unified installed plugin details must show an update-mode action.
- The update-mode action must be hidden when the plugin is not installed or is pending uninstall.
- The update-mode action must be hidden when plugin update exclusions are not supported.
- Plugin update exclusions must be disabled in the split frontend.
- The popup must show Manual Update and Ignore Updates.
- The popup must show Auto-Update only when automatic plugin updates are enabled.
- Ignore Updates is the No Updates mode.
- Details must hide Update when Ignore Updates removes the plugin from the update snapshot.
- Details must show Update when Manual Update or Auto-Update restores the plugin update.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginUpdateModeButtonTest.kt (
    `unified installed details show the update mode action`;
    `marketplace details hide the update mode action for a plugin that is not installed`;
    `unified details hide the update mode action for a plugin that is pending uninstall`;
    `update mode popup offers auto update only when automatic updates are enabled`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginUnknownUpdateSourceWarningTest.kt (
    `update mode is disabled in split frontend`
  )

- The unknown update source warning must appear in a plugin row only when the selected plugin can be updated.
- The unknown update source banner must appear in plugin details only when the selected plugin can be updated.
- A plugin can be updated when it is not bundled, or when it is bundled and bundled updates are allowed.
- Ignore Updates must hide the warning and the banner.
- A change of the update mode must update the warning and the banner for the plugin.
- Manual Update and Auto-Update must keep the warning and the banner as the update source requires.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginUnknownUpdateSourceWarningTest.kt (
    `details show the unknown update source banner only when the plugin can be updated`;
    `list row shows the unknown update source warning only when the plugin can be updated`;
    `details follow the update mode for the unknown update source banner`;
    `list row follows the update mode for the unknown update source warning`;
    `list row keeps the warning hidden for an ignored plugin after an update source change`
  )

- The screenshot carousel must fit inside both details insets so that its controls remain available.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginImagesComponentTest.kt (
    `image width accounts for both parent insets`;
    `image width does not become negative`
  )

## Product Integration

- Internal must use the standard section expansion actions instead of the legacy custom Show All query.

Untested: No focused test verifies that Internal ignores the legacy Show All query.

- Bundled must use Other for a missing category.
- Default Relevance must sort category names with case sensitivity, then put Other, then Libraries.
- A disabled Bundled category must keep its position under Default Relevance.
- Default Relevance must sort plugin names within each category.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalDataProviderTest.kt (
    `local snapshot assigns bundled categories and normalizes a missing category`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `bundled relevance sorts exact categories and names with Other and Libraries last`;
    `disabled Bundled categories keep category order and priority`
  )

- An expanded Bundled section must group plugins by category when the query is empty.
- Bundled category titles must use the secondary text color and the same weight as section titles.
- Each category header must show a More actions button with an accessible name.
- The popup must offer Enable All or Disable All for the complete category.
- Enter and Space on a focused category header must open its More actions popup.
- Category actions must include plugins beyond the display limit.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `expanded Bundled section publishes category actions only without a query`;
    `Bundled category action includes plugins beyond the display limit`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `Bundled category headers follow expansion and query state`;
    `Bundled category action includes unrealized rows and later categories appear while scrolling`
  )

- With an empty query, a priority provider must move its exact Bundled category before healthy nonpriority categories.
- The initial Bundled order must keep error items before healthy priority items.
- The initial expanded Bundled order must keep each category together and place error categories before healthy categories.
- A promotion panel must appear after its category header only while Bundled is expanded.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageControllerTest.kt (
    `Bundled category priority applies without a query and matches exact case`;
    `collapsed Bundled section keeps errors ahead of provider priority`;
    `expanded Bundled section keeps error categories contiguous and ahead of provider priority`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (
    `Bundled promotion appears after its category header only while expanded`
  )

- The Settings tree must show a nonzero plugin update count as an accessible neutral badge.
- The Settings tree must hide the badge when the update count becomes zero.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginManagerConfigurableTreeRendererTest.kt (
    `update count uses a gray secondary badge and hides zero`
  )

## Source Model

- Local inventory must become usable without waiting for Marketplace or custom repositories.
- Each custom repository must keep its own identity, order, and section state.
- Filter options must use unfiltered source facts when those facts are available.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt

- Local installed models, errors, and installation states must override conflicting remote facts.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `local list model facts override remote facts`
  )

- Consumers in one page session must share custom repository requests.
- Query changes must filter cached repository content without another request. A new page session must request fresh content.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositoryCacheTest.kt (
    `concurrent consumers share catalog and repository requests for one page`;
    `a new page cache obtains a fresh response`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `query filters repository sections without refetching and preserves source order`
  )

- Visible custom repository sections may repeat a plugin ID.
- Their combined operation inventory must keep the newest version for each plugin ID.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinatorTest.kt (
    `repository projection keeps the newest duplicate version`
  )

- Plugin state changes must update cached Internal, Marketplace, and repository rows without another source request.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInternalSourceCoordinatorTest.kt (
    `plugin updates refresh internal row data`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinatorTest.kt (
    `updates re-enrich fetched models without another request`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinatorTest.kt (
    `plugin updates re-enrich cached models without repository refetch`
  )

- A page refresh must request a new plugin update calculation. This includes a refresh after a custom repository change.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `page refresh recalculates plugin updates`
  )

## Failure and Recovery

- A refresh must retain usable source content while the new request loads.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageViewTest.kt (
    `loading icon replaces count while retaining items`
  )

- A source failure must not remove successful sections from other sources.
- A failed source must differ from a successful empty result.
- A failed section must offer retry when the source supports retry.
- A failed refresh must keep usable stale content and mark that content as degraded.
- A successful retry must replace the failed or degraded state.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInternalSourceCoordinatorTest.kt (
    `initial descriptor failure publishes a retryable section`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinatorTest.kt
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinatorTest.kt
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinatorTest.kt
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositoryCacheTest.kt (
    `failed refresh does not evict the last page-cached success`
  )

- A custom repository failure with an HTTP response must show its status code.
- A failure without an HTTP response must show the general repository error.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinatorTest.kt (
    `HTTP status appears for a failed repository request`;
    `partial repository retains HTTP status after enrichment`;
    `empty failed and partial repositories remain distinct visible sections`
  )

- Popular tag loading and failure must not delay or fail Marketplace content.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinatorTest.kt (
    `popular tags load independently from Marketplace content`;
    `popular tag failure keeps Marketplace content ready`
  )

- Marketplace vendor loading and failure must not delay or fail plugin content or tag loading.
- The page must load the vendor catalog once, including when Marketplace content is inactive.
- Closing the page must cancel vendor loading and prevent later publication.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceSourceCoordinatorTest.kt (
    `Marketplace vendors load independently from content and tags`;
    `Marketplace vendors load once for inactive queries without enrichment readiness`;
    `Marketplace vendor failure keeps content ready`;
    `disposal cancels Marketplace vendor loading without publication`
  )

- A custom repository retry must reload only that repository.
- Suggested must refresh after the repository settles.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginRepositorySourceCoordinatorTest.kt (
    `retry reloads only one repository and refreshes suggestions after it settles`
  )

## Verification

The linked tests need no setup beyond the standard module test command.

## Open Questions

- Initial selection outside search is not a stable contract.
- Duplicate handling between Marketplace and custom repository sections needs a stable contract and end-to-end coverage.

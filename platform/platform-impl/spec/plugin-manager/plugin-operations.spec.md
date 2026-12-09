---
name: Plugin Operations
description: Stable behavior for plugin changes started or presented by the Plugins page.
targets:
  - ../../src/com/intellij/ide/plugins/UnifiedPluginsPageApplyState.kt
  - ../../src/com/intellij/ide/plugins/UnifiedPluginsPageSession.kt
  - ../../src/com/intellij/ide/plugins/newui/DefaultPluginUpdatesProvider.kt
  - ../../src/com/intellij/ide/plugins/newui/DefaultUiPluginManagerController.kt
  - ../../src/com/intellij/ide/plugins/newui/LegacyPluginUiHost.kt
  - ../../src/com/intellij/ide/plugins/newui/ListPluginComponent.kt
  - ../../src/com/intellij/ide/plugins/newui/MyPluginModel.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginDetailsPageComponent.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginUpdateModeButton.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginManagerCustomizer.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginModelAsyncOperationsExecutor.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginModelEvents.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginUpdateSourceFilter.kt
  - ../../src/com/intellij/ide/plugins/newui/PluginUpdatesService.kt
  - ../../src/com/intellij/ide/plugins/newui/SelectionBasedPluginModelAction.java
  - ../../src/com/intellij/ide/plugins/newui/UninstallAction.kt
  - ../../src/com/intellij/ide/plugins/unified/LegacyPluginRowFactory.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginInstallingLedger.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinator.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllButton.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllController.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllExecutor.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageActions.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinator.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageView.kt
  - ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageApplyStateTest.kt
  - ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/InstallPluginTerminalStateTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/DefaultPluginUpdatesProviderTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/LegacyPluginUiHostTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginManagerButtonUsageTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginModelEventPublisherTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginUpdateSourceFilterTest.kt
  - ../../testSrc/com/intellij/ide/plugins/newui/PluginUpdatesServiceTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInstallingLedgerTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinatorTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllControllerTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllExecutorTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageStateTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt
---

# Plugin Operations

Status: Active

## Purpose

The Plugins page starts and presents plugin installation, update, state, and removal operations.

This specification defines their stable lifecycle. The [UI contract](./unified-plugin-manager-ui.spec.md) defines their page presentation.

[Plugin Loading Problems](./plugin-loading-problems.spec.md) defines loading explanations and offered recovery actions.

## Scope

This specification covers plugin operations that the Plugins page starts or presents.

### Goals

- Keep one operation state across all occurrences of a plugin.
- Preserve the plugin session while an apply or reset operation owns it.
- Make Update All progress and terminal states deterministic.

### Non-goals

- This specification does not define download or installation mechanics.
- This specification does not require one transaction across multiple plugins.
- This specification does not define split-mode routing.
- This specification does not define loading problem classification or reporting.

## Operation Lifecycle

- The page must support install, update, enable, disable, and uninstall actions.

Untested: No focused page test covers the complete action set.

- Multiple physical targets must publish one logical operation lifecycle.
- A repeated physical start must not replace the logical presentation model.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginModelEventPublisherTest.kt (
    `two physical targets publish one logical lifecycle`;
    `repeated split target start keeps the logical presentation model`
  )

- A cancelled operation must not report success or require restart.
- A failed operation must report errors without requiring restart.
- A successful operation must preserve its restart result.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/InstallPluginTerminalStateTest.kt (
    `completed operation preserves its result`;
    `canceled operation cannot report success or restart`;
    `failed operation reports errors without restart`
  )

- A logical operation must require restart when any successful physical target requires restart.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginModelEventPublisherTest.kt (
    `logical operation publishes the combined restart result`
  )

## Operation Tracking

- The session must track active installs, updates, and accepted dependencies before the inventory settles.
- Each scheduled or installed dependency must appear once in its logical operation.
- Operation state must stay consistent across the header status, source rows, and plugin details.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInstallingLedgerTest.kt (
    `scheduled dependencies are active before operation completion`;
    `section projection combines operation model with current list facts`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginModelEventPublisherTest.kt (
    `scheduled dependencies are published before completion and deduplicated`;
    `installed dependencies are retained on the completed operation`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt

- The session must retain each accepted attempt and its terminal result.
- A retry must update the retained entry for the plugin.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInstallingLedgerTest.kt (
    `all terminal results are retained`;
    `retry updates the retained occurrence without duplicating it`
  )

- If an operation fails before a scheduled dependency installs, the dependency must stop and show the same failure result.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInstallingLedgerTest.kt (
    `operation failure terminates dependencies that were scheduled but not installed`
  )

## Settings Session

- Apply and OK must commit prepared changes through one plugin session.
- In the standalone unified IDE, bundle changes start the ordinary plugin install and uninstall operations.
- Apply and OK wait for selected plugin uninstalls to prepare their changes. They commit bundle uninstalls and pending bundle installs.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`bundle starts plugin install and uninstall before Apply`)

Untested: No focused test verifies complete Apply and OK result handling.

- A successful Apply must clear prepared row and details state.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinatorTest.kt (
    `apply clears prepared updates and keeps active downloads`
  )

- Disposal must close the plugin session exactly once when no operation retains it.
- An active apply must delay session close until the apply settles.
- A restart flow must retain the plugin session until restart.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageApplyStateTest.kt (
    `disposal without pending apply requests one session close`;
    `disposal waits until every apply operation settles`;
    `restart flow retains the session after disposal`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/LegacyPluginUiHostTest.kt (
    `session close waits for active logical operation`;
    `session close waits for submitted operation launcher`
  )

- Started downloads may continue in the application operation scope after the page closes.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/LegacyPluginUiHostTest.kt (
    `dispose hands operations to background before detaching UI and is idempotent`;
    `known background operation closes session after launcher completion`
  )

- The page must preserve the plugin session when it cannot determine whether a background operation remains active.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/LegacyPluginUiHostTest.kt (
    `unknown background operation conservatively preserves session`
  )

- A reopened page must start with a new Installing ledger and Update All request state.

Untested: No focused test verifies state isolation across two page sessions.

## Install and Update

- A completed update check for the current IDE build must refresh the plugin manager's cached updates.
- Open pages and pages opened later must receive the completed result, including an empty result.
- A completed result must replace version, repository, and download data even when the plugin IDs stay the same.
- A check for another IDE build must preserve the current update snapshot.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/DefaultPluginUpdatesProviderTest.kt (
    `completed checks reach current and later subscribers`;
    `completed checks replace versions for the same plugin ids`;
    `completed checks replace repositories for the same plugin ids`;
    `an empty completed check clears cached updates`;
    `checks for another IDE build keep the current snapshot`
  )

- A saved update source change must request a new plugin update check.
- Saving the same source again must not request another check.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/DefaultPluginUpdatesProviderTest.kt (
    `saved source changes refresh updates`
  )

- A check must deliver fresh updates to UI callbacks while a modal task is active.
  [@test] ../../../platform-tests/testSrc/com/intellij/openapi/application/PluginUpdateFilteringBasedOnPluginUpdateSourceTest.kt (
    `applying source changes publishes fresh results from the selected repository`
  )

- A plugin with a pending update source change must not offer Update in its rows or details.
- Update All must exclude this plugin until the source change is applied or reverted.
- Reverting the source change or resetting the session must restore the latest cached update.
- Pending source changes must not affect another page session or the shared update snapshot.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `pending source changes suppress row details and Update All availability`;
    `Update All excludes plugins with pending source changes`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginUpdateSourceFilterTest.kt (
    `pending sources suppress enabled and disabled updates without changing the shared snapshot`;
    `returning to the initial source restores updates after several source changes`;
    `unknown sources participate in pending changes`;
    `reset restores the latest snapshot and persistence clears only its plugin`
  )

- When source filtering is enabled, the page must accept cached updates only from the saved update source.
- Apply must not restore an update from the previous source while a fresh check runs.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Apply keeps updates from the previous source hidden`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginUpdateSourceFilterTest.kt (
    `cached updates must match the saved source when filtering is enabled`;
    `disabled source filtering retains cached updates after pending changes clear`
  )

- Before the trust check starts, an operation must load incomplete Marketplace details.
- An operation must stop before the trust check when complete Marketplace details are unavailable.
- The page must report the failure when complete Marketplace details are unavailable.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginActionDescriptorTest.kt (
    `install loads incomplete Marketplace details before the operation`;
    `install reports when Marketplace details cannot load`;
    `install reports when loaded Marketplace details remain incomplete`
  )

- A retained Update action must use the current descriptors after a source refresh.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `reused update button resolves the refreshed descriptor`
  )

- A disabled plugin must not offer Update in its row or details.
- Enabling a plugin must restore its cached Update action before Apply or restart.
- Disabling the plugin again must hide its Update action before Apply or restart.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `disabled plugin updates appear in rows and details after enabling`
  )

- Applying a disable change must retain the known update for later session enablement.
- If cached updates share a plugin ID, disabling must retain all their sources.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/DefaultPluginUpdatesProviderTest.kt (
    `disabling retains known updates for later session enablement`;
    `disabling merges sources for cached updates with the same plugin id`
  )

- An install or update must show Downloading while its operation runs.
- A successful install or update must retain its Prepared state until Apply or Reset.
- A query change or source refresh must not clear the Prepared state.
- A failed or cancelled install or update must clear its operation state.
- Reset must clear prepared installs and updates.
- Apply must clear prepared installs and updates and keep active downloads.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginLocalSourceCoordinatorTest.kt (
    `manual install state changes from downloading to prepared`;
    `manual update state changes from downloading to prepared`;
    `manual update ignores stale completion and clears on failure or reset`;
    `apply clears prepared updates and keeps active downloads`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `prepared manual update overrides a cached update in every occurrence`;
    `Marketplace selection stays on a scheduled install`
  )

- A newly scheduled install and its new dependencies must appear with progress in Installed when they match the current query.
- When a user installs a selected plugin, the selection must stay on the source row while it is visible.
- The source and Installed rows must show the same installation progress and prepared state.
- A successful install must remain selectable before Apply and while Apply refreshes the inventory.
- Reset must remove a prepared install when the inventory has no installed copy.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageSourceCoordinatorTest.kt (
    `Marketplace selection stays on a scheduled install`;
    `scheduled installs and dependencies show progress in Installed`;
    `source rows keep an install through Apply`
  )

- After progress ends, the row and details must replace their action controls with one prepared action.
- The details pane must not show an executable action while it changes to a prepared operation.
- A prepared operation without restart must show disabled Installed.
- A prepared operation that needs restart must show enabled Restart IDE.
- A pending restart must keep Restart IDE as the only action after a repeated completion.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `prepared dynamic update shows Installed and Reset restores Update`;
    `prepared update that needs restart shows Restart IDE in the row and details`;
    `prepared restart remains the only details action after progress ends`;
    `prepared Marketplace install shows Installed in the row until Apply`;
    `Marketplace completion keeps a pending Restart IDE action`;
    `completed Marketplace install has one details action after progress ends`
  )

## Management Actions

- The Settings menu must offer repository, proxy, certificate, disk installation, Enable All Downloaded, and Disable All Downloaded actions.
- The menu must include product actions from the active customizer.
- It must offer automatic plugin updates only when the product policy permits them.
- Apply or OK must commit a changed automatic-update setting. Reset must restore the stored setting.

Untested: No focused test covers the complete Settings menu or the staged automatic-update setting.

- The Settings menu must offer Check for Updates after Update Plugins Automatically when the toggle is available.
- Check for Updates must clear the cached updates and request a fresh check from each provider.
- The check must leave active plugin operations and pending restart requests in effect.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `settings menu offers Check for Updates after automatic updates`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginUpdatesServiceTest.kt (
    `manual check clears cached results before requesting all providers`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllControllerTest.kt (
    `clearing available updates preserves active progress and prepared restart`
  )

- After a successful disk installation, the page must clear the Plugins search and select the installed plugin before Apply.
- The page must scroll the selected row into view and expand its section when necessary.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `disk install selects the new plugin before Apply`;
    `disk install clears the search and selects the new plugin`
  )

- Auto-Update mode for a plugin must remove it from automatic and regular update exclusions.
- Manual Update mode for a plugin must exclude it from automatic update only.
- Ignore Updates mode for a plugin must exclude it from automatic and regular update checks.
  [@test] ../../../platform-tests/testSrc/com/intellij/openapi/application/UpdateCheckerFacadeTest.kt (
    `plugin excluded from updates is omitted from update check`
  )

- Repository, proxy, and certificate changes must refresh the page after a successful edit.
- A repository edit must give the active customizer the added and removed repository URLs.

Untested: No focused test covers every management edit and refresh path.

- Enable All and Disable All must use the installed inventory in the complete query-independent Installed section.
- These actions must not include Bundled or remote-source sections.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageStateTest.kt (
    `bulk state actions use only installed section models`
  )

## Update All

- The local header Restart action must commit prepared changes before it restarts the IDE.
- If the user declines restart, the page must keep the plugin session and its prepared changes.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `header Restart applies the session before restart`;
    `declining header Restart keeps the session`
  )

- Update All must remain unavailable until the local inventory resolves each update to an installed plugin.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Update All waits for the local plugin inventory`
  )

- Update All must capture the current enabled update set when the user starts it.
- Disabled updates must not enter an Update All request.
- Update All must hide when Ignore Updates removes the last enabled update.
- Update All must show when Manual Update or Auto-Update restores an enabled update.
- Update All must use pending enablement changes from the current settings session.
- Enabling a plugin must admit its cached update even when the update check classified the plugin as disabled.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Update All follows session enablement with cached disabled updates`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllControllerTest.kt (
    `button hides when the last update leaves the enabled snapshot`;
    `button becomes available when an update returns to the enabled snapshot`;
  )

- Update All must exclude updates that are downloading, prepared, or already applied to their targets.
- Reset must restore eligible updates that were prepared in the session.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Update All excludes prepared and applied individual updates`
  )

- Update All must exclude a plugin that the user removed or marked for removal.
- Update All must hide when removal leaves no eligible updates.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Update All excludes uninstalled plugins with cached updates`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllControllerTest.kt (
    `button hides when the last update leaves the enabled snapshot`
  )

- The captured total must stay fixed while that request runs.
- A successful prepared update must advance the prepared count.
- A failed or cancelled update must not advance the prepared count.
- An eligible failed target must make the completed request retryable.
- Retry must use the current update for each eligible failed target.
- A restart requirement must produce the Restart IDE terminal state.
- Completion without restart must produce the Updated terminal state.
- A later snapshot with eligible updates must restore Update All.
- A pending restart must remain in effect when Update All becomes available again.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllControllerTest.kt (
    `request captures one snapshot before executor starts`;
    `failed operation is retained after the other updates prepare`;
    `retry follows eligibility after a batch fails`;
    `restart requirement survives a retry`;
    `completion without restart shows updated state`;
    `apply makes a new update for the same plugin eligible`;
    `new eligible updates replace Updated`;
    `new eligible updates preserve pending restart`
  )

## Operation Presentation

- Active installs and updates must show a spinner and status beside the settings gear.
- The status must use spare header space and show a tooltip for truncated text.
- The status must follow operations across query changes and hide when it has no progress to show.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `operation status uses only free header space`;
    `Update All uses the header status for batch progress`
  )

- An active uninstall must show a spinner and an Uninstalling status beside the settings gear.
- Uninstall progress takes precedence over other header status. It clears when the uninstall succeeds, fails, or is cancelled.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `uninstall progress stays in the header across search changes`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginInstallingLedgerTest.kt (
    `uninstall progress lasts until both sides finish`
  )

- Pending installs or updates that require restart must show one Restart IDE button with a restart icon beside the settings gear.
- The button must replace the status when all operations finish. Active progress must take precedence.
- Search filters must not affect the restart button.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `pending restart shares the header slot with active progress`;
    `header Restart applies the session before restart`
  )

- While the Plugins page fetches updates, the header must show Checking for updates… with a spinner.
- Install, update, and uninstall progress and Restart IDE must take precedence over the check status.
- The check status must clear when the fetch succeeds, fails, or is cancelled.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/DefaultPluginUpdatesProviderTest.kt (
    `update check progress clears after success or failure`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `pending restart shares the header slot with active progress`
  )

- The Update All button must hide while its request runs or the header status shows progress.
- The header status must show the prepared and total counts for Update All.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `Update All uses the header status for batch progress`
  )

- Active operation progress must appear in each matching row and in the selected plugin details.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/LegacyPluginRowFactoryTest.kt (
    `active update renders row and details progress without action overlap`
  )

## Operation Integration

- The local page must report install and uninstall clicks to FUS and MP before the operation starts.
- Each selected plugin must produce one click event, including when the operation is cancelled.
- The event must identify a default button, dropdown item, or context menu item and use the frontend side.
- A context install action must preserve the button listeners.
- The local page must leave click reporting to the active product customizer when one exists.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginManagerButtonUsageTest.kt (
    `row install button reports a click before a cancelled operation`;
    `context install reports each selected plugin and preserves button listeners`;
    `details install button reports a click before a cancelled operation`;
    `uninstall dropdown reports a click before a cancelled operation`;
    `standalone uninstall button reports a default click`;
    `context uninstall reports each selected plugin`;
    `keyboard install and uninstall report default clicks`;
    `active customizer suppresses local button reporting`
  )

Untested: No focused test verifies clicks through the complete split frontend implementation.

- Plugin identity must join operation events with all matching page occurrences.
- Inventory refreshes must remain authoritative for the final installed state.
- Update All must use the same per-plugin update path as a manual update.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllExecutorTest.kt (
    `executor starts each update with its installed plugin`
  )

- The page must use the active product customizer for operation actions and post-change refreshes.

Untested: No focused test verifies all product operation hooks on the unified page.

## Failure and Recovery

- One failed Update All target must not hide successful target results.
- A failed physical target must take precedence over a missing target.
- A missing physical target must complete as cancellation.
- A failed logical operation must not publish a restart result.
  [@test] ../../testSrc/com/intellij/ide/plugins/newui/PluginModelEventPublisherTest.kt (
    `physical failure takes precedence over a missing target`;
    `missing physical target completes as cancellation`;
    `failed operation does not publish a restart result`
  )

- An event from an obsolete operation must not change a newer request.
- A closed page controller must ignore later operation callbacks.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllControllerTest.kt (
    `stale callback cannot change a newer request`;
    `closed controller ignores executor callbacks`
  )
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginUpdateAllExecutorTest.kt (
    `executor reports target start failures and continues`
  )

## Verification

The linked tests need no setup beyond the standard module test command.

## Open Questions

- End-to-end Cancel and Reset behavior needs a stable contract and focused coverage.
- Displayed retry behavior needs broader end-to-end coverage.

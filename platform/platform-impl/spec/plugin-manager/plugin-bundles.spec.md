---
name: Plugin Bundles
description: Behavior of plugin bundles in the Plugin Manager.
targets:
  - ../../src/com/intellij/ide/plugins/PluginBundleCatalog.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptor.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptorFile.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptorReader.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleInstallPlanner.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleInstallSources.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleRegistry.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleRepository.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleUpdateSources.kt
  - ../../src/com/intellij/ide/plugins/UnifiedPluginBundleSource.kt
  - ../../src/com/intellij/ide/plugins/UnifiedPluginsPageFeature.kt
  - ../../src/com/intellij/ide/plugins/UnifiedPluginsPageSession.kt
  - ../../src/com/intellij/ide/plugins/RepositoryHelper.java
  - ../../src/com/intellij/ide/plugins/marketplace/BundleSearchResult.kt
  - ../../src/com/intellij/ide/plugins/marketplace/MarketplaceRequests.kt
  - ../../src/com/intellij/ide/plugins/marketplace/RepositoryContentHandler.java
  - ../../src/com/intellij/ide/plugins/marketplace/utils/MarketplaceUrls.kt
  - ../../src/com/intellij/ide/plugins/unified/PluginBundleInstallDialog.kt
  - ../../src/com/intellij/ide/plugins/unified/PluginBundleInstallFlow.kt
  - ../../src/com/intellij/ide/plugins/unified/PluginBundleReviewUi.kt
  - ../../src/com/intellij/ide/plugins/unified/PluginBundleUninstallDialog.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginBundleActions.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginBundleView.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginMarketplaceDataProvider.kt
  - ../../src/com/intellij/ide/plugins/unified/UnifiedPluginsPageView.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleCatalogTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleDescriptorReaderTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallFlowTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleRegistryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleRepositoryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleUpdateSourcesTest.kt
  - ../../testSrc/com/intellij/ide/plugins/StandalonePluginBundleInstallTest.kt
  - ../../testSrc/com/intellij/ide/plugins/UnifiedPluginBundleSourceTest.kt
  - ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageFeatureTest.kt
  - ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt
  - ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt
---

# Plugin Bundles

Status: Active

## Purpose

Plugin bundles describe named sets of plugins for the Plugin Manager.

## Scope

This specification covers bundle descriptors, repository discovery, browsing, installation, and uninstallation.

## Descriptor

A JSON descriptor carries the identity, presentation, and plugin entries of one bundle.

### Fields

- The descriptor requires nonblank `id`, `name`, `vendor`, and `version` strings. It requires a `description` string.
- The `id` must match `[A-Za-z0-9_.-]+`. The ID identifies the bundle across sources.
- The `included` and `recommended` fields each contain a list of plugin ID strings. The reader treats an omitted list as empty.
- The `icon`, `productCode`, and `replaces` fields can be omitted. If present, the icon contains nonempty image data in a data URL.
- Treat a null value for an optional string as an omitted field.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleDescriptorReaderTest.kt (
    `reads the Go bundle descriptor`;
    `validates the bundle ID pattern`;
    `defaults omitted optional fields`;
    `treats null optional strings as omitted`;
    `accepts explicit empty plugin lists`
  )

### Build Compatibility

- The `since` and `until` strings define inclusive bounds using plugin build numbers. Each omitted bound leaves that end open.
- An upper bound such as `271.*` includes snapshot builds of that baseline. The reader normalizes legacy upper bounds such as `271.9999` as the plugin repository reader does.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleDescriptorReaderTest.kt (
    `defaults omitted optional fields`;
    `checks inclusive plugin build bounds`;
    `normalizes legacy repository upper bounds`
  )

### Validation

- The reader rejects malformed JSON, missing or null required fields, incorrect field types, and malformed or reversed build ranges.
- Each plugin ID must contain text. Each ID can appear once across the two entry lists.
- The reader rejects an invalid icon data URL.
- Validation errors for fields include the field name. Errors for list entries include the entry index.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleDescriptorReaderTest.kt (
    `rejects malformed JSON and invalid descriptor fields`;
    `rejects duplicate plugin entries`;
    `rejects invalid embedded icons`
  )

## Custom Repositories

### Repository Index

- List each `<bundle>` as a direct child of `<plugin-repository>`. Require nonblank `id`, `name`, `vendor`, `version`, and `download-url` attributes.
- Apply the same ID pattern as in the JSON descriptor.
- The `since-build`, `until-build`, and `replaces` attributes are optional. The build bounds follow the descriptor rules.
- List plugin IDs in direct `<included-plugin id="…"/>` and `<recommended-plugin id="…"/>` children. The reader preserves their order and treats an omitted list as empty.
- Load the plugin list and bundle records from one XML response in one pass. The caller selects the part it needs.
- The plugin-only API returns plugin entries from mixed XML and an empty list from a repository with only bundle entries.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleRepositoryTest.kt (
    `returns plugins and bundles from a mixed repository`;
    `selects the latest compatible version for each bundle ID`;
    `reports invalid bundle records and continues reading`;
    `resolves descriptor links from the configured repository URL`
  )

### Discovery

- Select the latest compatible version of each bundle ID in one repository. Compare versions as the plugin reader does.
- Log the configured repository URL with its query. Include each invalid record number and reason. Continue reading the other records.
- Each plugin ID can appear once across the two entry lists.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleRepositoryTest.kt (
    `selects the latest compatible version for each bundle ID`;
    `reports invalid bundle records and continues reading`
  )

- Resolve relative `download-url` links against the configured XML URL, including when the XML request redirects.
- Accept absolute links and local `file:` repositories.
- Keep the configured XML URL as the bundle source.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleRepositoryTest.kt (
    `selects the latest compatible version for each bundle ID`;
    `loads a descriptor on demand from a local repository`;
    `resolves descriptor links from the configured repository URL`
  )

### Descriptor Retrieval

- Fetch the linked JSON when a caller requests the descriptor. Read the description, icon, and product code from the JSON.
- Reject invalid JSON and descriptors that fail validation. Require matching IDs, versions, normalized build bounds, and ordered plugin lists.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleRepositoryTest.kt (
    `loads a descriptor on demand from a local repository`;
    `rejects invalid descriptors and mismatches with repository records`
  )

## Marketplace

- Request bundles for the IDE's compatible build. Read the string bundle ID, version, descriptor URL, and plugin XML IDs from the response.
- Use the downloaded descriptor for the vendor, build bounds, and icon. Check its ID, version, and ordered plugin lists against the catalog.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleRepositoryTest.kt (`reads Marketplace results with string bundle and plugin IDs`)

- Show a bundle only after its descriptor passes validation and the build check.
- Log a descriptor failure with the bundle ID. Continue loading the other bundles.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`shows Marketplace bundles alongside configured repository bundles`)

- Refresh requests the Marketplace catalog again and retries descriptors that failed to load.
- Keep the last successful Marketplace catalog if Refresh cannot load a new one.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`refresh retries the Marketplace bundle catalog and failed descriptors`)

## Installed Bundles

- Store the downloaded descriptor as `{config}/plugin-bundles/<bundle-id>.json`. Preserve the original bytes.
- Look up installed records by ID. Keep records across restarts and outside their build range.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleRegistryTest.kt (
    `restores the downloaded descriptor file byte for byte across restarts`
  )

- Register a bundle only when its ID has no installed record.
- Replace or remove a record only when its ID matches the request.
- Publish each record atomically. Keep the previously published record if a replacement fails.
- List an empty registry before its first registration. Ignore unfinished writes and skip invalid records when listing. Report an error on direct lookup of an invalid record.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleRegistryTest.kt (
    `returns an empty registry before first registration`;
    `requires explicit replacement for an installed bundle`;
    `concurrent registrations publish one record`;
    `lists valid records when a write is interrupted or a record is damaged`
  )

- Store the bundle update source in local IDE settings by bundle ID. For a custom repository, keep the configured URL and its query.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleUpdateSourcesTest.kt (`restores update sources by bundle ID`)

- Prefer the saved source for members of an installed bundle that still need installation.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`installed bundles prefer their saved source for recommended plugins`)

## Browse Bundles

- Show bundle rows when the product loads the standalone unified IDE alias. In split mode, hide the section until both sides support bundles.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageFeatureTest.kt (`bundles require the standalone unified product`)

- Show installed bundles and compatible bundles from Marketplace and custom repositories. Sort the Bundles section after Bundled and before Suggested or Marketplace.
- Use the plugin list's section header, count, expansion controls, and row spacing for Bundles.
- Use the plugin list's row height, text spacing, and icon size for the current density.
- Use the bundle ID for selection. Selecting a bundle opens its details and clears the plugin selection.
- Show installed bundles first, then Marketplace bundles, then custom repository bundles.
- During the first load, show installed bundles while Marketplace loads. Add custom repository bundles after Marketplace finishes checking its descriptors.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginBundleSourceTest.kt (`custom bundles wait for Marketplace`)
- Show one bundle per ID and give priority to the first source in this order. Use the custom repository entry if its Marketplace counterpart fails.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`shows Marketplace bundles alongside configured repository bundles`)
- Include Marketplace bundles in the current text search. Keep installed and custom repository bundles available if the Marketplace request fails.
- Share the custom repository response with the plugin list. Fetch linked bundle descriptors in the background and update bundle rows when the data arrives.
- Show up to three included plugin icons in descriptor order. Request Marketplace icons by ID for entries without a local plugin descriptor.
- Show the plugin names in a tooltip only when the pointer is over one of those icons.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (`bundle plugin tooltip appears only over the thumbnails`)

- Reuse the cached plugin icon when a thumbnail and its detail row use the same source.

Untested: Reuse of a downloaded plugin icon when the user opens bundle details.

- Show the remaining count. Use a default icon if there is no icon.
- Fill an idle row with a faint gradient that blends colors from four regions of the bundle icon.
- Increase the gradient opacity on hover. Use the strongest gradient for selection.
  Use the standard hover and selection colors if there is no gradient.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`custom bundle descriptors load before selection and keep plugin rows available`)
- Show a focus outline only on an unselected bundle row with keyboard focus.
- Use the standard font and top divider in the details pane.
- Wrap the bundle description to the width of the details pane and show every line.
- Leave extra space below the description.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (`bundle description wraps to the pane width`)
- Show a muted source label for a custom repository bundle, including after installation. Show the full repository URL in the tooltip.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `shows Marketplace bundles alongside configured repository bundles`;
    `bundle starts plugin install and uninstall before Apply`
  )
- Keep bundle actions in the keyboard focus order. Keep focus on the current control when the user presses a bundle action with the mouse.
- Show Included and Recommended entries with the standard plugin rows and actions when the plugin model is available.
- Use the regular row padding inside the highlight. Extend the highlight to both edges of each card.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`bundle members open plugin details in the same pane and return to the list`)
- Place the bundle action below the description. Show the installed count beside the action when it is ready.
- Place included plugins below the bundle action without a visible heading. Give their grid an accessible name.
- Separate Recommended with a divider and an instruction to install those plugins separately. Hide the section when it has no entries.
- Lay out Included and Recommended entries in grids. Keep descriptor order from one row to the next.
- Use 8 pixels of side padding at the default UI scale. Fit each grid to its cards.
- Use the same card width in both grids.
- Set each card's height from its content. Start the next grid row below the tallest card in the row above.
- Use 252 pixels as the minimum width for an additional column. Limit each card to 360 pixels at the default UI scale.
- At the default standalone dialog width and split, use two columns for groups with two or more entries.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (`bundle member grids wrap on resize and cap row widths`)
- Load missing plugin models for the selected bundle from Marketplace. Keep catalog rows available as the request runs.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (
    `custom bundle descriptors load before selection and keep plugin rows available`;
    `shows Marketplace bundles alongside configured repository bundles`
  )

- Click the eye button on an included or recommended plugin card to show its details in the same pane. A click on the card selects it.
- Show the eye when the pointer is over its card or the eye button has keyboard focus. Keep its position as the pointer moves.
- Use a toolbar button for the eye. Show a rounded fill when the pointer is over the button.
- Keep the eye button in the focus order. Press Enter on a focused card to open its details.
- Keep the bundle selected in the list. Use the selected member's plugin model and source for the plugin details and actions.
- Focus the selected bundle after a click on the eye. Focus the Back link after keyboard activation.
- Show a Back link with the bundle name. Back restores the member list, its scroll position, and focus on the selected member.
- Keep row controls available for direct actions.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`bundle members open plugin details in the same pane and return to the list`)
- Show the plugin ID and status when the plugin model is missing. Match the other bundle cards' padding, row height, and icon size.
  [@test] ../../testSrc/com/intellij/ide/plugins/unified/UnifiedPluginsPageRealRowsTest.kt (`bundle entries without a plugin model use regular row spacing`)

## First Install Preview

- Check the installed record before querying repositories. Report the bundle as already installed when its ID exists.
- Reject a descriptor that is incompatible with the target build.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt (
    `reports installed bundles before reading repositories`
  )

- Report installed, disabled, available, or unavailable for each entry. Preserve descriptor order.
- Select available included entries by default.
- Use the bundle repository when it offers an eligible version. Otherwise, offer compatible candidates from the other configured sources.
- Prefer Marketplace for members of a Marketplace bundle. Save Marketplace as the bundle source after registration.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt (
    `shows inventory and selects missing included plugins from eligible sources`;
    `loads candidates and dependencies from a configured custom repository`
  )

- Resolve the published required dependencies for the selected entries. Include dependencies of required content modules.
- Treat `<depends>` entries as plugin ID references. Resolve installed providers by plugin ID or alias.
- Use the selected plugin version's published modules to check a module requirement.
- List each additional install once and identify a plugin that requires it. Report disabled or unavailable dependencies.
- Accept only selections that match an available entry and repository in the preview.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt (
    `resolves selected dependencies and lists additional installs once`;
    `reports unavailable and disabled dependencies and rejects invalid selections`;
    `resolves depends entries through installed plugin aliases`;
    `requires a plugin ID for a depends entry that matches a content module name`;
    `uses the module published by the planned plugin version`;
    `recognizes a module provided by a later dependency`;
    `loads candidates and dependencies from a configured custom repository`
  )

## Install and Uninstall

- Show Install Bundle for a catalog bundle and Uninstall Bundle for an installed bundle.
- For Install Bundle, prepare the included plugins and their required dependencies. Offer recommended plugins through their individual rows.
- Start the install directly if the bundle has included plugins and each is enabled or available from the bundle source. All required dependencies must be satisfied or available from that source.
- Show the review dialog if a source must change or an included plugin or required dependency is disabled or unavailable. Also show the review dialog for an empty included list.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt (
    `allows direct install when the bundle source can supply the plan`;
    `requires review when the bundle source cannot supply the plan`
  )

- Show compact rows with plugin icons, names, and available details. Place the status or proposed source on the right.
- Align checkboxes in one column to the left of the plugin icons. Let users click a plugin name to toggle its checkbox.
- Explain above the rows what needs review. Label plugins and required plugins that use an alternative source.
- Identify disabled or unavailable requirements and tell the user when the installation will skip included plugins.
- Select available included plugins by default. Offer a source picker when multiple sources can supply a plugin.
- Show repository hosts when they identify the sources. Shorten long URLs where needed and show the full URL in the tooltip.
- Update the explanation, required plugins, and unresolved requirements when the user changes the selection or a source. Confirm the plan in the same dialog.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt (`shows plugin rows and switches fallback sources by full URL`)

- Start the ordinary plugin installation operations from Install Bundle or after confirmation in the review dialog.
- Prepare selected dependencies before their dependent plugins. Preserve each selected source.
- Use the same download, Apply, and restart behavior as individual plugin installs. Show when the bundle still needs Apply.
- Show the current install state on each member card, including when the members come from different sources.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`bundle members show completed installs from different sources before Apply`)
- Reject operations when bundles are unavailable. Warn the user when the entry point can show a message.
- Send the selected plugins and their confirmed dependencies through the Plugin Manager installer.
- Register the bundle when an enabled included plugin is already installed, or when a selected plugin installs or is staged for restart.
- Report selected plugins that fail to install. Keep the bundle when another plugin qualifies it for registration.
- When the user confirms Restart IDE, apply pending bundle changes before restarting.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`Restart IDE saves the bundle after applying its member install`)

- Use the same compact rows and checkbox placement for installed members in the uninstall dialog. Hide groups with no installed members.
- Select removable included plugins by default. Leave recommended plugins clear by default.
- Show the status of members that the user cannot select. Allow an empty selection to uninstall only the bundle.
- Warn about installed plugins that depend on the selection. Update the warning when the selection changes.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt (`uninstall defaults to removable included plugins and warns about dependents`)

- Start the ordinary plugin uninstall operation for each selected plugin after confirmation. Show its uninstall state in the plugin row before Apply.
- Keep the bundle registered until Apply or OK removes its descriptor and update source. Reset and Cancel discard the pending bundle removal.
  [@test] ../../testSrc/com/intellij/ide/plugins/UnifiedPluginsPageSessionTest.kt (`bundle starts plugin install and uninstall before Apply`)

### Bundle Catalog

- The application bundle catalog sends no request before its first load request. A second request starts no second load.
- The catalog holds the installed bundles and the compatible bundles of the configured custom repositories and of the Marketplace, by bundle ID.
- An installed bundle gives the name. The first repository that lists a bundle ID gives its repository record.
- A custom repository comes before the Marketplace, so it keeps a bundle ID that both list.
- The load fails only when each source fails. The Marketplace is one source. After a failed load, the catalog holds only the installed bundles.
- Log each failed source. The other sources still give their bundles.
- Read the installed records again after an install outside the Plugins page.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleCatalogTest.kt (
    `an installed bundle gives the name and the first repository of an id gives the repository entry`
  )

### Install Outside the Plugins Page

- In the suggestion mode, plan a bundle also when it has an installed record.
- In the suggestion mode, enable each included plugin that the user disabled. Such a plugin then does not require the review dialog.
- An installed plugin loads after the install when it does not load only because the user disabled an included plugin.
  Such an included plugin does not require the review dialog, and such a required dependency is no dependency problem.
- An included plugin that is installed and does not load for another reason stays skipped, and it requires the review dialog.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallPlannerTest.kt (
    `a suggestion plans a bundle with an installed record and enables disabled included plugins`;
    `a suggestion does not enable an included plugin that the user did not disable`;
    `a suggestion counts on the plugins that it enables`
  )
- Load the descriptor and the plan under a modal progress. Show the error of the bundle install when the preparation fails.
- Take the repository of a bundle without a repository record from the update source of its install. The record of a
  repository wins over that update source.
- Give such a bundle no descriptor file, and write no installed record for it.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleInstallFlowTest.kt (
    `a bundle with only an installed record takes its repository from the update sources`;
    `a bundle with an unknown update source goes to Marketplace`;
    `the repository record gives the descriptor file and its repository`;
    `a bundle without a repository record and without an installed record fails`;
    `an installed bundle outside the suggestion mode gives no plan and no message`;
    `an incompatible bundle reports the error of the install`
  )
- Show the review dialog under the same rules as Install Bundle. A cancel installs nothing.
- Install the plan and enable the disabled included plugins with the installer of the plugin advertiser.
- Enable the disabled included plugins before the installer runs, so the installer does not ask to enable them.
  Enable only a plugin that is disabled when the install starts, and enable no plugin for a plan without a download.
- Disable these plugins again when the installer refuses the install, because the installer then enables no plugin.
- Show the error of the bundle install when the install runs and reports a failure.
- Log the reason when the install does not start. The installer then asked the user, or an administrator policy blocks it.
  [@test] ../../testSrc/com/intellij/ide/plugins/StandalonePluginBundleInstallTest.kt (
    `a plan without a plugin and without a plugin to enable starts no install`;
    `the install enables the disabled included plugins before it starts`;
    `the install undoes the early enable when the installer refuses it`;
    `a plan without a download enables no plugin before the installer runs`;
    `the install reports the failure of the installer`
  )
- After the install, check what it achieved. A plugin of the plan that arrived, a plugin that the install enabled, or an
  included plugin that already loads, each count as a result.
- Register the bundle when it has no installed record and the install achieved a result.
- Notify the user with the names of the plugins of the plan that are still absent, and of the plugins that stay disabled.
- Notify the user and register nothing when the install achieved no result.
- An enable takes effect at once, and the plugin loads only after a restart. The disabled state of the plugin tells the result.

Untested: The modal progress and the review dialog of the install outside the Plugins page, and the record of the
result of such an install.

## Verification

```shell
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleCatalogTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleDescriptorReaderTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleInstallFlowTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleInstallPlannerTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleRepositoryTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleRegistryTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleUpdateSourcesTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.StandalonePluginBundleInstallTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.UnifiedPluginBundleSourceTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.UnifiedPluginsPageFeatureTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.UnifiedPluginsPageSessionTest
```

## Open Questions

None.

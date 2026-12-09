---
name: Plugin Bundles
description: Behavior of plugin bundles in the Plugin Manager.
targets:
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptor.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptorFile.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptorReader.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleRegistry.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleRepository.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleUpdateSources.kt
  - ../../src/com/intellij/ide/plugins/RepositoryHelper.java
  - ../../src/com/intellij/ide/plugins/marketplace/MarketplaceRequests.kt
  - ../../src/com/intellij/ide/plugins/marketplace/RepositoryContentHandler.java
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleDescriptorReaderTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleRegistryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleRepositoryTest.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleUpdateSourcesTest.kt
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
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleDescriptorReaderTest.kt (
    `reads the Go bundle descriptor`;
    `validates the bundle ID pattern`;
    `defaults omitted optional fields`;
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

- The reader rejects malformed JSON, missing required fields, incorrect field types, and malformed or reversed build ranges.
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
- Report invalid bundle records with their record number. Continue reading the other records. Each plugin ID can appear once across the two entry lists.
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

- Store the configured repository URL, including its query, in local IDE settings by bundle ID.
  [@test] ../../testSrc/com/intellij/ide/plugins/PluginBundleUpdateSourcesTest.kt (`restores update sources by bundle ID`)

## Verification

```shell
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleDescriptorReaderTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleRepositoryTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleRegistryTest
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleUpdateSourcesTest
```

## Open Questions

None.

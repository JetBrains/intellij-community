---
name: Plugin Bundles
description: Behavior of plugin bundles in the Plugin Manager.
targets:
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptor.kt
  - ../../src/com/intellij/ide/plugins/PluginBundleDescriptorReader.kt
  - ../../testSrc/com/intellij/ide/plugins/PluginBundleDescriptorReaderTest.kt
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

## Verification

```shell
./community/tools/bt.cmd --module intellij.platform.ide.impl.tests --filter com.intellij.ide.plugins.PluginBundleDescriptorReaderTest
```

## Open Questions

None.

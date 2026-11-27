# pluginlayout API

The layout file of one `ij_plugin` target, `layout.json`, and the layout conventions of the `ij_plugin` rule. The
descriptor writer writes the file. The packer reads it to merge the main jar, and the collector reads it to place each
content module jar.

The crate depends on `anyhow`, `serde` and `serde_json` only. It does no file system work except `Layout::read`.
Rustdoc states each public item.

## The format

```json
{
  "version": 1,
  "descriptorModule": "intellij.vagrant",
  "contentModules": [
    {"name": "intellij.vagrant.core", "loading": "embedded", "placement": {"jar": "lib/intellij.vagrant.core.jar"}},
    {"name": "intellij.vagrant.remoteRun", "loading": "optional", "placement": {"jar": "lib/modules/intellij.vagrant.remoteRun.jar"}, "separateJar": true},
    {"name": "intellij.vagrant.legacy", "loading": "required", "placement": "mainJar"}
  ],
  "skippedModules": ["intellij.vagrant.ultimate"]
}
```

- `contentModules` keeps the order of `<content>` in the descriptor. The packer merges the `mainJar` modules in this
  order.
- `loading` is the effective rule. A `<module>` without the attribute is `optional`.
- `placement` is `{"jar": <destination>}` or `"mainJar"`. The destination is relative to the plugin directory.
- `separateJar` is present only when it is true.
- `skippedModules` is present only when it is not empty.
- `Layout::to_text` writes indented JSON with a final line end, so one layout has one text.

## The subset rule

| Refused input | Error |
| --- | --- |
| a `version` other than 1 | unsupported layout version |
| an unknown key, or a `loading` or `placement` value that the format does not have | unknown field, or unknown variant |
| a module name that is empty, `.`, `..`, or holds `/`, `\` or a control character | is not a module name that can name a jar |
| a module stated twice, in `contentModules`, in `skippedModules` or in both | is stated twice |
| a jar destination other than `lib/<module>.jar` for `embedded` and `lib/modules/<module>.jar` for the others | goes to |
| an `embedded` module that merges into the main jar | cannot merge into the main jar |
| a module that merges into the main jar with `separateJar` | has no separate jar |

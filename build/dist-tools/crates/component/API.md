# `component` API

The component contract that the collector and the composer share. Each line names one `pub` item of
`src/`, with its module path. The crate root also exports `ComponentManifest` and `ComponentEntry`.

The crate implements only the inputs that the repository produces. Every other input fails with an error that names
it. The collector writes the manifests, and the composer reads them. `intellij_dist.bzl` writes the metadata
catalogue with `json.encode`, and the collector reads it with `planfile::json::read`. The composer writes the local layout, and
`dev-home` and `dist` read it with `layout::read_layout`.

A host path is a `Path` or a `PathBuf`. A path inside a distribution is a `str` in slash form. A list of names is a
`&[S]` with `S: AsRef<str>`.

`filemeta::merge` checks a set of entries together, and `ComponentEntry::to_metadata` gives the entry of a manifest
entry. It is part of the contract.

## Errors

Every function returns `anyhow::Result`. An I/O or JSON error has the path as its context, so `{:#}` prints
`<path>: <error>`. A refusal is one message, and the reader of a manifest adds the path of the file as its context.

## JSON rules (`json`)

- `json::read(path: &Path) -> Result<T>`: reads and decodes a JSON file. The error names the file. The composer reads
  the composition spec and `product-info.json` with it, and `dev-home` reads the home spec. The tools of the plan side
  link `planfile` and not this crate, so they read through `planfile::json`.

Every reader is plain serde. A type refuses an unknown key, and a repeated key of a struct fails. A key without
`Option` or a default is required, and `null` fails for it. An `Option` key takes `null`, and an absent `Option` key
is `None`. A quoted number or boolean fails, because no producer writes one. A repeated key inside a runfiles map
keeps its last value. A Starlark dict cannot repeat a key. `serde` also reads a JSON array in place of an object, in
the field order. No producer writes such an array.

## Paths (`paths`)

- `paths::SEPARATOR: char`: the native name separator.
- `paths::host_path(value: &str) -> Result<PathBuf>`: checks the text of a host path and gives the path with native
  separators. It refuses NUL and an empty, `.` or `..` element. Bazel writes none of them.
- `paths::to_slash(value) -> Cow<str>`: changes each native separator to a slash.
- `paths::from_slash(value) -> Cow<str>`: changes each slash to a native separator.
- `paths::absolute_path(value: impl AsRef<Path>) -> Result<PathBuf>`: the absolute path of a `host_path`. A relative
  path starts at the working directory. A path that is not UTF-8 fails.

## Component manifest (`manifest`)

Only the composer reads a manifest. Every path of a manifest is ASCII after `distpath::validate_path`, so `str::cmp`
gives the order of Java `String.compareTo` for the entries and the fingerprint.

- `ComponentManifest { kind, os, arch, plugin, main_class, core_class_path, entries }`: one
  manifest. JSON states every key. `main_class` is an `Option<String>`. `plugin: bool` is true for a plugin
  component.
- `ComponentEntry`: one entry, with the JSON `type` first. `ComponentFile { relative_path, hash, executable, source,
  mode, mac_binary }` is `component-file`. JSON omits a `false` `executable`, a `None` `mode` and a `None`
  `mac_binary`. `mac_binary` is the `filemeta::macho::MacBinary` kind of the bytes, as the key `macBinary`. `Directory { relative_path,
  mode }` is `directory`, and `Symlink { relative_path, hash, symlink_target }` is `symlink`. Another type, a missing
  key and a key of another type fail.
- `ComponentEntry::relative_path() -> &str`, `type_name() -> &'static str`, `hash() -> i64` (0 for a directory),
  `executable() -> bool`: the fields that the fingerprint reads.
- `ComponentEntry::symlink(relative_path: String, symlink_target: String) -> ComponentEntry`: a `Symlink` with the
  `filemeta::hash_symlink_target` hash of its target.
- `ComponentManifest::platform_neutral() -> bool`: `os` and `arch` are empty.
- `ComponentManifest::to_json() -> Vec<u8>`: two-space indent, no trailing newline.
- `ComponentEntry::to_metadata() -> filemeta::Entry`: the inventory entry for `filemeta::merge`. A file without a
  mode gets the conventional mode.
- `manifest::conventional_mode(executable: bool) -> u32`: 0o755 or 0o644. A file without a mode has this mode.
- `manifest::read_component_manifest(path) -> Result<ComponentManifest>`: decodes and applies `validate_manifest`.
  The collector and the composer run in one build, so a manifest has no version.
- `manifest::validate_manifest(manifest) -> Result<()>`: checks `validate_entry_mode` for each entry. Each `core_class_path` value must be a `component-file` entry of the same manifest.
- `manifest::write_component_manifest(path, manifest) -> Result<()>`: writes the `to_json` bytes and creates the
  parent directory.
- `manifest::validate_entry_mode(entry) -> Result<()>`: the value rules of the Kotlin `validateDevBuildEntryMode`. A
  directory mode is at most 0o777. A file with a mode has the executable flag of that mode.
- `manifest::logical_component_mode(mode: u32) -> u32`: maps `0o444` to `0o644` and `0o555` to `0o755`. It keeps
  every other mode.

## Plugin classpath (`plugin_classpath`)

The collector writes and checks the record of each plugin component. The composer joins the records into this file.

- `plugin_classpath::PLUGIN_CLASSPATH: &str`: `plugins/plugin-classpath.txt`.
- `plugin_classpath::FORMAT_VERSION: u8`: 3, the first byte of the file.
- `plugin_classpath::read_file(data: &[u8]) -> Result<Vec<Record>>`: the records of a complete file.
- `Record { plugin_directory: &str, descriptor: &str, jars: Vec<&str> }`: the record of one plugin.
- `Reader::new(data)`: reads a part of the file. `prefix()` gives the product descriptor, `record()` gives one record,
  and `finish()` fails when a byte is left.

## Core classpath (`classpath`)

- `classpath::order_core_classpath_entries(entries) -> Vec<String>`: the leading jars in a fixed order, then bytewise
  order. For an ASCII jar name, this is the Java order on every platform.
- `classpath::core_classpath_text(entries) -> String`: the entries joined by `\n`, without a trailing newline.

## Local layout (`layout`)

- `layout::LOCAL_LAYOUT_FILE`: `local-layout.json`.
- `layout::LOCAL_LAYOUT_VERSION: u32`: 1.
- `layout::CORE_CLASSPATH_FILE`: `core-classpath.txt`.
- `layout::FINGERPRINT_FILE`: `fingerprint.txt`.
- `LocalLayout { version: u32, files: Vec<LocalLayoutFile>, metadata: Vec<String> }`: the layout. `metadata` names the
  files that the composer writes beside the layout.
- `LocalLayoutFile { path, runfile, symlink_target, executable, mode, hash, kind }`: one file, which is a runfile, a
  symbolic link or a directory. `runfile` and `symlink_target` are `Option<String>`, `mode` is an `Option<u32>`, `hash`
  is an `Option<i64>`, and `kind` is an `Option<LocalFileKind>`. `serde_json` writes every key of the first five,
  `null` included, `hash` only for a runfile, and `kind` only for a directory. `hash` is the content hash of the
  component entry, so `dev-home` keys the file of a generation without reading it.
- `LocalFileKind { Directory }`: the JSON `kind`, which is `directory`.
- `LocalLayoutFile::is_directory() -> bool`: `kind` is `Directory`.
- `layout::read_layout(path: &Path) -> Result<LocalLayout>`: reads and decodes a layout file. The error names the file.
  A layout of another version fails with its version.

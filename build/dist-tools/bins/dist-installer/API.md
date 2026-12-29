# dist-installer

This tool runs installer validation checks and self-contained distribution primitives. Bazel checks installer exports. JPS checks distribution homes and calls the published facade.

## Supported subset

- Run one command per process.
- Use `--key=value` for values and `--flag` for flags.
- `junk-files` checks the root path and its entries for `__MACOSX` and `.DS_Store`, in any ASCII case. It does not
  follow symbolic links.
- `native-signatures` reads each loose file and each `.jar` or `.egg` file below the root. It does not follow symbolic links and
  does not open a jar inside a jar. A loose file is a problem when `nativesig::home_kind` gives it a kind (Mach-O,
  `*.exe`, `*.dll`, or `bin/**/*.ps1`) and `nativesig::state` gives `Unsigned` or refuses it. Below a `*.framework/`
  directory, only a loose Mach-O file has a kind. A jar entry is a problem when `nativesig::kind` gives it a kind and
  `nativesig::state` gives `Unsigned` or refuses it. The check reads only the head first, and the whole file or entry
  only when `nativesig::may_have_home_kind` / `nativesig::may_have_kind` accepts the head. It skips `.class` files and
  entries.
- `archive-signatures` finds a macOS binary without a signature in an archive that the installer build does not sign. The
  content decides the format: a zip, or a gzip file with a tar inside. The check opens nested archives. It leaves out the
  direct entries of a `.jar` or an `.egg` file below the root, which `native-signatures` checks, and each Windows file.
  A file that does not open as an archive passes. It does not open `xz`, `zstd`, `7z` and `bzip2` files.
- `check-class-files` checks `.class`, `.jar`, and `.zip` files below a directory. It follows symbolic links and reads
  nested archives.
- Each `--rules` value names one JSON file. The files are read in order.
- A rule file may have only `versions`, `forbiddenSubPaths`, and `forbiddenSubPathExceptions` fields.
- `versions` maps relative path prefixes to Java versions. The empty prefix is the default. An empty version ignores
  classes under its prefix.
- `forbiddenSubPaths` lists class-path substrings to refuse. `forbiddenSubPathExceptions` lists path prefixes that
  exempt class files.
- `plugin-repository-xml` reads a JSON specification (`--spec=<file>`) with `buildNumber`, `plugins`, and optional
  `bundles` or `bundlesFile` + `bundleAssetsDir`, and writes `plugins.xml` and `bundles/<id>.json` into `--dir=<dir>`.
- `blockmap` writes `<zip>.blockmap.zip` and `<zip>.hash.json` beside each `--file=<zip>`.
- `help-plugin` writes the offline help plugin archive `--out=<file>` from `--product-name` or `--application-info`,
  `--build-number` or `--build-number-file`, `--main-jar` (jar or classes directory), optional `--lib-jar`, and help
  resource directories (`--topics`, `--search`, optional `--images`, optional `--zh-cn-topics` and `--zh-cn-search`).
- `keymap-plugins` writes the six keymap plugin archives into `--out=<dir>` from the `<keymap>.xml` files in
  `--keymaps=<dir>` and `--build-number=<value>`.
- `sign-native-jar` signs unsigned macOS and Windows binaries of `--library=<jar>` or `--candidates=<zip>` with
  `--sign-client`, `--sign-options`, and `--sign-credentials`, and writes either an overlay zip (`--overlay=<zip>`) or a
  signed jar (`--out=<jar>`, with `--library`).
  - `--kinds=all|mac|windows` selects which binary kinds are signed (default `all`; JPS passes `--kinds=mac`).
  - By default, each file written by the signing client is verified with `nativesig::state` and must report `Signed`.
    Pass `--allow-unsigned` only for legacy development-mode runs.
  - `--out=<jar>` preserves the exact entry set, entry order, and compression methods of the input jar (no package
    index is added). It writes to a temporary sibling file and renames it into place, so in-place `--out=<library>` is
    safe. When `--out` is a symbolic link, the rename replaces the link with a regular file and leaves the link target
    unchanged.
  - `--overlay=<zip>` refuses a path that resolves to the same file as `--library` or `--candidates`.
  - `--cache-dir=<dir>` enables a content-addressed single-flight disk cache for `--overlay` runs (cannot be combined
    with `--out`). The key hashes the format version, input mode, input archive bytes, signing options bytes (including
    entitlements content), `--kinds`, and signature verification mode. Concurrent callers for the same key coordinate
    through `<key>.lock` so only one caller runs the signing client; failed runs leave no cached `<key>.zip`.
- `sign-uninstaller` moves `--target=<file>` into `--work-dir=<dir>` as `Uninstall.exe`, signs it with
  `--sign-client=<exe>` (with transient-error retries), copies the signed file to `--copy-out=<file>`, and restores it
  to `--target`.
  - Accepts either `--sign-options=<file>` or `--content-type=<mime>` with repeatable `--extension=<k=v>`.
  - `--sign-credentials=<file>` is optional; when omitted, `--sign-client` inherits the environment of the process.
- `searchable-options --spec=<file>` injects searchable options into the jars of a JPS distribution in place. The spec is a
  JSON array of `{ "jar": "...", "entries": [{ "name": "...", "file": "..." }] }`.
- `installer-jars` writes the jars of a Bazel installer with their late content into `--out`:
  - It reads the runtime module repository layout, and it takes each jar from a `--base` tree, else from the home.
  - With `--options`, each jar gets the options that `JarPackager` gives it.
  - The main jar of each bundled plugin gets the version and the range of its published zip. The facts come from the line
    `<main module>\t<version suffix>\t<range>` of `--plugin-stamps`, from `--build-number-file` and from
    `--compatible-build-range`.
  - The core plugin and the built-in help plugin get no version. A plugin that the layout does not name keeps its version.
  - Both commands write a fresh `__index__`, and every other entry keeps its bytes.
- `plugin-versions` checks that each bundled plugin of an installer states the version and the range that `installer-jars`
  stamps. It reads the records of `plugins/plugin-classpath.txt` and opens no jar.
- `tar-gz` packs one or more `--dir=<dir>` directories under `--root=<name>` into a deterministic POSIX `.tar.gz` archive (`--out=<file>`) with `--mtime=<seconds>` and parallel gzip compression. Preserves Unix owner-execute bits and marks files matching `--exec-glob=<glob>` as `0755`.
- `zip-dir` packs either one or more `--dir=<dir>` directories (optionally under `--root=<prefix>`) or a JSON manifest (`--spec=<file>`) into a deterministic `.zip` archive (`--out=<file>`) using a bounded-memory parallel sliding window, with optional `--store` (level 0) or `--compression-level=<0-9>` (default 6) and `--mtime=<seconds>`. Already-compressed extensions (such as `.gz`, `.xz`, `.zst`, `.png`, `.jpg`, `.webp`, `.woff2`, `.br`) are stored uncompressed; `.jar` files remain eligible for deflate.
  - In `--dir` mode, it follows symbolic links and writes linked files and directories as regular files, failing on broken or cyclic symbolic links.
  - In `--spec` mode, it reads a JSON array of `{ "archiveName": "...", "sourceFile": "..." | "symlinkTarget": "...", "unixMode": <optional int> }` entries, preserving symbolic links (`S_IFLNK | 0o777` by default) and explicit or inferred Unix permissions.
- `nsis` builds a Windows NSIS `.exe` installer (`--out=<file>`) from one or more `--dir=<dir>` directories using parallel LZMA compression (`LZMA_PRESET = 4`, skipping already-compressed extensions and deflated `.zip` files while keeping `.jar` files compressed). Accepts `--nsis-dir`, `--nsis-conf-dir`, optional `--community-dir`, `--image`, optional `--custom-nsi`, `--application-info` or explicit `--manufacturer`/`--full-name`/`--major-version`/`--minor-version` (plus optional `--product-version`/`--is-eap`), `--build-number` or `--build-number-file`, `--mtime`, `--arch`, `--base-file-name`, `--product-code`, optional `--log-dir`, optional `--uninstaller-out`, and optional uninstaller signing (`--uninstaller-sign-client` with `--sign-options` or `--content-type`/`--extension` and optional `--sign-credentials`).
- `check-nsis-zip` verifies that the files embedded in `--exe=<file>` are byte-identical to `--zip=<file>` (excluding NSIS-only `$PLUGINSDIR`, `bin/Uninstall.exe`, and `bin/Uninstall.exe.nsis`), writing an optional empty `--out=<file>` stamp when the check passes.
- `check-archive` validates `--archive=<file>` (`.tar.gz`, `.tgz`, `.zip`, `.sit`, or `.jar`) in one pass.
  - Optional `--root=<prefix>` strips a leading archive root before path checks.
  - Optional `--product-info-path=<rel>` reads `product-info.json` and checks `svgIconPath`, `launcherPath`, `javaExecutablePath`, `vmOptionsFilePath`, and native library directories in `additionalJvmArguments`. Pass `--is-language-server` to allow an absent `svgIconPath`.
  - Repeatable `--exec-glob=<glob>` checks that each matching file has the Unix owner-execute bit.
  - The JSON report returns `entries`, `matchedExecFiles`, `unmatchedPatterns`, and optional `productInfoJson`. Unmatched globs do not fail the command.
- `unzip` extracts a `.zip` or `.sit` archive (`--archive=<file>`) into `--out=<dir>` in parallel. Optional `--strip-prefix=<prefix>` removes a leading directory prefix. It restores symbolic links and POSIX permissions and refuses path traversal.
- `untar` extracts a `.tar.gz` archive (`--archive=<file>`) into `--out=<dir>`. It accepts optional `--strip-prefix=<prefix>` or `--strip-components=<n>`, restores symbolic links and POSIX permissions, and refuses path traversal.
- `sign-home` signs unsigned and forced native binaries in place across one or more `--dir=<dir>` roots.
  - `--kinds=mac` scans loose Mach-O files and `.jar`/`.egg`/`.zip` archives. `--kinds=windows` scans loose `.exe`/`.dll` files and `bin/**/*.ps1`, except below a `*.framework/` directory.
  - Repeatable `--force-path=<path>` re-signs matching files or directories inside `--dir` even when already signed. It also signs the Windows files of a framework.
  - Unique candidates are deduplicated by SHA-256 and signed in parallel with retries and optional `--cache-dir=<dir>`.
  - Rewritten files are replaced atomically, preserve original Unix permissions, and apply optional `--mtime=<seconds>`. Signed outputs must pass `nativesig::state` unless `--allow-unsigned` is set.
- `cross-platform-zip` reads a JSON specification (`--spec=<file>`) and writes a deterministic cross-platform portable `.zip` archive to `--out=<file>`.
  - The spec names `platforms` (`os`, `arch`, `dir`), `executableName`, optional `executableName64`, `productCode`, `fullProductName`, `distAllDir`, `crossPlatformPluginsDir`, `crossPlatformPluginDirNames`, `extraFiles`, `productInfoJson`, `canonicalizeSharedNativeFiles`, `distExecutableGlobs`, `pluginExecutableGlobs`, `compressionLevel`, and `mtime`.
  - It applies shared `bin/` and root filters, CLion non-conflicting `bin/` directories, Rider `tools/` filtering, shared native canonicalization, and byte or signed-jar deduplication.
- `--out=<file>` is optional on the five check commands. When `--out` is given, the check writes an empty output file
  only after it passes.
- `--format=text|json` is optional and defaults to `text`. With `--format=json`, the command writes one JSON object to
  stdout with `"ok": true|false` and `"command": "<name>"` (plus command-specific fields on success, or `"error"` and
  `"problems"` on failure), including on argument and usage errors. An unsupported `--format` value is reported as text
  on stderr. It exits with `0` when `ok` is `true` and `1` when `ok` is `false`.

## Known differences from legacy JPS `PluginRepositoryXmlGenerator.kt`

`plugin-repository-xml` shares its implementation with `crates/pluginrepo` and has these accepted differences from the
legacy Kotlin generator:

- Bundle inputs are validated strictly: `name`, `vendor`, and `description` must be nonblank, and plugin IDs across
  `included` and `recommended` must be distinct and nonblank.
- `bundles/<id>.json` serializes bundle fields before `version`, `since`, and `until` (same JSON object semantics,
  different key order).
- There is no special-case exemption for nameless `com.intellij.appcode.*` or
  `com.intellij.mobile.AppleGradlePluginGenerator` plugins.
- Every XML value is escaped, `<version>` is omitted when absent instead of writing `null`, `<dependencies><plugin>`
  entries without `id` are skipped instead of writing `null`, and non-ASCII characters in `download-url` are
  UTF-8 percent-encoded.

## Refusals

| Input | Refused by | Result |
|---|---|---|
| No command, an unknown command, a positional argument, an unknown option, or an option in the wrong form | command dispatch or `cli` | The error names the command or argument. |
| Missing `--dir`, missing `--rules`, an empty `--out`, an unsupported `--format`, or an unsupported `--kinds` | command dispatch | The command prints its usage (or JSON error when `--format=json`). |
| Missing `--spec`, `--dir`, `--file`, `--keymaps`, `--main-jar`, `--topics`, `--search`, `--out`, `--target`, `--copy-out`, `--work-dir`, `--sign-client`, `--sign-options`, `--content-type`, or `--sign-credentials` | command dispatch | The command prints its usage (or JSON error when `--format=json`). |
| Mutually exclusive options (`--application-info`/`--product-name`, `--build-number`/`--build-number-file`, `--library`/`--candidates`, `--overlay`/`--out`, `--candidates` with `--out`, `--cache-dir` with `--out`, `--sign-options` with `--content-type` or `--extension`, unpaired `--zh-cn-*`) | command dispatch | The error names the conflicting options. |
| A rule file that is not valid JSON or has an unknown field | `check-class-files` | The error names the rule file. |
| One version prefix in more than one rule file | `check-class-files` | The error names both files and the prefix. |
| An invalid Java version, a class version above its rule, or a version rule that matches no class | `check-class-files` | The error names the rule or class path. |
| An invalid class file, a damaged archive, or a class path with a forbidden sub-path | `check-class-files` | The error names the file or class path. |
| A root that is not a directory, a jar that is not a ZIP archive, or an entry that cannot be read | `native-signatures` | The error names the path. |
| A loose file or jar entry that is a macOS, Windows or `bin/**/*.ps1` file without a signature, or a signable file that `nativesig` refuses | `native-signatures` | The error lists each loose file as `<path>` and each jar entry as `<jar>!/<entry>`, sorted, relative to the root. A refused entry has the reason. |
| A macOS binary without a signature, or one that `nativesig` refuses, in a zip or a tar.gz | `archive-signatures` | The error lists each binary as `<archive>!/<nested archive>!/<entry>`, sorted, relative to the root. A refused binary has the reason. |
| A root that is not a directory, or an archive that opens but has an entry that cannot be read | `archive-signatures` | The error names the path. |
| A root or entry named `__MACOSX` or `.DS_Store`, in any ASCII case | `junk-files` | The error lists every matching path. |
| Invalid JSON spec, empty `buildNumber`, missing `pluginXml`/`pluginXmlFile`, missing zip, or invalid bundle definition | `plugin-repository-xml` | The error names the offending path or field. |
| Missing or unreadable archive file | `blockmap` | The error names the archive path. |
| Empty `--build-number-file`, invalid `ApplicationInfo.xml`, or directory name mismatch with `--expected-directory` | `help-plugin` | The error names the file or mismatched name. |
| Missing `<keymap>.xml` file or `--build-number` without a dot | `keymap-plugins` | The error names the missing file or invalid build number. |
| `--overlay` resolving to the same file as `--library` or `--candidates`, signing client failure, or unsigned client output (without `--allow-unsigned`) | `sign-native-jar` | The error names the path or entry and leaves the input untouched. |
| Invalid `--extension`, missing `--target`, or signing client failure | `sign-uninstaller` | The error names the offending option or client exit status; on signing failure `--target` is already moved away and `--copy-out` is not written. |
| Duplicate jar paths in `--spec`, or an entry already present in a target jar | `searchable-options` | The error names the jar or the entry. |
| A bundled plugin without a line in `--plugin-stamps`, without a main jar or without a descriptor, two base trees with one path, or an entry already present in a jar | `installer-jars` | The error names the plugin, the jar or the path. |
| A bundled plugin with another version or range, without a line in `--plugin-stamps` or without a record | `plugin-versions` | The error lists each plugin with its version and the expected version. |
| Invalid `--root`, missing or non-directory `--dir`, invalid `--exec-glob`, non-numeric `--mtime`, or invalid `--compression-level` | `tar-gz`, `zip-dir` | The error names the offending option or path. |
| A broken or cyclic symbolic link inside `--dir`, or malformed/duplicate `--spec` entry | `zip-dir` | The error names the directory, link path, or offending spec entry. |
| Missing/invalid NSIS inputs, invalid `--arch`, conflicting `--application-info`/`--build-number`/`--sign-options` flags, or `makensis` failure | `nsis` | The error names the offending option or `makensis` status. |
| Missing, extra, or differing files between `--exe` and `--zip` | `check-nsis-zip` | The error lists files present only in ZIP, only in EXE, or with different content. |
| Unsupported archive extension, missing `product-info.json` path, invalid `--exec-glob`, or missing owner-execute bit | `check-archive` | The error lists every missing path and non-executable match. |
| Path traversal (`..` or absolute path), conflicting `--strip-prefix`/`--strip-components`, or damaged archive | `unzip`, `untar` | The error names the archive or offending entry path. |
| Unsupported `--kinds`, missing signing flags, signing client failure, or unsigned output without `--allow-unsigned` | `sign-home` | The error names the offending option, file, or archive entry. |
| Invalid JSON spec, missing required platform (`windows_x64`, `darwin_aarch64`, `linux_x64`), duplicate entry, or conflicting file content across platforms | `cross-platform-zip` | The error names the offending platform, option, or path. |

The command does not create its output file when a check fails. Bazel also removes action outputs before it runs the command.
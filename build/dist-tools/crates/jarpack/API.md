# jarpack API

The packer core behind `PackContentModuleJar`. It merges source jars and single files into one STORED jar with a
generated `__index__`. It also plans the native files of one library. The output bytes are frozen. The six
golden digests in `src/tests/golden.rs` hold them.

The public items are at the crate root, except the items of `jarpack::nativelib`, `jarpack::reader` and
`jarpack::writer`. Rustdoc states each signature. The packer binary writes the inventory of a spec. The descriptor
writer reads the declared library jars with `reader::Jar`.

## Supported subset

The crate takes only the inputs that a producer writes. The producers are `pack_jar` in `content_module_jar.bzl`, which
`content_module_jar`, `dist_platform_jar` and `dev_plugin` call, the source trees of `dev_plugin_remainder.bzl`, and the
plan files through pluginpack. Each other input fails with an error that names it.

| Input | Accepted | Refused |
| --- | --- | --- |
| `keep-manifest=`, `merge-entities=`, `reject-native-entries=` | `true` | `false` and every other value |
| `source-manifest=` | no value. No producer writes a manifest policy into a flag file. | every value, as an unknown option |
| `jar-name=` | no value. Every producer writes a jar under its distribution name. | every value, as an unknown option |
| A flag-file path | a path without a `.` or `..` component | a path with one. The recipe checks compare the paths as they are written. |
| `output=` | one line, before every other line | a second line. One action packs one jar. |
| `file=<entry name>=<path>` | a nonempty name and path. A source tree of `dev_plugin_remainder.bzl` writes one per file. | no `=` after the name, or an empty part |
| `trace-file=` | one path that no other output and no input of the recipe names | a second line, or a path that collides |
| A source path | a nonempty path | an empty path |
| The module manifests of one jar | one. A manifest with only the attributes the build rules write does not count. | a second one. The refusal names the jar and both sources. |
| The `Boot-Class-Path` main attribute of a module manifest | the file name of the jar, or no attribute | every other value. The refusal names the jar, the source and the value. |
| A module manifest | UTF-8 text | other bytes |
| `META-INF/listOfEntities.txt` with `merge_entities` | UTF-8 text | other bytes |
| A native entry in `nativelib::select` | ASCII | other names. The family match folds ASCII case only. |
| `native-lib=` | one nonempty line | an empty value or a second line. `native-tree=` and `native-variant=` are unknown options: the native files tool writes the files of a platform. |
| `rename=<rule>=<entry>=<target>`, `skip=<rule>=<entry>` | right after a `library=` line or another rule line, with no empty part and no `=` in a part | a rule after any other line, an empty part, or a part with `=` |
| An entry rule | a library source, an entry that one jar of its rule has, a new name, a skipped directory that ends with `/` and holds an entry of one jar of its rule | a module source, a natives jar, a rule that renames to the same name, a rule that renames a directory, two rules of one entry of one jar, a rule under the directory of another rule of the same jar, and a rule whose entry no jar of the rule has |
| `main-jar-layout=`, `merge-candidate=<module>=<path>`, `unused-inputs-list=` | one layout, candidates with distinct modules, one unused inputs list | a candidate or a list without a layout, a second layout or list, a module named twice, a natives jar, and a list that is an input or another output |

The packer writes no directory record, and it refuses `directory-entries=` as an unknown option. A directory of a
non-class file is an index row of `__index__`.

The types state the rest of the grammar. A `Source` is a `Jar` with an `EntryFilter`, a `File` with an entry name, or
`Bytes` with an entry name and the bytes in memory, so a jar without a filter or a patch of a jar cannot occur. A flag
file cannot state `Bytes`. Only the remainder packer gives this source, for the entries of a layout archive. A
`NativeSpec` is the reservation alone, so a jar cannot depend on a platform. The types replace a run-time check of these mixes.

## Manifests

A jar keeps the manifest of its module. The `META-INF/MANIFEST.MF` of a `module=` source survives the merge, whatever
`keep-manifest=` and the `ManifestMode` of the source say. A library source and a file source keep their manifest by
their `ManifestMode`, and by `keep-manifest=` when they have none. A producer writes `keep-manifest=true` when a library
is the one meaningful source of the jar, and never for a module output. pluginpack gives `ManifestMode::Drop` to each module source of a jar with two sources, and the
module manifest survives all the same. A file source is never a module manifest, so the two manifest refusals do not
apply to it. No entry changes its content in the merge.

The rules_kotlin backend assembles every module output with singlejar, which writes a manifest into each jar:
`Manifest-Version`, `Created-By`, and the two build-graph attributes `Target-Label` and `Injecting-Rule-Kind`. A module
manifest that has a build-graph attribute and no main attribute beyond those four states nothing about the module, so
it is no module manifest: the merge drops it and does not count it. A module that states its own manifest gets its
attributes merged into that manifest, and the result is a module manifest with the build-graph attributes in it. A
module output of the JPS backend carries a manifest only when the module states one, so the rule changes nothing there.

A module manifest with a `Boot-Class-Path` must name the jar, `MergeSpec::jar_name()`. That is the file name of the
output, because every producer writes a jar under the name it has in the distribution. The name is not in the bytes of
the jar. It is also the `jar` tag of the `pack jar` span and the start of the duplicate line.

The `Boot-Class-Path` check reads the main section of the manifest, up to the first empty line. A line that starts with
a space continues the line before it. The attribute name matches without regard to ASCII case, as the JAR specification
states.

## Packing

- The packer packs one spec in two steps. It calls `spec.pack(&options)` first, and it writes the inventory of the
  spec second when the spec names a metadata file. The `pack jar` span holds the first step, and its
  `inventory packing output` child span holds the second.
- The caller creates the parent of the jar before the pack. The packer creates it with `filemeta::create_dir_all_0755`. pluginpack reserves each destination of its stage before the merge, so the
  parent exists. A missing parent fails at the create call of the jar with `<path>: <io::Error>`.
- `MergeSpec::pack` prints nothing. The line `duplicate_line(&spec.jar_name(), &report.duplicates)` is
  `<jar>: N duplicate entries, first source wins: a, b`, with at most 10 names, and it has no line end. The packer
  writes it to the `duplicateReport` tag of the `pack jar` span, and the count to the `duplicates` tag. A successful
  pack prints nothing. After a failed inventory, the packer prints the line to stderr and then the error.
- A `patch=` source replaces the first later entry of its name, and that entry is no duplicate. A second later entry
  of the name is a duplicate.
- `MergeSpec` and `MergeReport` are `Send + Sync`, so a caller can pack many specs on parallel threads.
- The merge hashes the bytes of the jar as they go to the file. So `MergeReport::content_hash` is the
  `xxh3::hash_file` value of the jar, and the packer does not read the jar again for its inventory. The hasher sits
  between the write buffer and the file, so the buffer stays in front of the file.

## Recipes

`parse_flag_file` returns a `FlagFile`: the `MergeSpec` of the `output=` line, and the `trace-file=` destination of the
run. `trace-file=` is a line of the recipe, because a packing action passes no other argument.

With `validate_entry_names`, the merge checks the name of each entry with `distpath::validate_entry_name` and keeps
its text. `plan` checks the path of each native file the same way.

`resolve_path` joins a relative value to `base_dir` and keeps an absolute one. It refuses a value with a `.` or `..`
component, because the recipe checks compare the paths as they are written. The parser applies it to every path of a
recipe, the `trace-file=` path included.

`EntryFilter::ModuleOutput` is `module_output_name_filter`, and `EntryFilter::Library` is `library_name_filter`. The
plan contract of pluginpack names the same two filters. A source has no entry overrides, because the reservation
claims its names inside the merge.

## Entry rules

An `EntryRule` of `MergeSpec::entry_rules` is one rule of `packed_deps_entry_renaming` of `ij_plugin_module` on one
library source. The entry filter of the source judges the name in the source jar, so a legal notice that the library
filter drops ships under no name. A rule renames or skips an entry that the filter keeps.
A rule whose entry ends with `/` is a directory rule. It skips each entry under that directory, and it renames nothing.
A rule of a group of jars has one `id` on each jar of the group. The merge refuses an `id` whose entry no jar of the
group has, as `LibraryEntryRenaming.checkAllRulesApplied` does. A group spans the jars of one recipe, so a rule on the
separate `packed_deps` jars of a descriptor module must find its entry in each jar. That is stricter than `ij_plugin`.

## Library overlays

A `LibraryOverlay` of `MergeSpec::library_overlays` is the archive of the signed native entries of one library source,
which the native files tool writes in the action `SignNativeFiles`. Each overlay entry replaces the bytes of the entry of
the same name of that library jar. The entry keeps its place and the rules of its source. The merge refuses an overlay
entry that the library jar does not hold, an overlay of a module output, two overlays of one source, and an
overlay of the native library of the natives mode, whose native tree holds the signed files.

## Main jars

`FlagFile::main_jar` states the merge of the main jar of a plugin. The candidates are no sources of the spec. The packer
reads the layout file of the plugin with the `pluginlayout` crate, appends a `module=` source for each content module
that the layout merges, in the order of the layout, and writes the other candidates to the unused inputs list. Each line
of the list is the path as the recipe writes it.

## Natives

`jarpack::nativelib` holds the native-library selection rules of `nativeLib.kt`. The OS of an entry is a `platform::Os`,
and its architecture is a `NativeArch`: a target `platform::Arch`, or universal. A target platform is a
`platform::Platform`, so the module has no platform check.

`native_entries` gives the native entries of a library jar: the names that `library_name_filter` keeps and
`nativelib::is_native_entry` accepts, in central-directory order, each once. The reservation claims these names, and
the native files tool plans from them, so the two agree on the set.

`plan` is a pure function. It takes the library name, the native entries and a `Target`, one `platform::Platform` or
`All`, and gives each `NativeFile`: the entry, its path below the tree root and its mode. The mode is 0755 for a POSIX
file without an extension and 0644 for all other files. The agents of `async-profiler` go into every plan. `plan`
refuses a path that `distpath::validate_entry_name` refuses and two entries of one path, before the caller writes a
file. The crate writes no tree: the native files tool owns the IO.

## Low level

The reader and the writer are written by hand, because a crate would break the frozen bytes. The `zip` crate keys the
records of a source jar by name. So it drops the second record of a name, and the merge must report that record. A general zip
writer writes the version, the flags and the times that the distribution jar keeps at zero.

`Writer::close` consumes the writer and returns the underlying writer and the size of the jar. After a failed call the
state of the writer is not defined, so the caller drops it. A writer dropped before `close` discards its buffer. So a
failed merge leaves no plausible tail in the output file.

## Errors

Every function that can fail returns `anyhow::Result`. A refusal is one message. It states the broken rule, or it
names the refused input. The merge adds the path of a source or of the jar as context, so `{:#}` prints
`<context>: <error>`.

An I/O error has the path as its context and reads `<path>: <io::Error>`, for example `x.jar: No such file or directory
(os error 2)`. No gate reads the text.
`downcast_ref::<io::Error>()` gives the `io::ErrorKind`.

A `Writer` does not know the path of its output, so its I/O error has no path. The merge adds the jar path to an I/O
error of the writer, for example `intellij.example.jar: No space left on device (os error 28)`. A refusal of the writer names its entry or its limit, and the
merge keeps it as it is. Another caller of `Writer` adds the path itself.

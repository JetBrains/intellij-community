# dist-installer

This tool runs three validation checks. Bazel checks installer exports. JPS checks distribution homes.

## Supported subset

- Run one command per process.
- Use `--key=value` for values and `--flag` for flags.
- `junk-files` checks the root path and its entries for `__MACOSX` and `.DS_Store`, in any ASCII case. It does not
  follow symbolic links.
- `native-signatures` reads each `.jar` file below the root. It does not follow symbolic links and does not open a jar
  inside a jar. An entry is a problem when `nativesig` gives it a kind and the state `Unsigned`, or when `nativesig`
  refuses it. The check reads only the head of each entry, and the whole entry only when `nativesig::may_have_kind`
  accepts the head. It skips `.class` entries.
- `check-class-files` checks `.class`, `.jar`, and `.zip` files below a directory. It follows symbolic links and reads
  nested archives.
- Each `--rules` value names one JSON file. The files are read in order.
- A rule file may have only `versions`, `forbiddenSubPaths`, and `forbiddenSubPathExceptions` fields.
- `versions` maps relative path prefixes to Java versions. The empty prefix is the default. An empty version ignores
  classes under its prefix.
- `forbiddenSubPaths` lists class-path substrings to refuse. `forbiddenSubPathExceptions` lists path prefixes that
  exempt class files.
- Each command writes an empty output file only after its check passes.

## Refusals

| Input | Refused by | Result |
|---|---|---|
| No command, an unknown command, a positional argument, an unknown option, or an option in the wrong form | command dispatch or `cli` | The error names the command or argument. |
| Missing `--dir` or `--out`, or missing `--rules` | command dispatch | The command prints its usage. |
| A rule file that is not valid JSON or has an unknown field | `check-class-files` | The error names the rule file. |
| One version prefix in more than one rule file | `check-class-files` | The error names both files and the prefix. |
| An invalid Java version, a class version above its rule, or a version rule that matches no class | `check-class-files` | The error names the rule or class path. |
| An invalid class file, a damaged archive, or a class path with a forbidden sub-path | `check-class-files` | The error names the file or class path. |
| A root that is not a directory, a jar that is not a ZIP archive, or an entry that cannot be read | `native-signatures` | The error names the path. |
| A jar entry that is a macOS or a Windows binary without a signature, or a signable entry that `nativesig` refuses | `native-signatures` | The error lists each entry as `<jar>!/<entry>`, sorted, with the jar relative to the root. A refused entry has the reason. |
| A root or entry named `__MACOSX` or `.DS_Store`, in any ASCII case | `junk-files` | The error lists every matching path. |

The command does not create its output file when a check fails. Bazel also removes action outputs before it runs the command.
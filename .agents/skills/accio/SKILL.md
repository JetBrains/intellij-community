---
name: accio
description: Search code with accio.cmd instead of grep, rg or find.
---

# Accio

Below, `accio` is `./community/tools/accio.cmd` in the monorepo and `./tools/accio.cmd` in a community checkout.

Pick by what you hold. Batch independent names or queries with the same command and options in one invocation:

- **A change to make, described in words** (a bug to fix, a feature to add; not a question about the code): `accio context 'the change as written, then the identifiers the task names' --bodies 5` first: candidate locations, with source and related uses and tests where available; then the lookups below only for what it did not show.
- **A name from the task** (class, function, member): `accio symbol Name --source-lines` prints the declaration with its body (a long function's first 30 lines; `all` for the whole); several at once: `accio symbol A B --source-lines`. A short file comes whole; otherwise the body names the file's imports and the same-file declarations it uses.
- **Text the code contains**: `accio locate 'text' --scope dir/`; a small answer shows the lines around each hit; several texts in one call: `accio locate 'a' 'b'`. Alternatives: `accio locate 'a|b' --mode regex`, never `a\|b`.
- **A file name you know only in part**: `accio files 'Service*'`; quote globs. A file whose path you know needs no lookup: `accio locate 'text' --scope path/File.kt` shows its lines around each hit.
- **A behaviour, with no name, text or path to go on**: `accio locate 'how does X happen' --mode semantic`, a full question; ranked leads, inspect the relevant one and stop. To plan an edit at a known place: `accio context 'change X' --scope dir/`.
- **Changing or deleting a declaration**: `accio references Name` for every use, labelled; `accio implementations Type` for subtypes. Structural leads, not compiler proofs.

An answer is bounded: read it whole, never through `head`. Trust an `exact` or `structural`, `complete` answer within its reported coverage and stop; narrow with `--scope` rather than a second search. `heuristic` or `unknown`: a ranked lead, not an answer. `complete; 50 shown`: every hit counted, 50 listed; `--count` counts per file. `partial`: narrow `--scope` or raise `--limit`. `match=similar`: the name matched ignoring case. At zero hits or `unavailable`, the note and separate `alternatives` explain the miss; alternatives are not matches in the requested scope. An error is not evidence of absence.

The rest: `accio trace Name` and `accio impact Name` walk the call graph, `accio tests Name` the tests that reach it, `accio unused --scope dir/` lists dead-code candidates; `accio <command> --help` has every flag. `--scope` takes directories, quoted globs (`'*.kt'`, `'!**/generated/**'`) or files, repeatable; `--no-tests` drops tests; `--project <dir>` a dependency's sources, git or not; `--format json` for parsing.

## In this repository

- accio indexes the files that git tracks, dot-directories such as `.agents/` included.
- A `--scope` that names a git-ignored file or a directory under it is read from the working tree, for example `--scope out/air/`. A directory outside the repository is read from disk.
- For dead code, use `accio unused` with the `duplicate-and-dead-code` skill.

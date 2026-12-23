---
name: duplicate-and-dead-code
description: Find semantic copies and dead code before a plan or a review.
---

# Duplicate and dead code

Each tool gives candidates, not a proof. Read each candidate before you act on it.

## The tools

| Tool | What it finds | Use |
|---|---|---|
| `accio duplicates --match exact` | a copied text (Type-1) | the gate of an area |
| `accio duplicates --match renamed` | a copy with renamed names and other literals (Type-2) | burn-down |
| `accio duplicates --match gapped` | a copy with a statement inserted, removed or rewritten | the copy lint |
| `accio duplicates --match similar` | two functions that share 70 % of their tokens (Type-3) | the copy lint |
| `accio locate '<question>' --mode semantic`, `accio context '<task>'` | the code of a behaviour or a task | the owner check |
| `accio trace <Name> --direction callers`, `accio references <Name>` | the callers and every use of a name | the owner check, dead code |
| `accio unused --scope <dir>/` | declarations, bundle keys and image variants used nowhere | dead code |

Each kind of `--match` also lists the stricter kinds. `accio duplicates --help` says what each kind is and what accio
leaves out. A file-name glob narrows a scope to a language: `--scope <dir>/ --scope '*.kt'`. An area with
`code_gates` in its `BUILD.bazel` has a `code-gates.json`, whose `duplicateScopes` and `duplicateLanguages` give the
scope of its gate. It runs its gates with `./community/tools/code-gates.cmd <area>`, for example `plugins/air`, with no
lock of Bazel:

- With no flag, it checks the clones and the clone markers.
- `--check` checks the rules of `code-rules.toml` of the area, for example the length of each Rust test file.
- `--changed` runs both checks on the change of the checkout. Run it before a commit.
- `--unused` runs the dead-code gate.

## Before a plan: the owner check

Do this for each responsibility that the plan adds: a mapping, a policy, a parser, a cache, a lifecycle step.

1. `accio locate '<a full question about the behaviour>' --mode semantic --scope <area>/`. On a miss, ask again in
   other words.
2. `accio context '<the task in words>' --scope <area>/`. Name the task by the nouns of the domain, not by a role word
   such as "mapper".
3. `accio references <ResultType> --scope <area>/ --no-tests --files`. A private function that builds the type is an
   owner too.
4. For a V1 or V2 change, find the other version: `accio files '<Prefix>V1*'`, `accio files '<Prefix>V2*'`.
5. `accio trace <Name> --direction callers` for each candidate, then read it. A call site marked `?` (`:57?`) fits
   more than one overload: read it.
6. For each owner that the plan extends, read the first guard of its entry point and the body of each gate in that
   guard. A gate whose body is a literal (`fun isFeatureEnabled() = false`) makes the owner gated off. A registry key
   that is off by default makes it gated. `accio trace` and `accio unused` can mark an entry point that exits under a
   gate with a literal body as `gated off`. Without the mark, they count a gated caller as a use, so only the body of
   the gate tells.

The plan then has an **Existing owners** line for each owner, in this form:
`<owner> — live: <caller path> | gated: <gate> — extend | move | new (<why the owner does not fit>)`. Do not extend a
gated-off owner: move its live parts out, or write new code. When the check finds nothing, the line names the queries.

## Before a review: the copy lint

The copy lint is a report, not a gate. Run it after the exact gate of the area passes, when the area has one. Give
the touched directories and the directories of their owners: the scan compares only the files under the scopes it
gets.

```bash
accio duplicates --scope <touched-dir>/ --scope <owner-dir>/ --match similar --changed --base <base>
```

`--changed` keeps the classes with a place on a line that the change since `<base>` touched. The other places of a
class show where the copy came from. `diverged` lists the copies that the change edited at some places and not at the
others: an edit that may have missed a copy.

- Read each `similar` class: it is a likeness, not a proven copy. Most `similar` pairs below a few statements are two
  functions of one shape.
- A class in one file whose places are one line apart is a table, not a copy.
- A class that the change did not touch is a lead. Report it and do not fix it.
- A class that you keep needs a reason in the review: two sides that no shared module can hold, or a wire DTO and its
  model.

## Dead code

`accio unused --scope <dir>/ --limit 1000` gives the candidates. The `note` of the answer
explains each mark, and `accio unused --help` says what the scan leaves out and cannot see.

- A `(generated)` icon field: delete its SVG and generate the icon class again with the `icons` guide of the `swing-ui` skill. First
  search the SVG file name over the whole repository. A `SKILL.md` can name it as an icon, and then the fix is an
  `icon-robots.txt` skip.
- A `(published)` candidate is a published API. Keep it unless its owner decides otherwise.
- An area can keep a guide of the candidates that stay, for example `plugins/air/docs/guides/dead-code-guide.md`. Read
  it before the triage, and add each candidate that you keep.

To delete a candidate, prove it with `accio locate '<name>'` without `--scope`. Then delete it, the tests that test
only it, the imports that only it needed, and the KDoc links to it. Delete a dead key from the English bundle only.
The translations under `localization/` belong to the localization team. Run the tests of the area, and run
`accio unused` again.

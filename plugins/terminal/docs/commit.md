# Before a commit

Do these steps before each commit and each amend of a Terminal change.

## The checks

| Check | Command |
| --- | --- |
| The tests of the change | `./community/tools/bt.cmd --module <module> --filter <FQN>`. [Tests](../AGENTS.md#tests) names the test modules. |
| The docs gate | [The docs gate](../openspec/README.md#the-docs-gate) says when and how. |
| No new clone, for a change of Kotlin or Java | `./community/tools/code-gates.cmd community/plugins/terminal --changed`. In an Ultimate checkout, also `./community/tools/code-gates.cmd plugins/terminal --changed`. See [No new clone](#no-new-clone). |

## No new clone

- Each command reads only the change under the directory that it names. The change is the diff from the merge base
  of `HEAD` and the local `master`, and each file that git does not track. `--base <commit>` names another start.
- The Ultimate command also scans the community part, so it finds an Ultimate copy of community code. No command
  reads a change of `remote-dev/terminal` or `remote-dev/cwm-guest/plugins/terminal`.
- The check fails on each clone with a line of your change, also on an older clone. Remove that clone or mark it.
  The check without `--changed` lists all the older clones. Leave the clones that your change does not touch.
- Remove a clone by an extraction. Do not rename or reorder code to hide a clone.
- A copy that must stay gets the line comment `// jscpd:ignore-start <reason>` before it and `// jscpd:ignore-end`
  after it. The reason has at least three words, and it names the other copy and why the copy stays. Mark one copy.
  The check also checks the markers. These reasons are allowed:
  - One copy is in the New Terminal or the Classic terminal, and it goes away with that implementation. Mark that
    copy.
  - A test states its expected value in full, and a helper would hide the expectation.
  - A model and its RPC DTO are two types.
  - No module that both copies can load can hold the code.
- The check runs `accio duplicates --match exact`. The `code-gates.json` in `community/plugins/terminal` and in
  `plugins/terminal` configures it: `duplicateScopes` and `duplicateLanguages`.

## The commit message

- The subject follows the `commits` skill, with the subsystem `terminal`. A production change should always have a ticket.
  Such change always has the subject `[terminal] <ticket ID> <subject>`. 
  A non-production change without a ticket, such as a test, docs or setup change, has the subject `<label> terminal: <subject>`,
  with a label of the skill.
- The body follows the `commits` skill. It holds the story of the task, see [After a task](../openspec/README.md#after-a-task).
- [The work of a task](../openspec/README.md#the-work-of-a-task) says which commit holds the archive of an OpenSpec
  change.

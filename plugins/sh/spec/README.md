# Shell Script Specifications

These specifications define how the Shell Script plugin finds, creates, and runs Shell Script run configurations.

- [Shell File Run Configuration Association](./shell-file-run-configuration-association.spec.md) defines the gutter actions of a `.sh` file: eligibility, the interpreter, the association rules, the lifecycle, and the Modify Run Configuration dialog.
- [Shebang File Run Configuration Association](./shebang-file-run-configuration-association.spec.md) defines the same behavior for a file of another language with a shebang, such as a `.py` file. It also lists the differences from the design.
- [Windows Batch File Run Configuration](./windows-batch-file-run-configuration.spec.md) defines the gutter actions of a `.bat` or `.cmd` file on Windows: the current behavior, a minimal command line that leaves the interpretation to cmd, and the known correctness issues.
- [Air Chat Code Block Run Configuration](./air-chat-code-block-run-configuration.spec.md) defines how **Run in Terminal** on a shell code block of an Air chat creates and reuses a command configuration: the shell, the association rules, the name, and the changes.
- [Markdown Code Block Run Configuration](./markdown-code-block-run-configuration.spec.md) defines how a run of a shell code block in a Markdown file finds or creates a command configuration: the working directory, the terminal tab, the shell, the association rules, the name, and the changes.
- [Markdown Code Block Line Run Configuration](./markdown-code-block-line-run-configuration.spec.md) defines how a command from one line of a block runs.
- [Shared Shell Script Run Configuration Rules](./shared-run-configuration.spec.md) defines the rules that all configuration sources share, such as the buttons of the configuration editor. It also lists the known bugs of the shared run code and the known differences between its run paths.

## Local Format

Each specification has YAML frontmatter with `name`, `description`, and `targets`.
Its H1 matches `name`. It also has a `Status:` line.

Put a `[@test]` link next to the behavior that it verifies. Write the test names in parentheses, in backticks, and separate them with semicolons:

```text
[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`first test`; `second test`)
```

Write `Untested` when no test covers the behavior.

Only a test file names a specification in a backlink comment. A product source file has no backlink. Put the comment after the `package` line, before the imports:

```kotlin
// @spec plugins/sh/spec/shell-file-run-configuration-association.spec.md
```

The backlink path starts at the community root. The test file must be in the `targets` of the specification.

When the IDE differs from the design on purpose, the specification describes both in words and gives the reason.
Do not name an internal design issue, a prototype step, or an approval.

## Rules

Specifications describe implemented behavior only. Keep a future design in the plan, not in a specification.

Update the owning specification in the same changelist as a behavior change.

Report existing drift and suggest a separate repair. Do not include that repair in the active commit.

A new specification needs an entry in `ShSpecReferencesTest`, with its required sections.

## Reference Check

`ShSpecReferencesTest` checks the frontmatter, the required sections, the targets, the `[@test]` links and their test names, the Markdown links, and the backlinks.
Run it from the repository root:

```shell
./community/tools/bt.cmd @community//plugins/sh/core:tests_test --filter com.intellij.sh.ShSpecReferencesTest
```

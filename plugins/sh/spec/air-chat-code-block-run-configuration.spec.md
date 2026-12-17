---
name: Air Chat Code Block Run Configuration
description: How Run in Terminal on a shell code block of an Air chat creates and reuses a Shell Script run configuration.
style: plain-1
targets:
  - ../core/src/com/intellij/sh/run/ShCommandShell.kt
  - ../core/src/com/intellij/sh/run/ShCommandTitleUtil.kt
  - ../core/src/com/intellij/sh/run/ShRunConfigurationStarterApi.kt
  - ../core/tests/com/intellij/sh/run/ShCommandShellTest.kt
  - ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterApiImpl.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterImpl.kt
---

# Air Chat Code Block Run Configuration

Status: Active
Date: 2026-12-16

## Summary

**Run in Terminal** on a shell code block of an Air chat runs the block in a new terminal tab.
The IDE also finds or creates a temporary Shell Script run configuration for the run, and the Run widget selects it.
The user can then run the same command again from the run configuration list.

## Scope

This specification covers shell code blocks in Air chat messages.
For `.sh` files, see [Shell File Run Configuration Association](shell-file-run-configuration-association.spec.md).
For the buttons of the configuration editor, see [Shared Shell Script Run Configuration Rules](shared-run-configuration.spec.md#edit-configurations).
The UX-3913 design does not show Air chat code blocks.

## Eligibility

- The IDE must load the Shell Script plugin to give the run a configuration. The block still runs when the plugin is disabled.
  Untested
- The chat must map the fence language to Shell Script, for example `bash`. For another language, the chat does not show **Run in Terminal**.
  Untested
- The block must contain text other than whitespace. For a blank block, the IDE creates no configuration.
  Untested
- The new terminal tab must give a start directory. Without it, the block runs, and the IDE creates no configuration.
  Untested
- The call to the backend must succeed. On a failure, the IDE writes a warning to the log, and the block still runs.
  Untested

The tests in this specification call the configuration API. The action of the Air chat is Untested. The Air plugin must test it.

## Shell

The configuration runs the block text as a command, not as a script file.
The IDE takes the shell from the new terminal tab. The fence language does not select the shell.

| Shell of the tab | Shell of the configuration | Tests |
| --- | --- | --- |
| `bash`, `sh`, or `zsh` | The same shell | [@test] ../core/tests/com/intellij/sh/run/ShCommandShellTest.kt (`bash, sh and zsh give the same shell`); [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another shell gets its own configuration`) |
| Another shell, such as `fish` | Empty. The run uses the default shell. | [@test] ../core/tests/com/intellij/sh/run/ShCommandShellTest.kt (`another shell gives the default shell`); [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command from a tab of another shell gets an empty shell and runs in the default shell of the terminal`) |

## Association Rules

A Shell Script configuration matches the run when all these conditions hold:

- The IDE created the configuration for a code block. A configuration that the user created by hand does not match.
- The command is the exact block text.
- The shell is the shell of the new tab.
- The working directory is the start directory of the new tab, as the project environment names it.
- The configuration runs in the terminal, has the default environment, and has no enabled before-run task.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (
  `a command gets one temporary configuration with the name, and a second run reuses it`;
  `a command does not reuse a matching configuration that it did not create`;
  `another command of the same file gets a unique name`;
  `the API of the frontend adds the command configuration to the project of the id`;
  `the same command in another shell gets its own configuration`;
  `the same command in another working directory gets its own configuration`;
  `a command configuration runs in the terminal without the environment and the before-run tasks of the template`;
  `a command does not reuse its configuration with a changed run in the terminal, environment or before-run task`
)

The name, the chat message, and the chat session are not part of the match. A Markdown code block also matches by name, so the same command in two Markdown files gets two configurations.
So the same block in two chat sessions uses one configuration when the shell and the directory also match.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`matching code block requests reuse one configuration through the frontend API`)

## Name

The name comes from the first line of the block that is not blank.
The IDE trims the line and joins its words with one space.
The name keeps whole words up to 20 characters. When the next word does not fit, the name stops before it and ends with `…`.
When the first word alone is longer than 20 characters, the name holds its first 20 characters and `…`.
The lines after the first line do not change the name.
A block with no text gets the name `RunMarkdown`. The IDE creates no configuration for such a block.

| Block | Name | Tests |
| --- | --- | --- |
| `npm test` | `npm test` | [@test] ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt (`a short line gives its words`) |
| `./gradlew test --tests MyTest` | `./gradlew test…` | [@test] ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt (`a long line stops before the first word that does not fit`) |
| `/Users/me/project/scripts/build.sh` | `/Users/me/project/sc…` | [@test] ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt (`a long first word gives its first characters`) |
| `./gradlew test --tests MyTest`, then `echo done` | `./gradlew test…` | [@test] ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt (`a cut line followed by more lines ends with one ellipsis`) |
| `npm test`, then a blank line | `npm test` | [@test] ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt (`blank lines after the first line add nothing`) |
| `npm install`, then `npm test` | `npm install` | [@test] ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt (`a non-empty line after the first line does not change the title`) |
| `# Build the app`, then `make` | `# Build the app` | [@test] ../core/tests/com/intellij/sh/run/ShCommandTitleUtilTest.kt (`a comment on the first line gives the title`) |

Two different blocks can get the same name, for example `./gradlew test --tests A` and `./gradlew test --tests B`.
The second configuration then gets a numbered name, for example `./gradlew test… (1)`.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`another command of the same file gets a unique name`)

## Run Configuration Lifecycle

The example uses a `bash` block with the command `npm test`. The new terminal tab runs `zsh` in `/project`.

| Step | Configuration match | Result | Tests |
| --- | --- | --- | --- |
| Run the block for the first time. | No match. | The IDE creates a temporary configuration `npm test` with the command `npm test`, the shell `zsh`, and the directory `/project`. The Run widget selects it. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets one temporary configuration with the name, and a second run reuses it`) |
| Run the same block again. | A configuration matches. | The IDE uses the matching configuration and creates no other configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets one temporary configuration with the name, and a second run reuses it`) |
| Run the same block from another chat session. | A configuration matches. | The IDE uses the matching configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`matching code block requests reuse one configuration through the frontend API`). The chat action is Untested. The Air plugin must test it. |
| Set the terminal shell to `bash`, then run the block. | No match. The shell changed. | The IDE creates a temporary configuration `npm test (1)`. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another shell gets its own configuration`) |

When the user runs the configuration from the run configuration list, the IDE uses the command, the shell, and the directory stored in that configuration.

## Modify Run Configuration Dialog

The chat has no **Modify Run Configuration** action.
The user changes a chat configuration in **Edit Configurations**. See the [shared configuration editor rules](shared-run-configuration.spec.md#edit-configurations) for the buttons.

## Changes to Chat Blocks and Configurations

| What changed | Association | Result on the next Run in Terminal | Tests |
| --- | --- | --- | --- |
| Run a block with another command. | The command changed. | The IDE uses or creates a configuration for the new command. The old configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`another command of the same file gets a unique name`) |
| Run a block with the same text from another message or chat session. | The configuration still matches. | The IDE uses the same configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`matching code block requests reuse one configuration through the frontend API`). The chat action is Untested. The Air plugin must test it. |
| Run a block with the same text and another Shell Script fence language. | The configuration still matches. The fence language is not part of the match. | The IDE uses the same configuration while the shell of the tab stays the same. | Untested. The Air plugin must test the chat action. Backend reuse: [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`matching code block requests reuse one configuration through the frontend API`). |
| Change the terminal shell. | The configuration stops matching when the shell of the configuration changes. | The IDE uses or creates a configuration for the new shell. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another shell gets its own configuration`) |
| Change the start directory of the terminal. | The configuration stops matching. | The IDE uses or creates a configuration for the new directory. The old configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the same command in another working directory gets its own configuration`) |
| Rename the configuration. | The configuration still matches. The name is not part of the match. | The IDE uses the renamed configuration and keeps its name. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a chat command reuses its renamed configuration`) |
| Change the environment, enable a before-run task, or turn off the run in the terminal. | The configuration stops matching. | The IDE creates a configuration. The edited configuration stays in the list. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command does not reuse its configuration with a changed run in the terminal, environment or before-run task`) |
| Change the working directory or the shell of the configuration. | The configuration matches runs with the new values and stops matching runs with the old values. A shell other than `bash`, `sh`, or `zsh` matches no run. | A run with the new values uses the edited configuration. A run with the old values creates a configuration. A run from the list uses the edited values. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command from the old directory does not reuse its configuration with an edited directory`; `a command from the new directory reuses its configuration with an edited directory, and a run uses the new directory`; `a command configuration with a shell that no terminal tab gives matches no run`) |
| Change the command, or switch to script file mode. | The configuration stops matching. | The IDE uses or creates a configuration with the current block text. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a code block gets a new configuration after a command or run kind change`) |
| Remove the configuration. | The association ends. | The IDE creates a temporary configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a command gets a new temporary configuration after a removal of its saved configuration`) |

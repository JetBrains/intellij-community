---
name: Windows Batch File Run Configuration
description: How the IDE runs a .bat or .cmd file on Windows from the gutter through a Shell Script run configuration with cmd.
style: plain-1
targets:
  - ../core/src/com/intellij/sh/run/ShBatchFile.kt
  - ../core/src/com/intellij/sh/run/ShRunFileAction.kt
  - ../core/src/com/intellij/sh/run/ShRunLineMarkerContributor.java
  - ../core/src/com/intellij/sh/run/ShRunner.java
  - ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt
  - ../core/tests/com/intellij/sh/run/ShRunLineMarkerTest.kt
  - ../execution/src/com/intellij/sh/run/ShRunConfiguration.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationProducer.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationProfileState.java
  - ../execution/src/com/intellij/sh/run/ShRunConfigurationStarterImpl.kt
  - ../terminal/frontend/src/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunner.kt
  - ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt
  - ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt
  - ../terminal/src/com/intellij/sh/run/terminal/ShTerminalRunTopic.kt
  - ../terminal/src/com/intellij/sh/run/terminal/ShTerminalRunner.kt
---

# Windows Batch File Run Configuration

Status: Draft
Date: 2026-12-21

## Summary

On Windows, a `.bat` or `.cmd` file gets the same gutter actions as a `.sh` file: **Run** and **Modify Run Configuration**.

Both actions use a Shell Script run configuration with the Windows command interpreter (`cmd.exe`) as the default interpreter.

IJPL-265462 asks for this: "Support cmd and bat on Windows, with a possible extension to PowerShell if we see demand."

The run uses a minimal baseline: the IDE starts `cmd.exe /c call <script path> <script options>` with the standard platform mechanisms for command-line construction, without additional CMD-specific validation, quoting, or escaping. CMD interprets the resulting command line according to its own rules, and the IDE does not guarantee literal preservation of script arguments. See [Command Line](#command-line) and [Known Security and Correctness Issues](#known-security-and-correctness-issues).

## Scope

This specification covers `.bat` and `.cmd` files when the IDE host, the file, and the run use a Windows environment. See [Project in WSL](#project-in-wsl).
For `.sh` files, see [Shell File Run Configuration Association](shell-file-run-configuration-association.spec.md).
For files with a shebang, see [Shebang File Run Configuration Association](shebang-file-run-configuration-association.spec.md).

A batch file runs in the Terminal tool window as a dedicated process, without an intermediate shell.
Batch files are executed by CMD, so launching them through another shell, such as PowerShell, adds an unnecessary layer of command interpretation with different quoting and escaping rules.
Starting CMD directly avoids this additional layer and makes execution independent of the user's default terminal shell.

The specification describes the current behavior. The [known security and correctness issues](#known-security-and-correctness-issues) are recorded behavior, not requirements, and the [open questions](#open-questions) stay open.

### Verification

`ShBatchFileTerminalProcessTest` verifies actual batch file execution on Windows using the same process startup mechanism as the Terminal tool window.

A test batch file records the received arguments, environment variables, and working directory, allowing the tests to verify their values.

These tests run only on Windows and do not open the Terminal tool window. They verify process execution, not terminal UI behavior.

### Non-Goals

- A run of a `.ps1` file. The issue keeps it for later demand.
- A run of a batch file when the IDE host or the backend does not run Windows.
- A run of a batch file in a Linux environment, such as WSL. The IDE does not convert WSL paths and does not move the run to Windows. See [Project in WSL](#project-in-wsl).
- A shell between the IDE and cmd. The IDE does not type the command into an interactive shell, also as a fallback.
- The reuse or the replacement of a terminal tab. See [Terminal Tab Lifecycle](#terminal-tab-lifecycle).
- A UNC working directory for CMD. The IDE does not map a network drive, does not change the registry, and does not read the `DisableUNCCheck` setting of CMD. See [Working Directory](#working-directory).

## Eligibility

- The file name ends with `.bat` or `.cmd`, in any letter case. The IDE does not read the file content, and the file needs no shebang.
  A file that only contains `.bat` or `.cmd` in its name, such as `script.bat.txt`, gets no gutter icon.
  [@test] ../core/tests/com/intellij/sh/run/ShRunLineMarkerTest.kt (`testRunMarkerForBatchFile`; `testRunMarkerForCmdFileAndUpperCaseExtensions`; `testNoRunMarkerForFileThatOnlyContainsBatchExtension`)
- The IDE process runs on Windows. On macOS and Linux, a `.bat` file gets no gutter icon.
  [@test] ../core/tests/com/intellij/sh/run/ShRunLineMarkerTest.kt (`testRunMarkerForBatchFile`; `testNoRunMarkerForBatchFileOutsideWindows`)
- The file uses a Windows environment. This is the environment of the file, or of the project for a local file. See [Project in WSL](#project-in-wsl).
  So a batch file in WSL, and a local batch file in a WSL project, get no gutter icon, no **Run** or **Modify Run Configuration**, and no configuration from the context menu or the gutter. A `.sh` file keeps its actions there.
  The rule reads only the descriptor of the environment, so it does not start the environment.
  [@test] ../core/tests/com/intellij/sh/run/ShRunLineMarkerTest.kt (`testNoRunMarkerForBatchFileInProjectOfLinuxEnvironment`)
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`in a project with a Linux environment, Run and Modify are hidden for a batch file and stay for a shell file`)
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`in a project with a Linux environment, the gutter and the context menu create no configuration for a batch file`)
- The gutter icon goes on the first element of the file. So the file has one icon, on its first line.
  [@test] ../core/tests/com/intellij/sh/run/ShRunLineMarkerTest.kt (`testRunMarkerOfBatchFileIsOnFirstLineOnly`)
- In remote development, the OS of the backend counts, not the OS of the frontend.
  On a Windows backend, the backend gives the gutter icon with **Run** and **Modify Run Configuration**. The frontend gives no icon of its own. A Linux backend gives no icon.
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`on the backend of remote development, the gutter actions of a Windows batch file are available`)
  [@test] ../core/tests/com/intellij/sh/run/ShRunLineMarkerTest.kt (`testBackendOfRemoteDevelopmentShowsRunMarkerForBatchFile`; `testFrontendOfRemoteDevelopmentGivesNoRunMarkerOfItsOwn`)
  The tests fake the product mode. No test starts a frontend on another operating system.
- The gutter menu has **Run** and **Modify Run Configuration**.
  [@test] ../core/tests/com/intellij/sh/run/ShRunLineMarkerTest.kt (`testBatchFileGutterPopupHasRunAndModifyRunConfiguration`)
- The file must exist on disk. For a file in memory, the IDE hides the gutter icon, **Run**, and **Modify Run Configuration**. It also creates no configuration.
  A `.sh` file and a file with a shebang follow the same rule.
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a file in memory gets no gutter icon, no gutter actions, and no configuration`)
- For an untrusted file, the IDE still shows the gutter icon, but its menu has no **Run** and no **Modify Run Configuration**.
  Untested for a batch file. A test covers a file with a shebang:
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`the gutter actions are hidden for an untrusted file of another language`)
- No language plugin may claim the file through `ShRunnerAdditionalCondition`.
  Untested for a batch file. A test covers a file with a shebang:
  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`the gutter actions are hidden for a file of another language that a language plugin claims`)

## Interpreter

When the IDE creates a run configuration for a Windows batch file, it uses the `ComSpec` environment variable of the IDE process to determine the default interpreter.

`ComSpec` normally contains the absolute path to the Windows command interpreter (`cmd.exe`). If the variable is missing or blank, the IDE falls back to the absolute path of `cmd.exe` in the `System32` directory of `SystemRoot`. A bare name would make Windows search the directory of the IDE and its current directory before `System32`.

The default interpreter option is `/c`, which tells CMD to execute the script and terminate.

| `ComSpec` | Interpreter | Options | Tests |
| --- | --- | --- | --- |
| The absolute path of cmd, such as `C:\WINDOWS\system32\cmd.exe` | The value of `ComSpec` | `/c` | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the gutter interpreter is the trimmed ComSpec, or the absolute cmd exe of SystemRoot when ComSpec is missing or blank`) |
| Not set | `cmd.exe` in the `System32` directory of `SystemRoot`, or of `C:\Windows` when `SystemRoot` is not set | `/c` | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the gutter interpreter is the trimmed ComSpec, or the absolute cmd exe of SystemRoot when ComSpec is missing or blank`); [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a Windows batch file gets a cmd configuration, and a second run reuses it`) |
| An empty string | The same as when `ComSpec` is not set | `/c` | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the gutter interpreter is the trimmed ComSpec, or the absolute cmd exe of SystemRoot when ComSpec is missing or blank`) |
| Only spaces | The same as when `ComSpec` is not set | `/c` | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the gutter interpreter is the trimmed ComSpec, or the absolute cmd exe of SystemRoot when ComSpec is missing or blank`) |
| A path with leading or trailing whitespace | The trimmed value of `ComSpec` | `/c` | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the gutter interpreter is the trimmed ComSpec, or the absolute cmd exe of SystemRoot when ComSpec is missing or blank`) |

The parameterized test gives each value of `ComSpec` to `cmdInterpreter`, and it checks the interpreter and the command of the batch file.
The gutter, the context menu, and a run without a configuration use the same interpreter.
The test does not change the environment of the IDE process.
The Bazel test environment does not provide `ComSpec`. Therefore, the starter test verifies only the fallback behavior when `ComSpec` is missing.

### Interpreter Settings

The user can change the interpreter and its options in the run configuration.

The IDE splits the interpreter options with `ParametersListUtil.parse`, as for a `.sh` file, and adds no CMD-specific validation. See [Command Line](#command-line) for each processing step.
The interpreter options decide whether and how CMD runs the script. For example, the script runs when the last option is `/c` or `/k`. The IDE does not check this.
[@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the interpreter options of cmd pass as they are, and call follows them`)

| Interpreter | Options | Result | Tests |
| --- | --- | --- | --- |
| Absolute path to CMD | `/c` | The script runs, and CMD ends with the exit code of the script. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a batch file in a directory with a space or a parenthesis runs in its working directory`) |
| `cmd.exe`, `cmd`, or `CMD.EXE` | `/c` | The same result. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`the bare name of cmd runs the batch file`) |
| CMD | Switches of CMD that end with `/c`, such as `/d /c` or `/D /S /C` | The same result. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`several interpreter options run the batch file when c is the last one`) |
| CMD | `/v:on /c` or `/v:off /c` | The script runs and keeps its own delayed expansion. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a batch file runs with v on or v off, and keeps its own delayed expansion`) |
| CMD | `/k` | The script runs. CMD stays open and waits for input. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`with the k option, cmd runs the batch file and then stays until the process ends`) |
| CMD | Options with a command, such as `/c echo x &` | CMD runs the command of the options. See [Known Security and Correctness Issues](#known-security-and-correctness-issues). | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - a command in the interpreter options runs`) |
| Empty | Any | The IDE uses the default interpreter with `/c` and ignores the configured interpreter options. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`an empty interpreter runs the batch file with cmd and does not start another command`); [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`an empty interpreter runs the script with cmd and its c option, and ignores the interpreter options`) |
| Another interpreter | Any | The interpreter gets its options, the script path, and the script options, without `call`. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a custom interpreter gets its options, the script path, and the script options`); [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`another interpreter gets the script path and the script options without call`) |

## Script Path and Script Options

### Command Line

For CMD, the process is the interpreter, the interpreter options, the word `call`, the script path, and the script options:

```
<interpreter> <interpreter options> call <script path> <script options>
```

`batchProcessCommand` in `ShBatchFile.kt` builds this list. The terminal, the Run tool window, a before-run task, and the gutter without a configuration use the same list.
CMD is an interpreter with the file name `cmd` or `cmd.exe`, in any letter case, or an empty interpreter.

> The IDE uses the standard platform mechanisms for command-line construction without additional CMD-specific validation, quoting, or escaping.
>
> CMD interprets the resulting command line according to its own rules. The IDE does not guarantee literal preservation of script arguments.

The text of the configuration goes through these steps before the script gets its arguments:

| Step | Who | What happens | Evidence |
| --- | --- | --- | --- |
| 1. Splitting | The IDE | [`ParametersListUtil.parse(String)`](../../../platform/util/src/com/intellij/util/execution/ParametersListUtil.java) splits the interpreter options and the script options into arguments, as for a `.sh` file. It splits at whitespace outside double quotes. | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`cmd with the c option calls the script and passes the script options without quotes for cmd`) |
| 2. Grouping quotes | The IDE | The same parsing removes the double quotes that group an argument, such as `"a b"`. A backslash-escaped quote, such as `a\"b`, becomes a quote in the argument. So the quotes of the configuration do not reach CMD as written. | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the script path and the script options reach cmd without a check, a quote, or an escape`) |
| 3. Script path | The IDE | The script path gets backslashes, because a configuration stores it with slashes. | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`a script path with slashes gets backslashes`) |
| 4. Default interpreter | The IDE | An empty interpreter gives the [default interpreter](#interpreter) with `/c`. The interpreter options of the configuration then do not count. | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`an empty interpreter runs the script with cmd and its c option, and ignores the interpreter options`) |
| 5. `call` | The IDE | For CMD, the IDE puts the word `call` before the script path. See [Why `call`](#why-call). | [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`the interpreter options of cmd pass as they are, and call follows them`) |
| 6. IDE macros | The platform, only in the Run tool window and in a before-run task | `ParametersList` expands a `${NAME}` macro in each argument. The Terminal does not. See [IDE Macros](#ide-macros). | See [IDE Macros](#ide-macros). |
| 7. Command line | The platform | `CommandLineUtil.toCommandLine` joins the list into one Windows command line. It puts quotes around an argument with a space, a tab, or one of the characters `*?[]{}~()'`, and writes an empty argument as `""`. It writes a quote in an argument as `\"`, doubles the backslashes before a quote and at the end of the argument, and then puts the argument in quotes. These are the conventions of the C runtime of Windows, not of CMD. After the bare names `cmd` and `cmd.exe`, `CommandLineUtil` also applies its own CMD rules. Both the Run tool window (`GeneralCommandLine`) and the local process of the Terminal (`EelLocalExecApi`) use this method. | Code reading of `CommandLineUtil` and `EelLocalExecApi`. The command lines in the table below are checked by [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`cmd with the c option calls the script and passes the script options without quotes for cmd`; `an empty script option stays an argument`). The effect of the CMD rules after a bare name is not verified for special characters. |
| 8. Interpretation | CMD | CMD reads the command line by its own rules. See [CMD Interprets Its Command Line](#cmd-interprets-its-command-line). | See [Known Security and Correctness Issues](#known-security-and-correctness-issues). |

| Configuration | Command line of the process |
| --- | --- |
| Script `C:\work\run.bat`, no options | `C:\WINDOWS\system32\cmd.exe /c call C:\work\run.bat` |
| Script `C:\Program Files (x86)\tool\build.cmd`, options `--fast "a b" x&y` | `C:\WINDOWS\system32\cmd.exe /c call "C:\Program Files (x86)\tool\build.cmd" --fast "a b" x&y` |
| Options `a "" b` | `... /c call C:\work\run.bat a "" b` |

[@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`cmd with the c option calls the script and passes the script options without quotes for cmd`; `a script path with slashes gets backslashes`; `an empty script option stays an argument`; `the script path and the script options reach cmd without a check, a quote, or an escape`)
[@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`cmd gets the interpreter options, call, the script path, and the script options`)

### CMD Interprets Its Command Line

CMD reads the command line from step 7 by its own rules before the script gets the arguments. These rules cover the special characters, the expansion of `%NAME%` and `!NAME!`, the quotes, the carets, the argument delimiters, and the command operators such as `&`, `|`, `<`, and `>`.
The IDE does not try to keep the text of an argument or to stop this interpretation.
So the script gets an argument as CMD gives it. For example, the script option `%NAME%` gives the value of the variable, and the script option `x&cd.>injected.txt` gives `x` and runs `cd.>injected.txt` as another command.
[Alternative Approaches and Trade-offs](#alternative-approaches-and-trade-offs) describes the reading of CMD in short.
See [Known Security and Correctness Issues](#known-security-and-correctness-issues) for each known effect.

The script reads an argument with `%1` or `%~1`. `%~1` removes the quotes around the argument.

### Why `call`

`cmd /?` describes how `/c` and `/k` treat quotes in the text after them:

1. CMD keeps the quotes when all these conditions hold: no `/s` switch, exactly two quotes, no special character `&<>()@^|` between them, at least one whitespace character between them, and the text between them is the name of an executable file.
2. Otherwise, when the first character of the text is a quote, CMD removes this quote and the last quote of the line, and keeps the text after the last quote.

So the removal depends on the first character, on the number of quotes, on the characters between them, and on whether the quoted text names an executable file. `/s` turns off rule 1, so the removal then depends only on the first character.

Without `call`, the command line `cmd.exe /c "C:\a b\run.bat" "x y"` starts with a quote and has four quotes. CMD removes the first and the last quote and reports that `C:\a` is not a command.
With `call`, the text after `/c` starts with `call`, not with a quote, so rule 2 removes no quote, and the script runs with its arguments.
Verified with a direct start of CMD on Windows 10.0.26300. No automated test runs CMD without `call`.

`call` makes CMD read the command a second time. This reading has side effects. A caret in quotes doubles, and a value of a variable is expanded once more. [Side Effects of `call`](#side-effects-of-call) lists the confirmed ones. The list is not necessarily complete.

#### Alternative Approaches and Trade-offs

`call` is not the only way to start a batch file through CMD. It is the current choice because it is simple and fits the existing Terminal API.
This section compares it with other approaches. It does not choose a long-term solution. See [Open Questions](#open-questions).

How CMD reads a command, in short:

1. CMD replaces `%NAME%` with the value of the variable. This happens before CMD looks at quotes and carets, so the quotes and operators in the value count in step 2.
2. CMD splits the text into commands at `&`, `|`, `<`, and `>`, and removes the carets that escape a character. A quote turns a quoted region on or off, and in a quoted region these characters are text. Outside a quoted region, a caret also escapes a quote (`^"`), so that quote does not start a region. In a quoted region, a caret is text, so the next quote always ends the region. A backslash is not an escape for CMD: the `\"` that the platform writes for a quote in an argument is a backslash and a quote that ends the region. This was verified with a direct start of CMD, see [Platform Command-Line Construction Issues](#platform-command-line-construction-issues).
3. With delayed expansion (`/v:on`), CMD replaces `!NAME!`. This happens after step 2, so without `call` an operator in the value is text. This was verified with a direct start of CMD, see [Standard CMD Behavior](#standard-cmd-behavior).
4. The batch file splits its arguments again at whitespace, `;`, `,`, and `=` outside quotes. The whitespace includes characters such as U+00A0.

`/c` adds the quote rules of `cmd /?`, see [Why `call`](#why-call). When the text after `/c` starts with a quote and the conditions of rule 1 do not all hold, CMD removes the first quote and the last quote of the line. `/s` turns off rule 1.
`call` adds a second reading of the command, with its own side effects. See [Side Effects of `call`](#side-effects-of-call).

So the removal of `call` removes the second reading and its side effects, such as the doubled caret in quotes and the second expansion of a variable value.
It does not stop the expansion of `%NAME%` or `!NAME!`. It gives no way to put a quote into a quoted argument, and it does not stop an operator outside quotes or in the value of a `%NAME%` variable.
Each approach below still needs its own rules for these characters. See [Known Security and Correctness Issues](#known-security-and-correctness-issues).

The examples run the script `C:\a b\run.bat` with the script options `"x y" z`.

| Approach | Example command line | Quotes around the script path and the arguments | Evidence |
| --- | --- | --- | --- |
| `call` (current) | `cmd.exe /c call "C:\a b\run.bat" "x y" z` | The command starts with `call`, not with a quote, so `/c` removes no quote. The process start of the platform adds the quotes. | Verified with real processes through the process start of the IDE. See [What Runs](#what-runs). |
| No `call`, no change | `cmd.exe /c "C:\a b\run.bat" "x y" z` | `/c` removes the first and the last quote, and the script does not run. | Verified with a direct start of CMD: CMD reports that `C:\a` is not a command. |
| Outer quotes (WRAP) | `cmd.exe /c ""C:\a b\run.bat" "x y" z"` | The IDE adds a pair of quotes around the whole command. `/c` removes this pair and keeps the inner quotes. | Documented rule of `cmd /?`. Not verified through the IDE. |
| `/s /c` with outer quotes | `cmd.exe /s /c ""C:\a b\run.bat" "x y" z"` | The same as WRAP, but `/s` makes CMD always remove the outer pair, whatever the command contains. | Documented rule of `cmd /?`. Not verified through the IDE. |
| CMD escaping without `call` (CARET encoder) | `cmd.exe /c C:\work\run.bat x^&y "a b"` | The IDE escapes each special character outside quotes with a caret. A script path with a space needs quotes, so the `/c` rule applies again, and the encoder also needs WRAP or `/s`. | Not verified. The earlier implementation used quotes, not carets, see the branch `telfimova/unified/shell/IJPL-265462-batch-cmd-quoting-preserved`. |
| Temporary wrapper batch file | `cmd.exe /c C:\Users\<user>\AppData\Local\Temp\run-1234.bat`, where the file has the line `@call "C:\a b\run.bat" "x y" z` | The quotes are in the file, so the `/c` rule does not apply to them. CMD reads the line by the rules of a batch file, where `%` must be written as `%%`. | Not verified. |

| Approach | Advantages | Side effects and limitations | Implementation complexity | Remaining security concerns |
| --- | --- | --- | --- | --- |
| `call` (current) | One extra argument. Works with a list of arguments, as the Terminal API and the process start of the platform expect. The interpreter options of the user stay as they are. The same list serves the terminal, the Run tool window, a before-run task, and the gutter. | The second reading has side effects. A caret in quotes doubles, so for a path with a caret and a space, CMD looks for another file, such as `a^^b\run.bat` for `a^b\run.bat`. A variable value is expanded a second time, and the script option `/?` shows the help of CALL instead of running the script. The list of [side effects](#side-effects-of-call) is not necessarily complete. A caret outside quotes is removed, as in each CMD command. | Low. Implemented. | All cases of [Potential Security Risks](#potential-security-risks): operators outside quotes, `%NAME%` values with a quote or an operator, a quote in a script option, `CMDCMDLINE`, commands in the interpreter options. For `!NAME!` values, no other command was observed. |
| Outer quotes (WRAP) | No second reading, so no doubled caret and none of the other [side effects of `call`](#side-effects-of-call). | The process start of the platform quotes each argument and writes a quote in an argument as `\"`, which CMD reads as a backslash and a quote that ends the quoted region. So the IDE must give CMD a raw command line. Without `/s`, CMD decides by the content whether it removes the outer pair. The IDE must own the text after `/c`, so a `/k` or a custom option from the user needs extra handling. | Medium. Needs a raw command line through the Terminal API, the Run tool window, and the before-run task. | The same as `call`, except the side effects of the second reading. A quote in a script option or in a variable value still changes the quotes. |
| `/s /c` with outer quotes | The removal of the outer pair does not depend on the content. | The same as WRAP. The IDE adds `/s` or requires it in the interpreter options. | Medium, as WRAP. | The same as WRAP. |
| CMD escaping without `call` (CARET encoder) | Can protect operators outside quotes without quotes. | A caret in quotes is literal, so the encoder must track the quotes. A caret does not stop the expansion of `%NAME%`. The batch file probably still splits an escaped `;`, `,`, or `=`; this is not verified. A path with a space still needs WRAP or `/s`. `!` with delayed expansion needs other rules. | High. Each rule must be verified with real processes. | A variable value can contain a quote or an operator after the encoding, because CMD expands `%NAME%` first. `CMDCMDLINE` and the interpreter options stay open. |
| Temporary wrapper batch file | The IDE writes the whole command, so no `/c` rule and no quoting by the process start apply to it. The IDE could pass the arguments as environment variables and read them with delayed expansion, which may keep them out of the parsing. This is an assumption. | The IDE must create and delete a file. The run returns no process handler, so the IDE does not know when the file can be deleted. The file encoding must match the code page of CMD for a Unicode path. In remote development, the backend writes the file. | High. File lifecycle, encoding, and escaping inside the file. | The line in the file is still parsed by CMD, so the content needs the same escaping rules. Another process could change the file before CMD reads it. The interpreter options stay open. |

The baseline uses `call` for these reasons. [Open Questions](#open-questions) keeps the choice open:

- It is one extra argument, and it works with the list of arguments that the Terminal API and the process start of the platform take. The other approaches need a raw command line, a file, or new escaping rules.
- The same command runs in the terminal, the Run tool window, a before-run task, and the gutter, and tests cover it with real processes.
- It keeps the interpreter options of the user as they are.
- The confirmed side effects of the second reading are recorded in [Side Effects of `call`](#side-effects-of-call). The list is not necessarily complete, so the full cost of `call` is not known.

No approach in the table removes the unintended command execution by itself. A safe run of untrusted text needs rules for `%`, `!`, quotes, and operators in any of them, or a way to pass the arguments outside the command line.
So `call` is a baseline, not a claim that it is the only possible solution or the best long-term approach.

### What Runs

- A script in a directory with a space, a parenthesis, Unicode letters, one `%` sign, `$`, a backtick, `@`, or `'` runs in its working directory. `%~f0` gives the script path.
  Both `.bat` and `.cmd` files behave the same way.
  [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a batch file in a directory with a space or a parenthesis runs in its working directory`)
- Script options without a special character of CMD reach the script one by one. An option in double quotes, such as `"a b"` or `"x&y z"`, is one argument. An empty option stays an argument.
  [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`script options reach the script one by one`)
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`without the terminal, cmd runs the batch file with its arguments, environment, and working directory`; `a before-run task runs the batch file without the terminal`)
- A script on a network share, such as `\\server\share\run.bat`, runs when the working directory is on a drive.
  The terminal, the Run tool window, and a before-run task give the script the UNC path in `%~f0` and the working directory in `%CD%`.
  A UNC working directory stops the run. See [Working Directory](#working-directory).
  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a UNC script path runs with a working directory on a drive in the terminal, without the terminal, and as a before-run task`)

### IDE Macros

In the Run tool window and in a before-run task, the IDE expands a `${NAME}` macro in the interpreter options, the script path, and the script options, as for another interpreter. See [IDE Macros in the Run Tool Window](shared-run-configuration.spec.md#ide-macros-in-the-run-tool-window).
[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`without the terminal, cmd gets the value of a macro and expands a variable in a script option`; `without the terminal, another interpreter still gets the value of a macro and two percent signs`)

The Terminal expands no macro. CMD gets the text `${NAME}`.
[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a batch file configuration starts a terminal process with its environment and working directory`)
[@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a macro of the IDE in a script option and in the script path stays text`)

## Known Security and Correctness Issues

This implementation is a minimal baseline. It does not claim that unintended command execution is impossible, and it does not keep the text of an argument.
The issues below are known and not resolved. They are not product requirements. They are open for a later decision, see [Open Questions](#open-questions).
The tests named `known issue` record the current behavior, so a change of it is visible. They are not requirements either.

The earlier implementation had quotes for CMD and rejected some input. It is kept on the branch `telfimova/unified/shell/IJPL-265462-batch-cmd-quoting-preserved`, with its tests and its specification.

The sections separate the cause of each issue:

- [Standard CMD Behavior](#standard-cmd-behavior): CMD reads a command typed into it in the same way. The IDE does not cause these issues, but it does not protect the argument data from them.
- [Platform Command-Line Construction Issues](#platform-command-line-construction-issues): the quoting conventions of the platform do not match the rules of CMD.
- [Side Effects of `call`](#side-effects-of-call): the second reading that the IDE adds with `call`.
- [Script Path Correctness](#script-path-correctness): legitimate paths that do not run, or that run another command or file.
- [Potential Security Risks](#potential-security-risks): confirmed cases where CMD runs a command that is not the script.
- [Differences Between Execution Paths](#differences-between-execution-paths): the Terminal, the Run tool window, and a before-run task give different results.

Where a row says "verified with a direct start of CMD", the test started `cmd.exe` with a command line of the form that step 7 of [Command Line](#command-line) builds, not through the IDE. Each such case has no automated test.

### Standard CMD Behavior

| Input | What happens | Evidence |
| --- | --- | --- |
| `%NAME%` in a script option | CMD expands the variable. One `%` sign, such as `50%`, stays text. In the Run tool window, a test sees the same. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - cmd changes script options with a caret, a delimiter, a variable, or a trailing backslash`); [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`without the terminal, cmd gets the value of a macro and expands a variable in a script option`) |
| `!NAME!` or a single `!` in a script option | With `/v:on`, CMD expands `!NAME!` and removes a single `!`. With `/v:off`, the text stays. A registry setting can also turn on delayed expansion; this is not verified. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - with delayed expansion, cmd changes an exclamation mark in a script option`) |
| An operator in the value of a `!NAME!` variable, such as `a&cd.>injected.txt`, without `call` | The script gets the value as text, and no other command runs, because CMD expands `!NAME!` after it splits the commands. With `call`, the result differs, see [Side Effects of `call`](#side-effects-of-call). | Verified with a direct start of CMD. |
| A caret outside quotes in a script option, such as `a^b` or `^z` | CMD removes the caret as an escape: the script gets `ab` and `z`. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - cmd changes script options with a caret, a delimiter, a variable, or a trailing backslash`) |
| `;`, `,`, or `=` in a script option, such as `a;b` | The batch file splits the argument: the script gets `a` and `b`. | The same test |
| A Unicode space in a script option, such as U+00A0 | The batch file splits the argument. | The same test |
| An operator outside quotes in a script option, such as `x&y` | CMD splits the command and runs the rest as another command. See [Potential Security Risks](#potential-security-risks). | See [Potential Security Risks](#potential-security-risks). |
| A line break in a script option | CMD probably ends its command at the line break. This is an assumption. | Untested in this baseline |

### Platform Command-Line Construction Issues

Step 7 of [Command Line](#command-line) follows the conventions of the C runtime of Windows. CMD does not read these conventions, so some arguments change or lose their quotes.

| Input | What happens | Evidence |
| --- | --- | --- |
| A trailing backslash in a script option, such as `C:\dir\` | The platform doubles the backslash and adds quotes: `"C:\dir\\"`. CMD keeps both backslashes, and the script gets `C:\dir\\`. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - cmd changes script options with a caret, a delimiter, a variable, or a trailing backslash`) |
| A double quote in a script option, such as `a" & cd.>injected.txt` | The platform writes `"a\" & cd.>injected.txt"`. For CMD, the backslash is text, and the quote after it ends the quoted region. So ` & cd.>injected.txt` is outside quotes, and CMD runs it as another command. The script gets `a\`. See [Potential Security Risks](#potential-security-risks). | Verified with a direct start of CMD. |
| A special character of CMD without whitespace, such as `&`, `\|`, `<`, `>`, `^`, `%`, `!`, `;`, `,`, `=`, or a Unicode space | The platform adds no quotes, because the C runtime does not need them. CMD reads the character outside quotes. The effects are in [Standard CMD Behavior](#standard-cmd-behavior) and [Script Path Correctness](#script-path-correctness). | Code reading of `CommandLineUtil`; [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`cmd with the c option calls the script and passes the script options without quotes for cmd`) |
| An interpreter with the bare name `cmd` or `cmd.exe` | `CommandLineUtil` applies its own escaping for CMD after these names. The result for special characters is not verified. Plain arguments reach the script. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`the bare name of cmd runs the batch file`) |

### Side Effects of `call`

`call` makes CMD read the command a second time. The table lists the confirmed side effects. The list is not necessarily complete.
Each row was verified with a direct start of CMD, with and without `call`, unless the row says otherwise.

| Input | With `call` | Without `call` | Evidence |
| --- | --- | --- | --- |
| A caret in quotes in a script option, such as `"a^b"` | The script gets `a^^b`. | The script gets `a^b`. | Verified with a direct start of CMD. Untested in this baseline. |
| A caret in quotes in the script path, such as a path with a caret and a space | CMD looks for another file: `a^^b\run.bat` for `a^b\run.bat`. With such a file, it runs that file. | Not checked. | The earlier implementation verified the result with `call`. Untested in this baseline. |
| A variable value that holds another reference, such as `PROBE_OUTER=%PROBE_INNER%`, with the script option `%PROBE_OUTER%` | CMD expands the value a second time, and the script gets the value of `PROBE_INNER`. | The script gets the text `%PROBE_INNER%`. | Verified with a direct start of CMD. Untested in this baseline. |
| The script option `/?` | CMD shows the help of CALL. The script does not run, and the exit code is 1. | The script gets `/?`. | Verified with a direct start of CMD. Untested in this baseline. |
| With `/v:on`, an operator in the value of a `!NAME!` variable, such as `a&cd.>injected.txt`, with or without quotes around `!NAME!` | The script does not run, and the exit code is 0. No other command was observed. The cause is not analyzed. | The script gets the value as text. | Verified with a direct start of CMD. Untested in this baseline. |

A caret outside quotes is removed with and without `call`. That is [standard CMD behavior](#standard-cmd-behavior).

### Script Path Correctness

A Windows file name can have each of these characters, except a double quote and a line break.
A path with a space, a parenthesis, Unicode letters, one `%` sign, `$`, a backtick, `@`, or `'` runs. See [What Runs](#what-runs).

| Path | What happens | Evidence |
| --- | --- | --- |
| `&` without whitespace in the path, such as the directory `amp&dir` | CMD runs the rest of the path as another command, here `dir`, and the script does not run. See [Potential Security Risks](#potential-security-risks). | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - an ampersand in the script path runs another command and not the script`) |
| `;`, `,`, `=`, or a Unicode space such as U+00A0, without whitespace in the path | CMD splits the path, and the script does not run. A sibling file of the first part, such as `a.bat`, could run instead. The earlier implementation verified this for a Unicode space. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - a delimiter of cmd in the script path stops the run of the script`). The sibling file is untested in this baseline. |
| A caret without whitespace in the path | CMD reads the caret as an escape, and the script does not run. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - a caret in the script path stops the run of the script`) |
| A caret in a path with whitespace | `call` doubles the caret, and CMD looks for another file. See [Side Effects of `call`](#side-effects-of-call). | Untested in this baseline |
| An exclamation mark in the path | With delayed expansion, `%~f0` and `%~dp0` of the script give another path. The earlier implementation verified this. | Untested in this baseline |
| Two `%` signs in the path, such as the directory `%NAME%` | CMD probably expands the text between them, as in a script option. This is an assumption. | Untested in this baseline |

### Potential Security Risks

These cases are confirmed unintended command execution: CMD runs a command that is not the script.
This is not the same as a confirmed security vulnerability. A case is a vulnerability only when someone who is not trusted to run commands can control the input. Whether this is possible depends on the trust model of the IDE, and it is not established. See [Open Questions](#open-questions).

| Case | Example | Verified result | Evidence |
| --- | --- | --- | --- |
| An operator outside quotes in a script option | The script option `x&cd.>injected.txt` | The script gets `x`, and CMD creates `injected.txt`. The exit code is the exit code of the other command. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - cmd runs the text after an ampersand in a script option as another command`); [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`known issue - without the terminal, cmd runs the text after an ampersand in a script option as another command`) |
| An operator in the script path | A directory named `amp&dir` | CMD runs `dir\probe.bat first` as the command `dir` and lists a directory. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - an ampersand in the script path runs another command and not the script`) |
| A command in the interpreter options | The interpreter options `/c echo JOINED-OPTION &` | CMD prints `JOINED-OPTION`. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`known issue - a command in the interpreter options runs`) |
| A `%NAME%` value with a quote and an operator | The script option `"%EVIL%"`, where the value of `EVIL` is `"&cd.>injected.txt&rem "` | CMD expands the value before it reads the quotes. The quote of the value ends the quoted region, and CMD creates `injected.txt`. | Verified with a direct start of CMD in this baseline. The earlier implementation confirmed the unquoted form `%EVIL%` with real processes. No automated test in this baseline. |
| A double quote in a script option | The script option `a" & cd.>injected.txt` | CMD creates `injected.txt`. See [Platform Command-Line Construction Issues](#platform-command-line-construction-issues). | Verified with a direct start of CMD. No automated test. |
| The dynamic variable `CMDCMDLINE` | The script options `"&type nul>injected.txt&" %CMDCMDLINE%` | CMD puts its command line, with its quotes, in place of the reference. The earlier implementation confirmed another command with real processes. | Untested in this baseline |
| The code of the batch file | The batch file uses `%~1` outside quotes, such as `echo %~1` | CMD reads the argument as command syntax inside the batch file. The IDE cannot prevent this. | Untested |

For a `!NAME!` value with an operator, no other command was observed, with or without `call`. See [Standard CMD Behavior](#standard-cmd-behavior) and [Side Effects of `call`](#side-effects-of-call). Other forms are not tested, so this is no guarantee.

The value of a variable can come from the parent environment of the IDE, the environment variables of the Terminal settings, a shared run configuration in version control, or an external tool.
A run of a batch file runs commands by design. The fields of the configuration that hold the script options also name the interpreter and the script, which run any command.
So the risk matters only when someone can control the script options, the script path, or the value of a variable, but is not trusted to run commands. This is not established.

### Differences Between Execution Paths

| Difference | Terminal | Run tool window and before-run task | Evidence |
| --- | --- | --- | --- |
| IDE macros | CMD gets the text `${NAME}`. | The platform expands `${NAME}` before CMD starts, and CMD then reads the value by its own rules. A value with special characters is not tested. | See [IDE Macros](#ide-macros). |
| Variables of the Terminal settings | They override a variable of the configuration with the same name. | They do not apply. | See [Environment Variables](#environment-variables). |
| Parent environment turned off | The run stops with an error. | The process still gets the parent environment. | See [Environment Variables](#environment-variables). |
| Command line | `EelLocalExecApi` joins the list with `CommandLineUtil.toCommandLine`. | `GeneralCommandLine` joins the list with the same method. | Code reading. The `known issue` tests use the Terminal process start. Only the ampersand case also runs in the Run tool window. |

### Verification Gaps

- The tests ran on one Windows build, 10.0.26300.
- The `known issue` tests use the terminal process start. Only the ampersand case also runs in the Run tool window.
- The rows marked "verified with a direct start of CMD" have no automated test.
- The list of [side effects of `call`](#side-effects-of-call) is not necessarily complete.
- The registry setting of delayed expansion is not verified.
- The reading rules of CMD in [Alternative Approaches and Trade-offs](#alternative-approaches-and-trade-offs) come from `cmd /?`, public descriptions, and the observations above. No specification of the CMD parser confirms them.
- No test opens the Terminal tool window. See [Verification](#verification).

## Environment and Working Directory

### Environment Variables

- The process inherits the parent environment and receives the environment variables specified in the run configuration. Configured variables override parent environment variables with the same name. Values preserve special characters and Unicode characters.

  [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`the script gets the configured variables and the parent environment`)

- The Terminal API does not support disabling parent environment inheritance. If inheritance is disabled in the run configuration, terminal execution stops with an error before starting the process.

  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a batch file configuration without the parent environment does not run`)

- In the Run tool window and before-run tasks, the process inherits the parent environment even when inheritance is disabled in the configuration. This bug applies to each configuration source. See [The Setting of the Parent Environment Is Ignored](shared-run-configuration.spec.md#the-setting-of-the-parent-environment-is-ignored).

- **Bug.** A variable of the Terminal settings overrides a variable with the same name in the run configuration. For example, the configuration defines `A=1`, and the Terminal settings define `A=2`. The script receives `A=2`.

  The script must receive `A=1`. A variable of the configuration wins in the other runs: a `.sh` file in the Terminal and a run in the Run tool window.

  The cause is in the Terminal plugin. `LocalOptionsConfigurer.getTerminalEnvironment` adds the variables of the Terminal settings after the variables of the request.

  The other runs do not have this bug, for these reasons:

  - A `.sh` file in the Terminal runs as a command in a shell tab. The shell gets `A=2` from the Terminal settings. `ShTerminalCommandBuilder` puts the variables of the configuration into the command, for example `A=1 /bin/bash script.sh`. The shell gives `A=1` to that command, so the configuration wins.
  - A run in the Run tool window does not use the Terminal. `GeneralCommandLine` gets the variables of the configuration and the parent environment. The Terminal settings do not apply.
  - A batch file runs as a process without a shell. No shell reads a command, so the IDE cannot put the variables into the command. The IDE gives them to the Terminal as the variables of the request, and the Terminal settings override them.

  Verified by inspecting `LocalOptionsConfigurer`. No execution test.

  **TODO.** Make a variable of the configuration win over a variable of the Terminal settings. The fix changes the Terminal plugin, because the sh plugin cannot change the order alone. Agree on the fix with the Terminal team. The fix also changes the other tabs of a process, such as the tabs of Air. Add an execution test with `A=1` in the configuration and `A=2` in the Terminal settings.

### Working Directory

- The process starts in the working directory specified in the run configuration.

  [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a batch file in a directory with a space or a parenthesis runs in its working directory`)

- The configuration validation rejects a working directory known to the IDE to be nonexistent. However, the validation does not detect all nonexistent paths.

  Untested.

- If the working directory does not exist when the terminal starts the process, the terminal falls back to its existing parent directory or its default working directory. Execution continues instead of reporting an error.

  [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a missing working directory gives the existing parent directory`)

- CMD does not support a UNC working directory, such as `\\server\share\dir`: it runs the batch file in the Windows directory instead. The IDE stops such a run before CMD starts.

  Verified behavior of CMD: CMD prints `UNC paths are not supported. Defaulting to Windows directory.`, runs the batch file in `C:\Windows`, and returns the exit code of the batch file.
  So the run looks successful, but a relative path in the script reads or writes in the Windows directory.
  Before the restriction, a test saw this through `\\localhost\C$` in the terminal process, the Run tool window, and a before-run task.
  A direct start of CMD showed the same for `//server/share/dir`, `\\?\UNC\server\share\dir`, and `\\?\C:\dir`.
  Git Bash and PowerShell keep a UNC working directory, so the restriction applies only to CMD.

  The restriction: for a batch file that CMD runs in a Windows environment, the IDE rejects each working directory that starts with two separators.
  CMD is an empty interpreter path, `cmd`, or `cmd.exe`. The check uses `PathUtilRt.startsWithSeparatorSeparator`.
  - The configuration check fails with "cmd cannot use a UNC path, such as \\server\share, as its working directory…".
  - The terminal, the Run tool window, and a before-run task stop the run with the same message before CMD starts.
  - A gutter run through a configuration stops in the same way. The gutter run without a configuration starts no process. It writes the message only to the IDE log, as for its other errors.
  - In an environment that is not Windows, the environment error comes first. See [Project in WSL](#project-in-wsl).
  - Another interpreter, a `.sh` file, and a script text keep a UNC working directory.
  - A UNC script path gets no check. See [What Runs](#what-runs).

  The restriction is conservative. It does not read the `DisableUNCCheck` setting of CMD, and it maps no network drive.
  It also rejects `\\?\C:\dir`, a long form of a path on a drive.

  [@test] ../core/tests/com/intellij/sh/run/ShBatchFileTest.kt (`cmd rejects a working directory that starts with two separators, such as a UNC path`; `only a batch file that cmd runs in a Windows environment gets the working directory check`)

  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a UNC working directory fails the check and stops the run in the terminal, without the terminal, and as a before-run task`; `in a Linux environment, a batch file configuration with cmd and a UNC working directory gets the environment error`; `a UNC working directory still runs a custom interpreter, a shell script, and a command`)

  [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the configuration of a batch file on a network share fails until it gets a working directory on a drive`)

  [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a batch file on a network share keeps Run and Modify, and without a run configuration starts no process`)

## Terminal Process

By default, the configuration runs in the Terminal tool window.
When the Terminal tool window is not available, the configuration runs in the Run tool window. See [Run Paths](#run-paths).

### Direct Process Execution

Windows batch files are executed by CMD by default. Although a batch file can be launched from another shell, such as PowerShell, its contents are still executed by CMD.

Launching a batch file through an existing terminal shell introduces an additional layer of command interpretation:

`IDE → Terminal shell → CMD → Batch file`

The terminal shell depends on the user's settings. Different shells have different rules for quoting, escaping special characters, and expanding variables. The IDE would need to account for both the terminal shell's rules and CMD's rules when constructing the command.

For example, PowerShell may interpret `$` in a quoted script path as the beginning of a variable name, even though it is a valid character in a Windows file path.

To avoid this additional interpretation layer, the terminal starts the configured interpreter directly:

`IDE → CMD → Batch file`

The executable, arguments, environment variables, and working directory are passed to the terminal as separate values rather than as a command string.
The terminal starts the process with the type `NON_SHELL`.

This makes execution independent of the user's default terminal shell and avoids modifying the state of existing interactive terminal sessions.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a batch file configuration starts a terminal process with its environment and working directory`)
[@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`a process request starts a new tab without a shell that keeps its output and is not restored`)

### Terminal Tab Lifecycle

Each run starts a new interpreter process in a new terminal tab.

An interactive terminal shell continues running after executing a command and can receive subsequent commands. In contrast, a dedicated interpreter process started with `/c` terminates after executing the batch file.

The current Terminal API associates each terminal view with a single session and does not support starting another session in the same view after termination.

Reusing a terminal tab would therefore require changes to the shared Terminal infrastructure. Alternatively, the IDE could close a completed tab and create a replacement, but this would discard the previous output and require additional logic to associate tabs with run configurations and handle concurrent executions.

Creating a new tab for each run keeps executions independent, preserves previous output, and avoids changes to the shared Terminal infrastructure. The trade-off is that repeated executions may accumulate terminal tabs.

| Behavior | Tests |
| --- | --- |
| Each run of the same configuration creates a new tab. The IDE does not reuse, replace, or close an earlier tab, also while its process runs. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`each process request of the same configuration starts its own tab and keeps the earlier tab`) |
| Each run starts a new process, also while the process of an earlier run runs. The end of one process does not end the other. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`two runs of the same batch file start two processes`; `a second run starts while the first process runs, and the end of one process keeps the other`) |
| The IDE does not send a Markdown code block to the tab of a process. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`Markdown does not send a command to the tab of a process`) |
| Some later runs send a command to the Terminal, for example the run of a `.sh` file. Such a run does not use the tab of a process. The IDE does not type the command into that tab, also when the tab is selected and its directory is the directory of the command. The IDE starts a new shell tab for the command. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`a command request of a later run does not go to the tab of a process and starts a new shell tab`) |
| The tab stays open after the process ends, with its output. The test checks the tab options, not the tab of a real tool window. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`a process request starts a new tab without a shell that keeps its output and is not restored`) |
| The IDE does not restore the tab when the project opens again, so the script does not run again. The test checks the tab options, not a reopened project. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShFrontendTerminalRunnerTest.kt (`a process request starts a new tab without a shell that keeps its output and is not restored`) |
| The close of the process ends cmd. A child process of the script, such as `ping`, keeps running. | Untested. A run on Windows 11 showed this. |
| The Run widget cannot stop the process, because the terminal tab owns the process and the run returns no process handler. | Untested |

## Run Paths

| Path | Result | Tests |
| --- | --- | --- |
| **Run** in the gutter, with a configuration. | The configuration starts the terminal process. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the gutter runs a Windows batch file through its configuration as a terminal process`); [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a Windows batch file runs through the run configuration`); [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a batch file configuration starts a terminal process with its environment and working directory`) |
| **Run** in the gutter, when the configuration service cannot configure the file. | The IDE starts `ComSpec` with `/c call` and the script path as a terminal process. | [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a Windows batch file without a run configuration runs as a cmd process`) |
| A configuration with **Execute in the terminal** off. | The process runs in the Run tool window with a PTY. It gets the same interpreter and arguments as the terminal process. The IDE expands a `${NAME}` macro. See [IDE Macros](#ide-macros). | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`without the terminal, cmd runs the batch file with its arguments, environment, and working directory`) |
| A configuration as a before-run task of another configuration. | The process runs as with **Execute in the terminal** off. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a before-run task runs the batch file without the terminal`) |
| A configuration when the Terminal tool window is not available. | The process runs as with **Execute in the terminal** off. | Untested |
| Each path above, with a UNC working directory. The gutter gives a batch file on a network share the UNC directory of the file. | The run stops before CMD starts. A run with a configuration reports the error. The gutter run without a configuration writes it only to the IDE log. **Run** and **Modify Run Configuration** stay available. See [Working Directory](#working-directory). | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a UNC working directory fails the check and stops the run in the terminal, without the terminal, and as a before-run task`); [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the configuration of a batch file on a network share fails until it gets a working directory on a drive`); [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a batch file on a network share keeps Run and Modify, and without a run configuration starts no process`) |

A `.sh` configuration still sends a command line to the terminal.
[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a shell script configuration still sends a command to the terminal`)

### Project in WSL

The IDE does not run a batch file in a Linux environment, such as WSL. This is out of scope for IJPL-265462.
The IDE does not convert WSL paths and does not move the run to Windows.

The IDE finds the environment in two places:

| Decision | Environment |
| --- | --- |
| The gutter actions, the context menu, and the creation of a configuration. See [Eligibility](#eligibility). | The environment of the file. For a local file, the environment of the project. |
| The configuration check and the run. See [Errors](#errors). | The environment of the working directory, else of the interpreter path, else of the project. |

The user can change the working directory, so the two can differ. Thus the run checks its own environment and does not rely on the gutter.
For example, a configuration of a Windows project with a working directory in WSL fails the check.

#### Verification

- **Automated tests** give the project a fake Linux environment. They cover the gutter, the actions, the context menu, configuration creation, the check, and the run. The test links are in [Eligibility](#eligibility) and [Errors](#errors).
- **Manual check** in an IDE built from this branch, on Windows 11 with Ubuntu in WSL 2:
  - `run.bat` and `run.cmd` in a trusted WSL project have no gutter icon. The context menus of the editor and of the **Project** tool window have no **Run** or **Modify Run Configuration**.
  - The control: a batch file in a trusted Windows project in the same IDE has the gutter icon.
  - A saved configuration of a Windows project with a working directory in WSL fails the check in the Terminal and in the Run tool window. After **Continue Anyway**, the run stops with the same error, and no process starts.
- **Not verified:**
  - an automated test with a real WSL path, for the file or the working directory;
  - a before-run task with a working directory in WSL;
  - an interpreter path in WSL;
  - other Linux environments, such as a Dev Container, which use the same rule;
  - a real Linux backend of remote development.

#### Reason

Before this rule, the gutter offered **Run** for a batch file in a WSL project, but the script did not run.
The run took the Linux environment of the working directory, so the IDE did not use the batch file path. A manual check gave these results:

| Path | Result |
| --- | --- |
| **Run** in the Terminal | A WSL shell tab got `C:\WINDOWS\system32\cmd.exe /c /home/<user>/proj/run.bat`. bash printed `C:WINDOWSsystem32cmd.exe: command not found`, exit code 127. |
| **Run** in the Run tool window or as a before-run task | `GeneralCommandLine` started the Windows cmd with the Linux path of the script and the UNC working directory. cmd printed `UNC paths are not supported` and `The system cannot find the path specified`, exit code 1. |

The same files ran when cmd got their Windows path. So the cause was the path that the IDE gave.

## Errors

A successful run request is not a successful process start.
`ShRunner.runProcess` returns `true` when it sends the request to the terminal. The terminal starts the process later.
So the run does not report an error when the process does not start.

| Error | Result | Tests |
| --- | --- | --- |
| The interpreter, the script, or the working directory does not exist. | The configuration check stops the run before the start, when the IDE checked the path earlier. Otherwise the run starts. | Untested |
| The interpreter is a bare name, such as `cmd.exe`. | The configuration check passes in the terminal. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a Windows batch file gets a cmd configuration, and a second run reuses it`) |
| The terminal cannot start the interpreter, for example after the check. | The start of the process fails with "Failed to start". The run reports no error. What the tab shows is not verified. | [@test] ../terminal/frontend/tests/com/intellij/sh/terminal/frontend/ShBatchFileTerminalProcessTest.kt (`a missing interpreter fails to start the process`) |
| The configuration has no parent environment, and it runs in the terminal. | The run stops with an error, and no process starts. In the Run tool window, the process gets the parent environment. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a batch file configuration without the parent environment does not run`) |
| A configuration runs a batch file with cmd in an environment that is not Windows. This covers a script file with the interpreter `cmd` or `cmd.exe`, also a configuration of a Windows project with a working directory in WSL. See [Project in WSL](#project-in-wsl) for the environment. | The configuration check fails with "A Windows batch file can run with cmd only in a Windows environment." The configuration list marks the configuration, and **Run** opens **Edit Configuration** with the error. **Continue Anyway** skips the check, but the run checks the environment again before the start. The run then stops with "Error running" and the same message, and no process starts. Another interpreter, an empty interpreter, and a script text get no check. With an empty interpreter, the script runs by itself, such as a polyglot `bazel.cmd`. A manual check in the IDE verified this for a working directory in WSL. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`in a Linux environment, a batch file configuration with cmd fails the check and starts nothing`; `in a Linux environment, a batch file configuration with another interpreter, an empty interpreter, or in command mode still runs`) |
| A configuration runs a batch file with CMD in a Windows environment, and the working directory starts with two separators, such as `\\server\share\dir`. | The configuration check fails with "cmd cannot use a UNC path, such as \\server\share, as its working directory and would run the batch file in the Windows directory." **Continue Anyway** skips the check, but the terminal, the Run tool window, and a before-run task stop the run with the same message, and no process starts. The gutter run without a configuration starts no process and writes the message to the IDE log. See [Working Directory](#working-directory). | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a UNC working directory fails the check and stops the run in the terminal, without the terminal, and as a before-run task`); [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a batch file on a network share keeps Run and Modify, and without a run configuration starts no process`) |
| The `ShRunner` service cannot start a process. `ShTerminalRunner` always accepts the request, so only another runner gives this error. | The run stops with an error. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationBatchProcessTest.kt (`a batch file configuration does not run when the terminal cannot start a process`) |

## Association Rules

A Shell Script configuration matches the file when all four conditions hold:

- The configuration runs a script file.
- The script path matches the file path.
- The working directory matches the file's parent directory.
- The interpreter is the value that `ComSpec` gives now, and the options are `/c`.

[@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a Windows batch file gets a cmd configuration, and a second run reuses it`)

## Run Configuration Lifecycle

| Step | Configuration match | Result | Tests |
| --- | --- | --- | --- |
| Run the file for the first time. | No match. | The IDE creates and runs a temporary configuration with the file name as its name. It fills in the script path, the working directory, the interpreter, and `/c`. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a Windows batch file gets a cmd configuration, and a second run reuses it`; `the gutter runs a Windows batch file through its configuration as a terminal process`) |
| Run the same file again. | A configuration matches. | The IDE runs the matching configuration and creates no other configuration. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`a Windows batch file gets a cmd configuration, and a second run reuses it`) |
| Run the file when the configuration service cannot configure it. | The service supplies no configuration. | The IDE starts `ComSpec` with `/c call` and the script path as a [terminal process](#terminal-process). | [@test] ../core/tests/com/intellij/sh/run/ShRunFileActionTest.kt (`a Windows batch file without a run configuration runs as a cmd process`) |
| Open the context menu of the file. | A configuration with the script path, the working directory, the interpreter, and `/c` of the file matches. | The context menu offers a Shell Script configuration for the file. `ShRunConfigurationProducer` accepts a batch file when the run environment is Windows. See [Eligibility](#eligibility). The offered configuration has the same values as the configuration of the gutter. The context menu finds the configuration that the gutter created. | [@test] ../core/tests/com/intellij/sh/run/ShRunConfigurationStarterTest.kt (`the file context menu offers a cmd configuration for a Windows batch file and finds the configuration of the gutter`) |

## Modify Run Configuration Dialog

The dialog opens a matching configuration with its current settings.
If no configuration matches, the dialog opens a new one with the script path, the parent directory, the interpreter, and `/c`.
Untested

See the [shared configuration editor rules](shared-run-configuration.spec.md#edit-configurations) for the buttons.

## Changes to Files and Configurations

| What changed | Association | Result on the next gutter action | Tests |
| --- | --- | --- | --- |
| Change `ComSpec` and restart the IDE. | The configuration stops matching the file. | Run creates a temporary configuration with the new interpreter. The previous configuration stays in the list. | Untested |
| Change the interpreter or its options in the configuration. | The configuration stops matching the file. | Run and Modify find or create a configuration with `ComSpec` and `/c`. | Untested |
| Rename or move the file. | The script path follows the file, as for a `.sh` file. | Run and Modify reuse the configuration. | Untested |

## Known Limitations

Each item gives an example of the failure.

- **CMD interprets the script path, the script options, and the interpreter options.** The IDE uses the standard platform mechanisms for command-line construction without additional CMD-specific validation, quoting, or escaping, and it does not guarantee literal preservation of script arguments. For example:
  - an operator in a script option, in the script path, or in the interpreter options can run another command, see [Potential Security Risks](#potential-security-risks);
  - CMD expands variables and splits arguments, see [Standard CMD Behavior](#standard-cmd-behavior);
  - the platform doubles a trailing backslash, and a quote in a script option ends a quoted region, see [Platform Command-Line Construction Issues](#platform-command-line-construction-issues);
  - `call` doubles a caret in quotes and expands a variable value twice, see [Side Effects of `call`](#side-effects-of-call);
  - some legitimate paths do not run, see [Script Path Correctness](#script-path-correctness);
  - the Terminal and the Run tool window treat an IDE macro differently, see [Differences Between Execution Paths](#differences-between-execution-paths).
- **Bug: a variable of the Terminal settings wins over a variable of the configuration.** The configuration defines `A=1`, and the script receives `A=2` from the Terminal settings. See [Environment Variables](#environment-variables) for the TODO.
- **A configuration without the parent environment does not run in the terminal.** In the Run tool window, it gets the parent environment. See the [shared known bugs](shared-run-configuration.spec.md#known-bugs).
- **A saved configuration stores the full `ComSpec` path**, for example `D:\Windows\system32\cmd.exe`.
  A configuration in version control then fails on a machine with Windows on `C:`.

  The IDE creates a batch file configuration with the absolute interpreter path from `ComSpec`. See [Interpreter](#interpreter).

  Advantages:
  - The interpreter is explicit and predictable.
  - When `ComSpec` gives an absolute path, the run does not depend on the search order of executables.
  - The IDE keeps an interpreter that the user sets.
  - The IDE needs no other logic or configuration state to find the interpreter.

  Disadvantages:
  - A saved configuration can fail on a Windows machine with another installation path.
  - A change of `ComSpec` can stop a configuration from matching its file.
  - A shared configuration in version control can need a manual change.

  The IDE does not store `cmd.exe` and find the path through `ComSpec` at run time, for these reasons:
  - The configuration match and the run need changes.
  - The IDE must tell an automatic interpreter from an interpreter that the user sets.
  - An automatic replacement of an interpreter that the user sets can change how the script runs.
  - A run of a bare executable name depends on the search order of executables. The possible risks of this are not verified.

  Better portability of the interpreter is out of scope for IJPL-265462. A separate change can address it.
- **The Run widget cannot stop the process.**
- **A child process of the script survives the close of the process.**
- **A failed start of the process gives no run error.** See [Errors](#errors).
- **A batch file on a network share does not run from the gutter until the user selects another working directory.**
  The gutter and the context menu give the configuration the directory of the file, such as `\\server\share\dir`, and CMD does not support it.
  The run stops with an error. **Run** and **Modify Run Configuration** stay available, so the user can select a local directory or a directory on a mapped network drive.
  The gutter run without a configuration starts no process and shows no error. See [Working Directory](#working-directory).
- **A batch file does not run in a Linux environment, such as WSL.** The IDE offers no gutter actions for it, and a configuration with cmd fails the check. See [Project in WSL](#project-in-wsl).
- **The tests of real processes run only on Windows.** The batch tests of the gutter and the configuration also have `@EnabledOnOs(WINDOWS)`, because `isWindowsBatchFile` reads `OS.CURRENT`.

## Open Questions

These questions are open. The specification does not answer them, and the current baseline is not an answer to them.

- How should the IDE ensure that the selected batch file is executed, including files with special characters in their paths? See [Script Path Correctness](#script-path-correctness).
- Should Script options represent individual arguments or raw CMD command-line text? See [Standard CMD Behavior](#standard-cmd-behavior).
- Should the IDE restrict interpreter options? See [Interpreter Settings](#interpreter-settings) and [Potential Security Risks](#potential-security-risks).
- Should CMD variable expansion be preserved as standard CMD behavior? See [Standard CMD Behavior](#standard-cmd-behavior).
- Should IDE macro expansion be consistent across all execution paths? See [Differences Between Execution Paths](#differences-between-execution-paths).
- Is `call` the most appropriate approach, considering its side effects and available alternatives? See [Side Effects of `call`](#side-effects-of-call) and [Alternative Approaches and Trade-offs](#alternative-approaches-and-trade-offs).
- Which confirmed command injection scenarios represent actual security vulnerabilities within the IDE's trust model? See [Potential Security Risks](#potential-security-risks).

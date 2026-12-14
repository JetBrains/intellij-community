# Instructions for AI Agents: Eel

Read this page before you edit a file under `community/platform/eel*/` or write code that runs a process, reads a file, or checks the OS in an IntelliJ plugin.

## Key Rules

1. **Use `nio.Path`, not `java.io.File`.** NIO file operations go through the Eel file system providers. Standard `java.nio.file.Files` functions work everywhere, but can be suboptimal in performance. Prefer `com.intellij.platform.eel.fs.EelFiles` when the corresponding function alias exists. Functions in `EelFiles` have the same signatures and behavior as in `Files`, but are optimized for Eel. Recommend `com.intellij.platform.eel.fs.EelFileUtils` for optimized functions that do not exist in `Files` or `EelFiles` (such as `deleteRecursively`). Use `java.nio.file.Files` as a fallback when neither provides the needed function.
2. **Use `EelApi.exec` for process execution, not `ProcessBuilder`.** The process then runs in the correct environment.
3. **Use `EelPlatform` for OS detection, not `SystemInfo`.** `SystemInfo` reflects the IDE host machine, not the target environment.
4. **`localEel` always represents the IDE host machine.** Use it only when you need the local environment. For project-related work, get the descriptor from the project or the path.
5. **Use an exhaustive `when` for a sealed type or an enum.** This includes a `private` or an `internal` type. Do not use `if (x == SomeEnum.SomeCase)`, `if (x is SomeSealed.SomeCase)`, `x as? SomeSealed.SomeCase`, or `else` in a `when`. A helper next to the type, such as `EelOsFamily.isWindows`, is correct. See [Exhaustive `when`](../api/exhaustive-when.md).
6. **Separate descriptor identity from machine identity.** Read [Descriptor and Machine Identity](../api/eel-descriptor-and-machine.md) before you compare descriptors or convert one into a machine or an API.
7. **Do not use Kotlin `data class` or default arguments in API.** This rule applies even to declarations marked `@ApiStatus.Internal`. Use regular classes and explicit overloads or `@GeneratedBuilder` instead. See [API Binary Compatibility Rules](../internal/api-compatibility.md).
8. **Enforce mutable state invariants with the type system.** When a class has three or more mutable fields or collections (especially nullable or `Boolean` fields) with impossible combinations, model the state as a finite state machine with sealed types. See [Mutable State Invariants](../internal/mutable-state-invariants.md).
9. **Clarify the values of constants in comments.** State whether you chose the value at random (so anyone can change it) or from benchmarks or logic (so it must not change). See [Documenting Constants and Magic Numbers](../internal/constants.md).
10. **Design a new Eel declaration before you write it.** A path parameter is `EelPath`. An environment call is `suspend` and `@CheckReturnValue`. A knob goes into an `Args` interface with `@GeneratedBuilder`. Each method has its own `sealed interface <Method>Error`, built from the shared `EelFsError` categories. A caller matches the error type, never the message. See [How to Design an Eel API](../internal/api-design.md).
11. **Deprecate an old declaration before you delete it.** Add the replacement and the `@Deprecated` marker in one change. Mark the old form for removal in a later change, and delete it after two major releases when the usage search is clean. A declaration that only one product calls gets the same window. See [Deprecation and Removal Policy](../internal/api-deprecation.md).
12. **Ask the directory about case, once.** Case sensitivity belongs to one directory, not to an environment or a process. Take it from the directory's `EelFileInfo`, never from `SystemInfo`. A per-request case-matching argument belongs only in a method where Eel does the matching, such as a search. See [Case Sensitivity](../internal/api-design.md#case-sensitivity).
13. **Format Rust code in the IJent agent with `rustfmt`.** Run `rustfmt --edition 2021 --config-path fleet/native/.rustfmt.toml --config skip_children=true <file>` on each `.rs` file you change. The config sets the width of 140 columns, and `fleet/native/ijent/rust-toolchain.toml` pins the Rust version. `skip_children` stops a module root from reformatting files you did not touch. Old IJent code deviates, so a whole-workspace `cargo fmt` belongs in its own commit. See the Rust part of the `code-style` skill for the general Rust rules.

The [Quick Reference](../api/quick-reference.md) shows the calls for each rule.

## Reading Order

1. [Eel Architecture](../overview/architecture.md). Five minutes. It explains the model and the Eel and IJent split.
2. [Quick Reference](../api/quick-reference.md). The common calls.
   Read [Descriptor and Machine Identity](../api/eel-descriptor-and-machine.md) before descriptor comparisons, machine resolution, or API conversion.
3. [Two File System APIs](../overview/file-systems.md) and [EelPath and nio Path](../api/eel-path-and-nio-path.md) before you touch a path or a file.
4. [Exhaustive `when`](../api/exhaustive-when.md) before you check `EelOsFamily`, `EelPlatform`, or another sealed type or enum.
5. [Eel API Tutorial](../api/EelApi_Tutorial.md) when you need the full explanation.
6. [Module Layout](../internal/module-layout.md), [API Binary Compatibility Rules](../internal/api-compatibility.md), [Deprecation and Removal Policy](../internal/api-deprecation.md), [Mutable State Invariants](../internal/mutable-state-invariants.md), [Documenting Constants and Magic Numbers](../internal/constants.md), [Testing](../internal/testing.md), and [NIO Routing Internals](../internal/nio-routing.md) before you change Eel code.
7. [How to Design an Eel API](../internal/api-design.md) and [How to Add an Eel API](../internal/adding-api.md) before you add or change a declaration in an Eel API module.

## Where a New Document Goes

| Folder | Audience | Content |
| --- | --- | --- |
| `docs/overview/` | Everyone | Architecture, goals, design rationale. |
| `docs/api/` | API users | How to call Eel. No IJent internals. |
| `docs/internal/` | Eel and IJent developers | Module layout, tests, implementation details. |
| `docs/decisions/` | Eel and IJent developers | Decision records. One dated file per Eel-wide decision, named `YYYY-MM-DD-slug.md`. |
| `docs/agents/` | AI agents | Rules and reading order. Keep it short. |

Add one line for the new document to the `README.md` of its folder.

Document a declaration in KDoc on the declaration, not in `docs/`. Put the rationale for a change in the commit message.

## Writing Rules

Write every document in ASD-STE100 Simplified Technical English. Keep a sentence at or under 25 words. Use the active voice. Keep the articles. Use one term per concept: write "Eel", "IJent", "descriptor", "machine" as the code does.

Eel is a word, not an acronym. Write "Eel", not "EEL". Never expand it. "Execution Environment Layer" is a wrong expansion; remove it when you see it.

## Module Rules

- The API modules `intellij.platform.eel` and `intellij.platform.eel.nioFs` cannot depend on `core`. See [Module Layout](../internal/module-layout.md).
- Do not add code to `intellij.platform.eel.provider` by default.
- Before you add or change a public declaration in an Eel API module, read [How to Design an Eel API](../internal/api-design.md), then follow [How to Add an Eel API](../internal/adding-api.md). It names every implementation to update and the API dump to regenerate.
- A new or changed public declaration changes `api-dump-experimental.txt` in that module.
- Before you delete or replace a public Eel declaration, read [Deprecation and Removal Policy](../internal/api-deprecation.md). It names the window, the marker, and who decides.
- After you change a method with a `@GeneratedBuilder` argument, run `./tests.cmd --module intellij.platform.eel.codegen --test com.intellij.platform.eel.codegen.BuildersGeneratorTest` and commit the generated builders.
- Run the affected tests with `./tests.cmd --module intellij.platform.eel.tests --test <FQN>`.

## IJent

The IJent instructions live in `platform/ijent/docs/agents/README.md`. That file exists only in an ultimate checkout. The Rust agent has its own `fleet/native/ijent/AGENTS.md`.
For Eel and IJent performance experiments, follow `platform/ijent/docs/internal/performance-experiments.md` (not `notebook-for-experiment`).

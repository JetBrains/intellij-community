# How to Add an Eel API

**Audience:** a person or an AI agent who adds or modifies a method, an interface, or a type to `community/platform/eel*/`.

Read [How to Design an Eel API](api-design.md) first. That page holds the rules and the reasons. This page holds the steps and the commands.

## 1. Fix the Contract on Paper

Write these answers before you type code. They belong in the commit message later.

| Question | Answer shape |
| --- | --- |
| Which capability owns it? | An existing `Eel<Capability>Api`, or a new one. |
| Parameters | `EelPath`. A knob goes into an `Args` interface when it is optional, or when two parameters share a type. |
| Return type | The smallest type that carries the truth, with its OS-dependent shape. |
| Error set | The list of `sealed interface <Method>Error` members, and which implementation can produce each one. |
| Cost | Round-trips for one item, and for a large tree. State whether a batched form is needed. |
| Cancellation | What a caller sees when the call is cancelled or the agent dies. |
| Implementors | Local, IJent over gRPC, IJent fail-safe wrapper, NIO routing, test doubles. |

One change carries the contract, the local implementation, and the IJent implementation. A change that stops at the local host is an exception, and it needs an agreement with the maintainers before the work starts.

## 2. Write the Declaration

A method with a knob follows this shape. See the rules in [api-design.md](api-design.md#the-anatomy-of-a-method).

```kotlin
/**
 <what it does>. Similar to <os operation> on Unix and <os operation> on Windows.
 */
@CheckReturnValue
suspend fun copyFile(@GeneratedBuilder args: CopyFileArgs): EelResult<Unit, CopyFileError> =
  copyFile(source = args.source, target = args.target, overwrite = args.overwrite)

@Deprecated("Use the method with the builder")
@CheckReturnValue
suspend fun copyFile(source: EelPath, target: EelPath, overwrite: Boolean): EelResult<Unit, CopyFileError>

interface CopyFileArgs {
  val source: EelPath
  val target: EelPath
  val overwrite: Boolean get() = false
}

sealed interface CopyFileError : EelFsError {
  interface DoesNotExist : CopyFileError, EelFsError.DoesNotExist
  interface AlreadyExists : CopyFileError, EelFsError.AlreadyExists
  interface PermissionDenied : CopyFileError, EelFsError.PermissionDenied
  interface Other : CopyFileError, EelFsError.Other
}
```

For a new capability, add four declarations:

```kotlin
@ApiStatus.Experimental
interface EelClipboardApi {
  val descriptor: EelDescriptor
  // methods
}

interface EelClipboardPosixApi : EelClipboardApi
interface EelClipboardWindowsApi : EelClipboardApi
```

Then expose it as a property on `EelApi`, and narrow it in `EelPosixApi` and `EelWindowsApi` with a covariant `override val`. See [api-design.md](api-design.md#the-anatomy-of-an-interface).

Do not add the property to `EelDescriptor`. A new capability belongs to a live environment, so it goes on `EelApi`.

Create both refinements, even when only one of them gets methods. The empty refinement keeps the choice of the OS an exhaustive `when` over `EelOsFamily` everywhere else: a caller narrows the capability once, and a new OS family is a compile error rather than an `else` branch.

## 3. Regenerate the Builders

A parameter annotated `@GeneratedBuilder` needs a generated builder in `eel/gen-builders/`. Never write that file.

```bash
./tests.cmd --module intellij.platform.eel.codegen --test com.intellij.platform.eel.codegen.BuildersGeneratorTest
```

Commit the generated file with the source change. An uncommitted builder breaks every consumer build.

A stale `gen-builders/` is not left to a reviewer. `BuildersGeneratorTest` in `community/platform/eel/codegen/` generates and compares the builders, so it fails when a source change has no matching generated change. TeamCity runs it on any change under `community/platform/eel/**`.

## 4. Implement Every Implementation

A new abstract member fails the compile of each implementor. That list is the checklist. `EelFileSystemApi` has 23 implementors today, and they are not all in Eel.

| Layer | Where |
| --- | --- |
| Local, NIO-based | `community/platform/eel-impl/src/com/intellij/platform/eel/impl/local/LocalEelFileSystemApi.kt`: `NioBasedEelFileSystemApi`, `PosixNioBasedEelFileSystemApi`, `WindowsNioBasedEelFileSystemApi` |
| Local, per-OS entry | `community/platform/eel-impl/src/com/intellij/platform/eel/impl/local/LocalEelApiImpl.kt` |
| IJent client, gRPC | `platform/ijent/impl/src/com/intellij/platform/ijent/impl/base/GrpcIjentFileSystemPosixApi.kt`, `GrpcIjentFileSystemWindowsApi.kt` |
| IJent client, fail-safe wrapper | `community/platform/ijent/impl/src/com/intellij/platform/ijent/community/impl/IjentFailSafeFileSystemApi.kt` |
| IJent agent (Rust) | `fleet/native/ijent/` |
| NIO bridge | `community/platform/eel-nioFs/`, and the routing provider in `intellij.platform.core.nio.fs` |
| Test doubles in other teams | `community/platform/testFramework/junit5/eel/src/impl/EelTest*Api.kt`, `plugins/air/testFramework/eel/src/`, `plugins/air/frontback/sandbox/testSrc/FakeSandboxEelFileSystemApi.kt` |

Rules:

- A wrapper such as `IjentFailSafeFileSystemApi` must forward the new member, not swallow it. A wrapper that returns a canned value for an unimplemented member is a silent lie.
- An operation that a backend cannot do is a type decision, not an error value. `EelFsError` has no `Unsupported` category on purpose: the OS refinements and the narrow capability interfaces make the wrong call fail to compile. When part of a capability is missing, split the interface instead of adding a category.
- A new abstract member is added without a default body, and each implementor is fixed in the same change. A test double that must not receive the call throws: `error("Should not be called")` and `throw UnsupportedOperationException()` are the existing patterns. Do not put test logic into a production interface to spare a double.
- A member with a body on an interface is inherited by an implementor that does not override it. A hand-written wrapper therefore needs a forwarder of its own, or the body runs without the wrapper's policy. Kotlin's `by` clause generates a forwarder for every member of the interface, including one with a body; a wrapper that holds its delegate in a property and forwards by hand does not.

## 5. Test the Contract, Not One Implementation

The matrix lives in [Testing Eel](testing.md). Pick the framework:

| Goal | Use |
| --- | --- |
| A caller's code that calls Eel | `@TestApplicationWithEel` with an `EelHolder` parameter. It runs locally and against at least one IJent-based Eel. |
| Eel or IJent itself | `EelFixture` through `eelFixtures.eelTestFactory { }`. |

Choose the fixture sequence by the OS shape of the feature: `eelLocalFixtures`, `eelPosixFixtures`, `eelWindowsFixtures`, `ijentWslSaneFixtures`, `ijentDockerFixtures`.

```bash
./tests.cmd --module intellij.platform.eel.tests --test '<fully.qualified.TestClass>'
```

A test of a new operation must cover:

- The success case on more than one fixture. A local-only test proves nothing about the wire.
- Each declared error type. Assert the type, never the message text.
- Cancellation in the middle of the call, and a call after the agent dies.
- The OS edge cases: the root, a path with `..`, a Windows drive letter or UNC path, a symlink, and a name with a space or a non-ASCII character.
- The batched form against the single-item form, when both exist. They must agree.

TeamCity runs the Eel and IJent matrix against real targets in the "IJent Tests Aggregator" configuration, defined in `.teamcity/src/idea/nativeHelpers/buildTypes/ijent/IjentTestAggregator.kt`. It groups runs for Windows with WSL, Windows with Docker, Linux with Docker, and other pairs. A new test in that matrix reaches the targets once its fixture asks for one, for example `ijentWslSaneFixtures`.

## 6. Update the Dumps

The Eel modules publish API dumps:

| Module | Dump |
| --- | --- |
| `intellij.platform.eel` | `community/platform/eel/api-dump-experimental.txt` |
| `intellij.platform.eel-nioFs` | `community/platform/eel-nioFs/api-dump-experimental.txt` |
| `intellij.platform.eel-provider` | `community/platform/eel-provider/api-dump-experimental.txt` |

A new or changed public declaration changes a dump. `ApiCheckTest` compares a dump against the code, so a missing update stops the push; regenerate the dump in the same change, and read the diff, because an unintended signature change shows up there first.

An implementation module publishes no dump. `intellij.platform.eel.impl` has no `api-dump*.txt`, because an `impl` module is not public API. That is the rule for every `impl` module, not a gap in Eel.

## 7. Write the Documentation

- The KDoc on the declaration is the primary document. Follow [api-design.md](api-design.md#kdoc-of-a-declaration).
- Add or adjust a page in `docs/api/` when a caller needs to know about the operation, especially in `quick-reference.md` and in the file-system page.
- Add a line to `docs/agents/README.md` when the change creates a rule for a caller, for example "prefer `EelFiles.copy` to `java.nio.file.Files.copy`".
- Add the rule to [api-design.md](api-design.md) when the change adds a design rule. A rule that lives only in a review comment is lost.

A decision that had two or more viable options, and chose one, gets a record: an ADR. A decision that spans Eel needs one, for example the choice of one error channel, or the refusal of an `isLocal()` question. One method's shape needs no such record, because its KDoc and the commit message carry it. The record is short: the options, the reason for the choice, and what would reopen the decision.

Such records live in [`docs/decisions/`](../decisions/README.md), one file per decision. Its README states the file name, the head of a record, and its sections; the shape follows the IJent records in `fleet/native/ijent/docs/decisions/`.

## 8. Check the Consumers

Before a change to an existing signature, list the callers:

```bash
./community/tools/accio.cmd references <Name>
```

Rules:

- Never add, remove, or reorder a parameter of an existing method. Add an `Args` overload and deprecate the old one.
- Never change the return type of an existing method. Add a new method.
- A covariant narrowing is legal only in an OS refinement that already narrows that member.
- If a consumer compiles against the old form, deprecate it, keep it for two major releases, and say so in the commit message. Add `@ApiStatus.ScheduledForRemoval` in a later change, never in the change that deprecates. See [Deprecation and Removal Policy](api-deprecation.md).
- A method that one product compiles against gets the same window. That product is built from this repository, so a break in its sources fails the compile on push. What no check here sees is a plugin of that product built outside the repository, so tell that team before the removal lands.

## 9. Commit

Read the `commits` skill before the commit. The subject carries the YouTrack id and the area, like `IJPL-262243 Eel: Add typed download errors to the Eel HTTP API`. The body carries the reason and the evidence, not the code narration.

## What Usually Breaks

| Symptom | Cause |
| --- | --- |
| A consumer build fails with "unresolved reference" to a builder | `gen-builders/` was not regenerated or not committed. |
| A test double in another module fails to compile | A new abstract member. Fix the double in the same change; see step 4. |
| The feature works locally, fails in a remote environment | The IJent path or the NIO bridge was not implemented. |
| A test passes on macOS, fails on Windows | The test assumed POSIX separators or a single root. |
| An assertion on an error message fails in another build | The test matched text. Match the error type. |
| An API check fails | A dump in step 6 was not updated. |
| A call hangs in a UI flow | The method blocked a shared thread instead of detaching I/O. See IJPL-255368. |
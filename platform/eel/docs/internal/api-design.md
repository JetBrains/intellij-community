# How to Design an Eel API

**Audience:** a person or an AI agent who adds or changes a declaration in `community/platform/eel*/`. An API user does not need this page.

Related pages: [Module Layout](module-layout.md), [API Binary Compatibility Rules](api-compatibility.md), [Deprecation and Removal Policy](api-deprecation.md), [Testing](testing.md), [Exhaustive `when`](../api/exhaustive-when.md), [Documenting Constants](constants.md), [Mutable State Invariants](mutable-state-invariants.md), [Adding an Eel API](adding-api.md).

## The Open Questions

Rules also come from the code and the history. Such a rule cites its evidence: a file, a commit subject, or an issue id. Every cited id in this page is real. A rule with no evidence is a proposal, and it says so.

## What Shapes Every Rule

Five facts about Eel produce almost every rule below. A rule that ignores one of them fails later.

| # | Fact | Consequence |
| --- | --- | --- |
| 1 | One API serves the IDE host, a WSL distribution, a Docker container, and an SSH host. | A signature may not assume a shared file system, a shared clock, a shared user id, or a shared process table. |
| 2 | The target may be another machine. | Every call has latency, can fail, and can be cancelled. A round-trip per file is unacceptable. |
| 3 | The host OS and the target OS differ. | Code that runs against a target, an interface or an implementation of it, may not call `SystemInfo`, `File.separator`, or `OSUtil`. Branch on `EelPlatform` and `EelOsFamily` of the target, or ask the environment for its own `java.nio.file.FileSystem` through the `fileSystem` extension on `EelApi`. |
| 4 | Products, plugins, and 200+ modules compile against these classes. | No `data class`, no default arguments, no signature change without a deprecation. See [API Binary Compatibility Rules](api-compatibility.md). |
| 5 | Each interface has several implementations: local, IJent, and NIO routing. | A contract must hold in every implementation, and an error must be the same in every implementation. |

Fact 5 has a direct example. IJPL-253541, "IJent: ensure that all methods of `Eel*Api` rethrow the canonical error", made the IJent implementation map its errors to the one error type the local implementation already returned. A design that lets each implementation invent its own error breaks callers that work locally and fail remotely.

## Where a New Declaration Lives

| Kind | Home |
| --- | --- |
| Interface, value type, or enum in the contract | `intellij.platform.eel` (`eel/src/`), or `intellij.platform.eel.nioFs` for the `java.nio` bridge |
| Generated argument builders | `eel/gen-builders/`. Never edit by hand. |
| Local implementation | `intellij.platform.eel.impl` or `intellij.platform.eel.impl.base` |
| Project-level glue, blocking wrappers | `intellij.platform.eel.provider`. Do not add code there by default. |
| IJent client and agent | `community/platform/ijent/`, and `fleet/native/ijent/` for the Rust agent |

The API modules sit below `util` and `core`. The API cannot import `core`. That is why Eel has its own `EelFileInfo`, `EelPlatform`, and `EelOsFamily` instead of reusing a platform type. A new API type must be self-contained for the same reason.

## Names

| Kind | Pattern | Example |
| --- | --- | --- |
| Capability interface | `Eel<Capability>Api` | `EelFileSystemApi`, `EelExecApi`, `EelTunnelsApi`, `EelHttpApi`, `EelPrefetchApi` |
| OS-family refinement | `Eel<Capability>PosixApi`, `Eel<Capability>WindowsApi` | `EelFileSystemPosixApi` |
| Access to a capability | a lower-case property on `EelApi` | `fs`, `exec`, `tunnels`, `http`, `archive`, `platform`, `userInfo` |
| Marker for the IDE host | `Local<Thing>` | `LocalEelApi`, `LocalEelFileSystemApi`, `LocalEelDescriptor` |
| Argument object | `<method>Args` | `StatArgs`, `ListDirectoryWithAttrsArgs` |
| Error set of one method | `<Method>Error`, nested in the capability interface | `StatError`, `CreateDirectoryError` |
| Backend implementation | `<Backend>Api` | `IjentApi` |

Rules:

- One capability gets one interface. Do not add a method to an unrelated capability.
- Do not name a public method after a backend or a tool. `EelFileSystemApi.canonicalize` is correct; `realpath` or `wslList` is not. The OS-level name belongs in the KDoc, not in the identifier.
- An operation that only one OS family can serve belongs to the OS refinement, never to the base interface. POSIX owner and group numbers live in `EelPosixFileInfo.Permissions`, and Windows file attributes live in `EelWindowsFileInfo.Permissions`. Do not move a member to the base interface because one OS family gained it: `createSymbolicLink` sits in the POSIX refinement today, and Windows supports symbolic links too, so its home is an open decision.
- `@VisibleToClasses` marks a declaration that only a named owner may use. The Eel tree applies it per owner (commits "cleanup [eel]: `@VisibleToClasses` around …"). Use it for a hook that is technically public but not a contract.
- A carrier of one method's answer is named `<Method>Result`, as `ReadResult` is. The name says whose answer it is. A carrier in the tree with another name is kept as it is; a later change may rename it.

## The Anatomy of a Method

`EelFileSystemApi` is semi-closed, and both channels are allowed there today: a new method there may throw an exception with an `EelError` payload, or return `EelResult`. A new method anywhere else throws. See [Errors](#errors).

This is the current shape, from `EelFileSystemApi`:

```kotlin
/**
 * Similar to stat(2) and lstat(2). `symlinkPolicy` has an impact only on [EelFileInfo.type] if `path` points on a symlink.
 */
@CheckReturnValue
@Deprecated("Use the method with the builder")
suspend fun stat(path: EelPath, symlinkPolicy: SymlinkPolicy): EelResult<EelFileInfo, StatError>

/**
 * Similar to stat(2) and lstat(2). `symlinkPolicy` has an impact only on [EelFileInfo.type] if `path` points on a symlink.
 */
@CheckReturnValue
suspend fun stat(@GeneratedBuilder args: StatArgs): EelResult<EelFileInfo, StatError> =
  stat(path = args.path, symlinkPolicy = args.symlinkPolicy)

interface StatArgs {
  val path: EelPath
  val symlinkPolicy: SymlinkPolicy get() = SymlinkPolicy.DO_NOT_RESOLVE
}
```

Rules:

- Any operation that touches the environment is a `suspend fun`. Nothing in an API module blocks. A blocking wrapper lives in `intellij.platform.eel.provider`, for example `descriptor.toEelApiBlocking()`. The adapter code detaches blocking I/O from the caller's thread (IJPL-255368, "NIO channel adapters of Eel detach blocking I/O on Windows").
- A blocking adapter for a Java caller lives in a file of its own, named after what it adapts with a `Blocking` suffix. Do not put suspending code and its blocking twin in one file. No file in Eel follows this yet, so the first change that adds an adapter sets the pattern.
- `@CheckReturnValue` goes on every method that returns a result. A result the caller ignores hides a failure.
- A path parameter is `EelPath`, never `String` and never `java.nio.file.Path`. A `String` has no environment and no separator rules. The accepted exception is an argument that is not always a path: `ExecuteProcessOptions.exe` is a `String`, either an absolute path or a bare binary name that the environment resolves in its own `PATH`. Its KDoc names both shapes and the one case that resolves nothing, the Windows `lpApplicationName` path. State which shapes an argument may hold.
- No parameter gets a default value in API. An optional knob goes into an `Args` interface, where the default lives in the property getter. See [API Binary Compatibility Rules](api-compatibility.md).
- When a method has one path and one or more knobs, add the `Args` overload and keep the old one as `@Deprecated("Use the method with the builder")`. Products compile against the old signature.
- The default `Args` implementation delegates to the deprecated overload, as in the example. The deprecated overload is the only place the implementation must override. This keeps one abstract method per operation and avoids boilerplate (commit "refactor [eel]: Use delegation instead of manually written boilerplate").
- A method that walks many files gets a batched or streaming form. `listDirectoryWithAttrs` returns names with attributes in one call, and `EelPrefetchApi` streams a whole tree. One call must not cost one round-trip per entry.
- Cancellation is part of the contract. A method reports the Eel error; it does not leak a foreign `CancellationException` (IJPL-263344, "make `toEelApi()` throw the Eel error instead of a foreign `CancellationException`"). A method must also survive a peer that dies first (IJPL-258657, "`awaitProcessResult` survive closed pipe").
- The API of an environment never returns a handle that cannot cross a wire: no `InputStream`, no `FileDescriptor`, no `RandomAccessFile`. It returns `ByteBuffer`, `Flow`, or an Eel channel.
- Do not return a bare `Boolean` for a question with several reasons. `sameFile` returns `EelResult<Boolean, SameFileError>`, so a failure says why.
- A parameter or a return value that carries several values with no order is a `Collection`, not a `List`. A `List` promises an order that no implementation can keep, and a caller reads that promise. `listProcesses`, the roots and the globs of a search request, and `createDirectory(path, attributes)` say `List` today, and each carries a TODO.
- Use an `Args` interface with `@GeneratedBuilder` in two cases. The method has an optional argument, and an `Args` property keeps a Kotlin default argument out of the signature. Or the method has two arguments of the same type, where a caller can swap them without a compiler noticing.
- A new method may have only the `Args` form. A function that turns other arguments into an `Args` is allowed as an extension function, and it must not be a member of the interface. When an `Args` form replaces a method that took a trivial type, deprecate the older method.

## The Anatomy of an Interface

```kotlin
@ApiStatus.Experimental
interface EelPosixApi : EelApi {
  override val exec: EelExecPosixApi
  override val platform: EelPlatform.Posix
  override val userInfo: EelUserPosixInfo

  @get:ApiStatus.Internal
  override val fs: EelFileSystemPosixApi
}
```

Rules:

- A capability interface carries its environment. It exposes `descriptor`, and the file-system interface also exposes `user`. Identity travels with the object, so a method needs no extra environment parameter. See [Descriptor and Machine Identity](../api/eel-descriptor-and-machine.md).
- An OS refinement narrows by covariant override: a property type and a return type. `EelFileSystemPosixApi.stat` returns `EelPosixFileInfo` where the base returns `EelFileInfo`. A caller narrows the object once, then every method is already specific. Do not add `if (osFamily == Posix)` inside a method of a base interface.
- Do not parse an OS family from a string or from a name. Branch on the sealed type (commit "refactor [rdct]: do not manually parse `EelOsFamily`").
- `@ApiStatus.NonExtendable` marks an interface that only Eel implements. `EelError` and `EelDescriptor` carry it. A new interface that Eel implements should carry it too, because a consumer's implementation is a contract Eel cannot test.
- A method may be added to a `@NonExtendable` interface without a default body, since every implementation lives in this repository. An interface that a plugin may implement needs a default body.
- A `Local*` marker interface states "this is the IDE host". Use it for a genuine local-only shortcut. Ordinary code must treat local and remote the same, as the KDoc on `LocalEelApi` says.
- Do not add a question like `isLocal()` to an interface. One API serves a local and a remote environment, and that universality is the point of Eel. An `if` on locality in feature code is a smell that says the design went wrong earlier. A marker type is the accepted way to state locality, because it moves the choice to the type of the object instead of a branch.
- A hook that only a specific implementation may use gets `@OverrideOnly` plus `@VisibleToClasses`. `EelDescriptorWithoutNativeFileChooserSupport` and `EelDescriptorWithInteractiveDeployment` are that pattern: a marker interface that only a named set of descriptors may implement.
- A capability that only some backends have is asked, not guessed. `EelMachine.isConnected` (IJPL-257784) is such a question. Do not make a caller test connectivity by running an operation and catching an error.
- `EelDescriptor` describes how to reach an environment. It implements no capability interface, and a new capability goes on `EelApi`, not on `EelDescriptor`. Avoid adding a member to `EelDescriptor` when the description does not need it; this is a strong preference, not a rule.

## Values, Enums, and Sealed Types

- Prefer a named type over a `Pair` or a `Triple` in a new signature. `listDirectoryWithAttrs` returns `Collection<Pair<String, EelFileInfo>>` today; that is an accepted exception, not a pattern.
- `data class` is banned in API, in every module, even under `@ApiStatus.Internal`. Write a regular class with explicit `equals`, `hashCode`, and `toString`.
- A type with two or three shapes is a `sealed interface`. `EelPath` is sealed into `EelLocalPath` and `EelForeignPath`; `EelUnavailableException` is sealed (IJPL-253541). Sealing lets the platform reason about the set and lets the compiler check a `when`.
- Check a sealed type or an enum with an exhaustive `when`. Never use `is`, `as?`, `== Enum.Case`, or `else`. See [Exhaustive `when`](../api/exhaustive-when.md).
- An `enum class` is right when the set is closed, carries no data, and each value needs a paragraph. `SymlinkPolicy` is the model: three values, and `DO_NOT_RESOLVE` states the gain, "a bit more efficient". When a variant carries data, or when a new variant may appear without a code change, use a `sealed interface`.
- One value of an enum means one thing in every method that takes it. `listDirectoryWithAttrs` and `stat` document different behaviour for the same `SymlinkPolicy` value today. Both KDocs name the contradiction, and each carries a TODO. Do not add a third method that takes that value before one semantics is chosen.
- For a factory that a Java caller needs, write a `@JvmStatic` function on the companion object, with a capitalized name: `SymbolicLinkTarget.Absolute(path)`, `EelPath.parseOrNull(raw, descriptor)`.
- Numeric types must cover both OS families, and the KDoc states the reason. `EelApi.Pid.value` is `Long` because a Unix PID is int32 and a Windows PID is uint32. A time is stored as epoch nanos (IJPL-260315), and the unit is part of the name or the KDoc.
- A parse function comes in two forms: one that throws with the reason, and `…OrNull`. `EelPath.parse` and `EelPath.parseOrNull` show the pair. The throwing form names the input and the descriptor in the message (IJPL-257816, and commit "cleanup [platform]: Report descriptor in `EelPathException`").
- A numeric constant in API gets a comment that states whether the value is chosen at random or from measurement. See [Documenting Constants](constants.md).
- A `value class` does not go into Eel API. It changes the JVM signature of every function that takes or returns it, so adding one or removing one is a binary break recorded in the API dump. The `@GeneratedBuilder` argument objects and the IJent wire mapping work on declared types. The tree agrees: `@JvmInline` appears nowhere in `eel`, in `intellij.platform.core-api`, or in `intellij.platform.util`. Kotlin has also not settled the binary shape of an unqualified `value class` (OSIP-1369, KT-90265). A number or a handle that needs its own type stays a plain interface, as `EelApi.Pid` is.

## Case Sensitivity

Case sensitivity belongs to one directory, not to an environment. A case-sensitive ext4 directory and a case-insensitive mount of an NTFS drive at `/mnt/c` live in one environment, so the answer cannot sit on `EelDescriptor` or on `EelPath`. `EelFileInfo.Type.Directory.sensitivity` answers it today, with `SENSITIVE`, `INSENSITIVE`, and `UNKNOWN`.

Rules for a caller:

- Ask the directory, once, and keep the answer with that directory's stat. `LocalFileSystemEelUtil.fetchCaseSensitivityUsingEel` stats the parent, never the child: a stat of the child answers nothing when the child is a file, a symlink, or absent. `JavaHomeFinderEel` stats the user home once per environment and applies that answer everywhere — a per-environment shortcut this page does not recommend, accepted there because a JDK search rarely crosses a mount.
- Do not buy a second round-trip for the answer. It already rides on `stat`, and in batch on `EelPrefetchApi.statMany` and `prefetchDirectories`. A dedicated `caseSensitivity(path)` method adds a second cache key for one fact, and the prefetch cache keys stats already (IJPL-200302).
- Do not copy the answer into process-wide state. git4idea's `CaseSensitivityInfoHolder` keeps one `Boolean` and hashes branch names by it. Eel offers no such holder, and code that reaches for one must name the directory it asks.
- Do not probe by writing. The NIO fallback `FileSystemUtil.readParentCaseSensitivity` creates a sibling with toggled case and deletes it. An Eel answer must not create a file in a user's directory, which is one reason `LocalFileSystemBase.fetchCaseSensitivity` gates the Eel path behind `vfs.fetch.case.sensitivity.using.eel` (IJPL-204344).

A per-request case-sensitivity argument is right where Eel does the matching, and wrong where the OS does it.

| Method | What a case-sensitivity choice adds |
| --- | --- |
| `EelSearchApi.search` | The agent applies the filters, so a caller cannot fix the mode afterwards. Today `nameFilter` and `includeNameGlobs` match case-insensitively and `excludeGlobs` matches case-sensitively, whatever the file system is. A per-search `SENSITIVE` or `INSENSITIVE` choice makes all three follow one rule. |
| `move`, and `copy` between existing names | `Readme.md` to `README.md` is one system call on a sensitive directory and needs two steps on an insensitive one. VFS probes the parent and renames through a temporary name (`LocalFileSystemBase.fetchCaseSensitivity`). The KDoc must state what `ReplaceExistingDuringMove` does when source and target differ only by case, or `MoveArgs` gains a `CaseOnlyRename` choice. |
| `canonicalize` | `realpath(3)` may echo the spelling it was given. State in the KDoc which spelling the result carries, because a caller compares canonicalized paths. |
| `createFile`, `createDirectory`, `move` | An `AlreadyExists` error can report the spelling on disk when it differs only by case; the implementation has just looked at the name. VFS re-probes sensitivity after a create succeeds (`LocalFileSystemBase.createChildFile`). A `NameCollision` category is a candidate, not a decision. |
| `watchChanges`, `unwatch` | `PathChange.path` is a `String`, and its spelling is unspecified. Consumers match it against the roots they registered. A stated contract fixes this; a flag in the options does not. |

- Never add such an argument to `stat`, `listDirectory`, `openForReading`, `readFile`, `writeFile`, `delete`, or `sameFile`. The OS resolves the spelling for those calls, and a flag there promises behaviour the file system does not have. The `SymlinkPolicy` contradiction between `stat` and `listDirectoryWithAttrs` shows what one value with two meanings does.

TODO Q: which spelling must `PathChange.path` carry — the one on disk, or the one from the registered root? Consumers that compare the event path with the registered path exist today, and no owner has chosen.
TODO Q: does a name-collision failure earn a shared `EelFsError` category? The answer needs a caller that handles it as one case, and none names itself in this repository yet.

## Errors

Eel has two error channels today:

| Channel | Status | Use |
| --- | --- | --- |
| `EelResult<Success, Error>` | `@ApiStatus.Obsolete` and `@ApiStatus.Internal` | Existing file-system, process, and download methods |
| An exception with an `EelError` payload, such as `EelFsException` | Current | A call that cannot continue |

`EelError` is the type both channels carry. Its KDoc says it is "the typed error side of an `EelResult` and the payload carried by an `EelException`". It is `@ApiStatus.NonExtendable`, so only Eel declares an error type. Its one member, `EelError.Unknown`, is the fallback for anything unspecified.

Rules:

- An outcome the caller should handle is a typed error value, not an exception message. `ListDirectoryError.NotDirectory` is a design decision; "No such file or directory" is a string.
- Each method gets its own `sealed interface <Method>Error`. It composes the shared categories by multiple inheritance:
  ```kotlin
  sealed interface ListDirectoryError : EelFsError {
    interface DoesNotExist : ListDirectoryError, EelFsError.DoesNotExist
    interface PermissionDenied : ListDirectoryError, EelFsError.PermissionDenied
    interface NotDirectory : ListDirectoryError, EelFsError.NotDirectory
    interface Other : ListDirectoryError, EelFsError.Other
  }
  ```
  The method-specific type makes a `when` exhaustive for that call. The shared category lets one implementation map one `errno` once.
- The shared categories in `com.intellij.platform.eel.fs.EelFsError` are the starting point, not a closed list: `Other`, `DoesNotExist`, `AlreadyExists`, `PermissionDenied`, `NotDirectory`, `NotFile`, `UnknownFile`, `ReadOnlyFileSystem`, `NameTooLong`, `NotEnoughSpace`, `DirNotEmpty`. Add a category when a caller must handle it as one case and an implementation can produce it. How often the failure happens decides whether it earns a type.
- Do not add a category that one implementation cannot produce. If the local file system cannot report `NotFile` for a call, do not declare it for that call.
- Never branch on `message`. The KDoc on `EelFsError.message` says the text "can be written either in English or in the language of the server's locale", and it may hold text from the remote OS. `EelFsError` carries `where` and `message`; match on the type.
- Every implementation maps to the same error for the same condition (IJPL-253541).
- A method that may throw names those exceptions twice: `@Throws(…)` for the reader, and `@ThrowsChecked(…)` for `KotlinCheckedExceptionInspection`, which warns a caller that ignores them. The annotation is Eel's own (`ThrowsChecked.kt:41`), it is `@ApiStatus.Internal`, and it is kept in source only. It warns rather than breaking compilation, and suppressing the warning is allowed by design. `EelExecApi.spawnProcess` names `ExecuteProcessException` this way.
- Do not store an `EelResult` in a field or a collection, and do not add a new `EelResult` extension function. The KDoc on `EelResult` states this.

`EelException` replaces `EelResult`. `EelResult` existed to force a caller to look at the failure, because an exception in Kotlin is unchecked. `@ThrowsChecked` closes that gap, so the one advantage of `EelResult` is gone and its costs remain: two channels for one fact, and a signature that hides the failure. Do not add a new `EelResult` outside `EelFileSystemApi`. Do not uncomment the `EelError` bound on `EelResult` and fix usages for it: the deprecation is the stronger statement, so the bound stays commented.

## Streams and Bulk Work

- A large sequence is a `kotlinx.coroutines.flow.Flow`. A byte stream is an Eel receive channel. Do not return a `List` of a size you cannot bound.
- A method whose work is partly done returns the work and the failure with it. `walkDirectory` is the model: its `Flow` yields `WalkDirectoryEntryResult`, so one item can say "this entry failed" while the items before it stand. A caller that lists a directory that disappears mid-listing gets only an error today, and loses names it could have used; `listDirectory` and both `listDirectoryWithAttrs` forms carry a TODO.
- A bulk operation exists to cut round-trips, and the KDoc says so. The KDoc on `EelFileSystemApi` states that one call can turn O(N) round-trips into one RPC.
- A streaming method must bound its memory. Copy in fixed-size chunks. `EelLowLevelObjectsPool.directByteBuffers` is the shared pool: 128 KiB direct buffers, 50 of them, and its KDoc warns that use after `returnBack` causes a data race with no check. Such a surface is marked `@EelDelicateApi`.
- A cache sits under part of the file-system API, and listings and point stats share it (IJPL-200302, "Unify the prefetch cache: directory listings and point stats"). A new read method must state whether it consults that cache.
- A `Flow` applies backpressure: the writer suspends while the reader is behind, and that holds when the writer is an agent on another machine. Do not add a queue with a drop policy of your own. A lost entry is a wrong answer, not a slower answer.
- A large answer is not paginated today, and `Flow` stays: consumers are already built on it. A new method with a bounded answer should still ask whether one page with an explicit continuation is the better shape.
TODO Q: which future method gets one page plus a continuation, instead of a `Flow`? Answering it needs the cost of one call to an IJent agent, and no method has measured that yet.

## Stability Markers

| Marker | Meaning in Eel |
| --- | --- |
| `@ApiStatus.Experimental` | The default for new public Eel API. It may change. `EelApi` and the WSL, Docker, and SSH descriptors use it (IJPL-259921). |
| `@ApiStatus.Internal` | Eel internals only. A plugin must not call it. `fs` on `EelApi` is internal because users go through `java.nio`. |
| `@ApiStatus.Obsolete` | Do not use it, and Eel plans to remove it. `EelResult` carries it. |
| `@ApiStatus.ScheduledForRemoval` | The deprecated declaration goes in a stated window. Add it only after a deprecation, in a later change. No Eel declaration carries it today. |
| `@ApiStatus.NonExtendable` | Only Eel implements it. `EelError`, `EelDescriptor`. |
| `@OverrideOnly`, `@VisibleToClasses` | A hook for a named implementation or owner, not a contract. |
| `@EelDelicateApi` | Correct use needs care that the compiler cannot check. Object pools. |
| `@ThrowsChecked` | The exceptions a method may throw, for `KotlinCheckedExceptionInspection`. Internal, and kept in source only. |

Rules:

- New public Eel API starts `@ApiStatus.Experimental`. Do not add a plain public declaration.
- A deprecation message names the replacement, as `@Deprecated("Use the method with the builder")` does. A bare "TODO" in a signature is not a deprecation.
- Do not delete an API method in the same change that adds its replacement. The platform keeps a deprecated declaration for two major releases, and Eel follows that rule. See [Deprecation and Removal Policy](api-deprecation.md). IDEA-333683 is one instance of a longer window: "removed deprecated `TrustedProjectSettings` after 1-year deprecation cycle".

Nothing graduates today. `@ApiStatus.Experimental` is the marker for Eel API a plugin may call, and the choice of a stable marker is open work, tracked as IJPL-240983 by the area owner. A document like this one is one step of that work. Do not invent a marker, and do not claim a stability the work has not granted.

## KDoc of a Declaration

The Eel files follow one style. Copy it.

- Name the OS operation the method matches, for both families where they differ: "Similar to stat(2) and lstat(2)", "Corresponds to realpath(3) on Unix and GetFinalPathNameByHandle on Windows".
- State the difference from the Java analogue, because readers map the new API onto it: "Unlike [java.nio.file.Path.resolve], an absolute `other` is appended too."
- State an argument order that differs from a known tool: `createSymbolicLink` puts the target first, "like in `symlink(2)` … but opposite to `java.nio.file.spi.FileSystemProvider.createSymbolicLink`".
- Give a `kotlin` example with real values and the edge cases: the root, `..`, and a Windows drive letter. `EelPath.getChild` shows three throwing cases in four lines.
- State the OS-dependent shape of a return value: `getRoots` returns `/` on POSIX and the fixed drives on Windows (IJPL-261566).
- A `TODO` in KDoc states what is wrong and what will fix it, with an issue id. A `// todo` with no text is a defect.
- Put the reason for a change in the commit message, not in a comment. Document a declaration in its KDoc, not in `docs/`.

## Before You Write the Code

Answer these in the change description or in the plan:

| Question | Why it matters |
| --- | --- |
| What does it do on the local host, in WSL, in a container, and over SSH? | Fact 1 and fact 5. An untested environment breaks later. |
| What does it do on a Windows target from a Linux host? | Fact 3. Separator and drive assumptions hide here. |
| How many round-trips does it cost for one file, and for a tree of 10,000 files? | Fact 2. This decides the batched form. |
| What is the full error set, per implementation? | Fact 5. A missing error type forces a caller to match on text. |
| What happens on cancellation, and on a dead agent? | Fact 2. Half-finished state is the usual bug. |
| Does a caller need the result of a partial run? | Decides the shape of a failure. |
| Does an implementation already do this work for its own cache? | Avoids two caches and one inconsistent view. |
| Does a plugin compile against a signature you change? | Fact 4. See [Adding an Eel API](adding-api.md). |

## Review Checklist

- [ ] The name follows the table in [Names](#names), and no backend name appears in the contract.
- [ ] Every path is `EelPath`. Every environment-touching call is `suspend` and `@CheckReturnValue`.
- [ ] No `data class`, no default argument, no `Pair` for named data.
- [ ] Sealed types are checked with an exhaustive `when`.
- [ ] Each method has its own error set, built from shared categories, and no category is unimplementable.
- [ ] The KDoc names the OS operation, notes the difference from the Java analogue, and shows examples with edge cases.
- [ ] Local, IJent, and NIO-routed paths implement it, or the change states who implements what.
- [ ] Builders are regenerated and committed. See [Adding an Eel API](adding-api.md).
- [ ] Tests cover the contract in more than one implementation, including cancellation.
- [ ] An unordered group of values is a `Collection`, not a `List`.
- [ ] No `isLocal()`-style question is added; a `Local*` marker type carries locality.
- [ ] A method whose work can stop halfway returns the work it got and the error with it.
- [ ] A new capability is implemented for the local host and for IJent in one change, or the change states that a maintainer agreed to split it.

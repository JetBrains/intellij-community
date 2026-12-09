# NIO Integration in EelApi

This document explains how the Eel API integrates with Java's NIO file system and how it enables working with files in remote environments using standard Java APIs.

## Table of Contents

1. [Overview](#overview)
2. [EelPathUtils](#eelpathutils)
3. [Working with File Systems Through nio.Path](#working-with-file-systems-through-niopath)
4. [JBR Patches for io.File Compatibility](#jbr-patches-for-iofile-compatibility)

## Overview

The Eel API provides seamless integration with Java's NIO file system, allowing you to work with files in different environments (local, WSL, Docker, etc.) using standard Java APIs. This integration is achieved through several components:

- **EelPathUtils**: A utility class that provides methods for working with paths across different environments
- **EelFiles**: An optimized drop-in replacement for `java.nio.file.Files` that minimizes RPC calls in remote environments
- **EelFileUtils**: Optimized utility functions (such as `deleteRecursively`) that do not exist in `Files` or `EelFiles`
- **Path Conversion**: Functions to convert between EelPath and java.nio.file.Path (covered in [Path Conversion in EelApi](EelApi_Path_Conversion.md))
- **JBR Patches**: Modifications to JetBrains Runtime that enable java.io.File to work with remote file systems

## EelPathUtils

`EelPathUtils` is a utility class that provides methods for working with paths in the Eel API. It helps bridge the gap between local and remote file systems by providing methods that work consistently across different environments.

### Key Methods

**Note**: The utility class contains some obsolete methods like `isPathLocal()` and `isProjectLocal()` that expose implementation details and encourage machine-dependent code. These methods are not documented here as they should not be used in new code. The Eel API is designed to work uniformly across all environments.

#### expandUserHome

```kotlin
fun expandUserHome(eelDescriptor: EelDescriptor, path: String): Path
```

Expands the user home directory in paths, replacing "~" with the actual home directory path for the given EelDescriptor. This is useful for handling paths that use the tilde shorthand for the user's home directory.

**Example:**
```kotlin
// Expand a path with the user's home directory
val fullPath = EelPathUtils.expandUserHome(descriptor, "~/projects/myproject")
// If descriptor is WSL Ubuntu and home is /home/john:
// Result: \\wsl.localhost\Ubuntu\home\john\projects\myproject
```

The method correctly handles different forms:
- `~` → user's home directory
- `~/path` → home directory + path
- `~\path` → home directory + path (Windows-style)

#### createTemporaryFile

```kotlin
fun createTemporaryFile(
    project: Project?, 
    prefix: String = "", 
    suffix: String = "", 
    deleteOnExit: Boolean = true
): Path
```

Creates a temporary file in the appropriate environment based on the project. If the project is null or local, it creates a local temporary file. Otherwise, it creates a temporary file in the project's Eel environment.

**Example:**
```kotlin
// Create a temporary file for a Git commit message
val messageFile = EelProjectUtils.createTemporaryFile(project, "git-commit-", ".msg", true)
// For a WSL project: creates file in WSL temp directory
// For a local project: creates file in local temp directory
```

#### createTemporaryDirectory

```kotlin
fun createTemporaryDirectory(
    project: Project?, 
    prefix: String = "", 
    suffix: String = "", 
    deleteOnExit: Boolean = false
): Path
```

Similar to createTemporaryFile, but creates a directory instead.

**Example:**
```kotlin
// Create a temporary directory for build artifacts
val buildDir = EelProjectUtils.createTemporaryDirectory(project, "build-", "-temp")
```

#### getCommonDataFolder

```kotlin
fun getCommonDataFolder(project: Project): Path
```

Gets the OS-specific directory where data shared between IntelliJ-based IDEs is stored in the selected execution environment.

```kotlin
val commonDataFolder = EelSystemFolderUtils.getCommonDataFolder(project)
val machineIdFile = commonDataFolder.resolve(".rdMachineId")
```

#### getSystemFolder

```kotlin
fun getSystemFolder(project: Project): Path
fun getSystemFolder(eelDescriptor: EelDescriptor): Path
fun getSystemFolder(eel: EelApi): Path
```

Gets the system folder for a project, EelDescriptor, or EelApi, respectively. The system folder is where IDE-specific files are stored (configuration, caches, etc.).

**Example:**
```kotlin
// Get system folder for a project
val sysFolder = EelSystemFolderUtils.getSystemFolder(project)
// For WSL project: \\wsl.localhost\Ubuntu\home\user\.IdeaIC2024.3
// For local project: C:\Users\user\.IdeaIC2024.3

// Get system folder for a specific EEL
val eelApi = descriptor.toEelApi()
val sysFolder = EelSystemFolderUtils.getSystemFolder(eelApi)
```

#### transferLocalContentToRemote

```kotlin
fun transferLocalContentToRemote(
    source: Path,
    target: TransferTarget,
    fileAttributesStrategy: EelFileTransferAttributesStrategy = EelFileTransferAttributesStrategy.Copy
): Path
```

Synchronizes (transfers) local content from source to a remote environment. If the source is already non-local, no transfer is performed and the original source is returned.

**Target Types**:
- `TransferTarget.Temporary(descriptor)`: creates a temporary location in the remote environment. It returns `source` immediately when `descriptor` is `LocalEelDescriptor`.
- `TransferTarget.Explicit(descriptor) { source -> targetPath }`: resolves the target path on `descriptor` and transfers the content to it. When the resolver returns the source path, no transfer happens.
- `TransferTarget.Explicit(path)`: transfers to a specific path.
- `EelSystemFolderUtils.createTransferTarget(descriptor, relativeDirectory)`: stages the content under `<system folder>/<relativeDirectory>/<file name>` of the remote IDE. For a local descriptor it returns `source`.

**Re-synchronization**:

Every target carries a `resyncOnEachCall` flag. Every form that lets you omit the flag uses `TransferTarget.DEFAULT_RESYNC_ON_EACH_CALL`, which is `true`. Each call then walks the source content and repairs the target, so a target that another process edited or deleted becomes correct again.

Pass `resyncOnEachCall = false` when the transferred content never changes. Repeated calls in the same `EelApi` session then reuse the target of an earlier call while it still exists, and skip that content walk.

**Example:**
```kotlin
// Transfer local JAR to a temporary location in a Docker container
val localJar = Path.of("C:\\workspace\\app.jar")
val dockerDescriptor = dockerContainer.getEelDescriptor()

val remoteJar = EelPathUtils.transferLocalContentToRemote(
    source = localJar,
    target = TransferTarget.Temporary(dockerDescriptor)
)
// remoteJar now points to the file inside Docker container

// Or stage persistently under a relative directory in the remote IDE system folder
val stagedJar = EelPathUtils.transferLocalContentToRemote(
    source = localJar,
    target = EelSystemFolderUtils.createTransferTarget(dockerDescriptor, Path.of("my-tool/v1"))
)

// A JAR that never changes: reuse the staged copy instead of walking it on every call
val stableJar = EelPathUtils.transferLocalContentToRemote(
    source = localJar,
    target = EelSystemFolderUtils.createTransferTarget(dockerDescriptor, Path.of("my-tool/v1"), resyncOnEachCall = false)
)

// Or transfer to a specific location
val specificTarget = TransferTarget.Explicit(
    Path.of("\\docker\\container123\\opt\\app\\app.jar")
)
val remoteExplicitJar = EelPathUtils.transferLocalContentToRemote(localJar, specificTarget)
```

**File Attributes Strategy**:
- `FileTransferAttributesStrategy.Copy`: Copy attributes from source
- `FileTransferAttributesStrategy.Ignore`: Don't copy attributes

## Working with File Systems Through nio.Path

Once you have a `java.nio.file.Path` object (either created directly or converted from an `EelPath`), you can use it to work with files and directories across environments.

### Performance: Prefer EelFiles and EelFileUtils Over java.nio.file.Files

Various `java.nio.file.Files` functions work seamlessly with Eel, but they can be suboptimal in performance. Standard `Files` operations can trigger multiple sequential RPC requests to IJent for a single file operation.

IntelliJ Platform provides two optimized utility classes:

- `com.intellij.platform.eel.fs.EelFiles`: An optimized drop-in replacement for `java.nio.file.Files`. Functions in `EelFiles` have the same signatures and behavior as in `java.nio.file.Files`. They optimize remote execution by transferring file contents in a single RPC round-trip where possible. When an alias exists in `EelFiles`, prefer `EelFiles`.
- `com.intellij.platform.eel.fs.EelFileUtils`: Optimized functions that do not exist in `Files` or `EelFiles`. For example, `deleteRecursively` deletes a file or directory tree efficiently in remote environments. Use `EelFileUtils` instead of manual iteration or older platform utilities.

Standard `java.nio.file.Files` is fully supported anyway. Use it as a fallback when an operation is absent from both `EelFiles` and `EelFileUtils`.

### Reading and Writing Files

Prefer `EelFiles` and `EelFileUtils` when operating on files and directories:

```kotlin
import com.intellij.platform.eel.fs.EelFiles
import com.intellij.platform.eel.fs.EelFileUtils
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// Read file content (optimized for Eel)
val content = EelFiles.readString(path)
val bytes = EelFiles.readAllBytes(path)

// Write file content (optimized for Eel)
EelFiles.write(path, bytes)

// Delete recursively (optimized for Eel, not in Files or EelFiles)
EelFileUtils.deleteRecursively(path)

// Operations without an EelFiles or EelFileUtils alias use java.nio.file.Files:
Files.copy(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING)
Files.delete(path)
```

### Working with Directories

```kotlin
// Create a directory
Files.createDirectory(path)

// List files in a directory
Files.list(path).use { stream ->
    stream.forEach { file ->
        println(file)
    }
}

// Walk a directory tree
Files.walk(path).use { stream ->
    stream.forEach { file ->
        println(file)
    }
}
```

### File Attributes

```kotlin
// Check if a file exists
val exists = Files.exists(path)

// Get file size
val size = Files.size(path)

// Get last modified time
val lastModified = Files.getLastModifiedTime(path)

// Check if a path is a directory
val isDirectory = Files.isDirectory(path)

// Read all attributes at once (more efficient)
val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
println("Size: ${attrs.size()}, Modified: ${attrs.lastModifiedTime()}")
```

## JBR Patches for io.File Compatibility

JetBrains Runtime (JBR) includes patches that allow the older `java.io.File` API to work with remote file systems through the NIO API. This feature is **enabled by default** (controlled by the VM option `-Djbr.java.io.use.nio=true`).

With this feature enabled, legacy code using `java.io.File` works with remote file systems without modification. You don't need to convert between `java.io.File` and `java.nio.file.Path` in your code, and file operations behave consistently regardless of which API you use.

```kotlin
// Example: Working with a file in a Docker container using java.io.File
val containerPath = "\\\\docker\\containerId\\app\\data\\file.txt"
val file = java.io.File(containerPath)
val content = file.readText()
file.writeText("Hello from Docker!")
```

### How It Works

When the JBR patch is enabled:

1. Operations on `java.io.File` are intercepted by the JBR runtime
2. These operations are forwarded to the corresponding NIO methods
3. The NIO methods use the appropriate file system provider (which may be a custom provider for remote environments)
4. The result is returned to the original `java.io.File` operation

This allows seamless integration between legacy code using `java.io.File` and the modern NIO-based EEL API.

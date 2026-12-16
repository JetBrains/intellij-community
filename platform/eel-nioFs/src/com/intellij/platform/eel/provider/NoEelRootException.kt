// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.provider

import com.intellij.platform.eel.path.EelPathException
import org.jetbrains.annotations.ApiStatus

/**
 * No Eel file-system root can hold [raw], so a conversion of it has nothing to resolve it against. [asEelPath] throws this
 * exception.
 *
 * Two states cause it:
 * - the machine of the path has no root at all, because its descriptor is not an
 *   [com.intellij.platform.eel.EelPathBoundDescriptor];
 * - the root of the machine does not contain the path, because the two have different NIO roots, see
 *   [java.nio.file.Path.relativize]. This needs Windows: a POSIX file system has only the `/` root.
 *
 * The exception extends [EelPathException], so one `catch` covers a malformed path string and a missing root. A caller that
 * still needs to work with the path can fall back to plain `java.nio`.
 */
@ApiStatus.Experimental
class NoEelRootException(raw: String, reason: String) : EelPathException(raw, reason)

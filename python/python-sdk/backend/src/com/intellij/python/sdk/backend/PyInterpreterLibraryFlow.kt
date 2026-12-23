// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.backend

import com.intellij.openapi.util.registry.Registry
import org.jetbrains.annotations.ApiStatus

private const val INTERPRETER_LIBRARY_FLOW_KEY = "python.interpreter.library.entries"
private const val MIGRATION_CLEANUP_KEY = "python.interpreter.library.migration.cleanup"

/**
 * Whether a module names its interpreter by its interpreter library entry, `Python: <owner>:<ref>`, and every reader
 * reads that entry. The `python.interpreter.library.entries` registry key turns it on. When it is off, a module names
 * its interpreter by its Python SDK, as an older build does, and the readers read that SDK.
 *
 * The key needs a restart, so one session keeps one flow.
 */
@ApiStatus.Internal
fun isInterpreterLibraryFlowEnabled(): Boolean = Registry.`is`(INTERPRETER_LIBRARY_FLOW_KEY, true)

/**
 * Whether the migration of the SDK references of an older build also removes them: the Python SDK of a module, the Python
 * project SDK, the Python facet and the source roots that the older build transferred from the SDK. The
 * `python.interpreter.library.migration.cleanup` registry key turns it on.
 *
 * Off, the migration only adds the interpreter library entry, and the `.iml` keeps what an older build reads. So one
 * `.iml` serves an older build and this one during an upgrade (PY-95160). The interpreter library flow ignores the
 * references that stay, see [isIgnoredInterpreterEntry].
 */
@ApiStatus.Internal
fun isInterpreterMigrationCleanupEnabled(): Boolean = Registry.`is`(MIGRATION_CLEANUP_KEY, false)

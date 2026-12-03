// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import kotlinx.coroutines.Job
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/**
 * The startup content is the main content of the editor area of a project frame after the startup restore of its editors.
 *
 * Each kind of startup content has its own startup activity. A text editor ends `editor restoring till paint` at the first paint of its
 * text, and the daemon tells the start-up report that the content is ready after the highlighting. A non-text editor and an editor
 * empty state end their activity at their first paint, unless their component has this marker in
 * [FileEditorManagerKeys.STARTUP_CONTENT].
 *
 * With the marker, the editor area waits for [ready]. At the first paint after that, it reports the activity [activityName] from the
 * start of the restore, and it tells the start-up report that the content is ready. Complete [ready] also when the content cannot be
 * shown, for example when its load fails. A cancelled [ready] counts as complete. The editor area waits for at most 30 seconds, and
 * then it reports no activity.
 *
 * When several kinds paint, for example a text editor in a split beside a chat, the first kind that the editor area reports wins.
 */
@ApiStatus.Internal
class StartupContent(
  @JvmField val activityName: @NonNls String,
  @JvmField val ready: Job,
)

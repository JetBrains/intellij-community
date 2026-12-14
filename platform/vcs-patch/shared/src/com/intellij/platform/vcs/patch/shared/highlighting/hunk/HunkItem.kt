// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.hunk

import com.intellij.openapi.diff.impl.patch.PatchLine

/** A line of a hunk from [start] to [end], and its line break from [end] to [breakEnd]. */
internal class HunkLine(val kind: PatchLine.Type, val start: Int, val end: Int, val breakEnd: Int)

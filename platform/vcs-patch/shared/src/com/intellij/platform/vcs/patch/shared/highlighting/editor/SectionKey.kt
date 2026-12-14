// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

/**
 * The file name, the format, the body length and the body hash of a hunk section.
 * Two bodies with one key can differ, so a hit also compares the body text.
 */
internal data class SectionKey(val fileName: String?, val unified: Boolean, val length: Int, val hash: Long)

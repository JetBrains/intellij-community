// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.lang.Language

/**
 * The language of a patch file in the unified diff, the context diff or the Git format.
 */
internal object PatchLanguage : Language("Patch")

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTNode
import org.jetbrains.annotations.ApiStatus

/**
 * The base class of the composite PSI elements of a patch: [PatchFileSection], [PatchHunk] and [PatchPathLine].
 *
 * The class is public, because the frontend and shared modules do not see an `internal` declaration of this module.
 */
@ApiStatus.Internal
abstract class PatchElement internal constructor(node: ASTNode) : ASTWrapperPsiElement(node)

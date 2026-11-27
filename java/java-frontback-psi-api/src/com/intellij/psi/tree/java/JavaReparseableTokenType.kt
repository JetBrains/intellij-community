// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.tree.java

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.tree.IReparseableLeafElementType
import org.jetbrains.annotations.ApiStatus

/**
 * A Java token whose leaf gets a new text without a reparse of the file, if the [JavaLeafReparser] service accepts the new text.
 * Without the service, the platform reparses the file.
 */
@ApiStatus.Internal
class JavaReparseableTokenType(debugName: String) : IJavaElementType(debugName), IReparseableLeafElementType<ASTNode> {
  override fun reparseLeaf(leaf: ASTNode, newText: CharSequence): ASTNode? {
    val reparser = ApplicationManager.getApplication()?.getService(JavaLeafReparser::class.java) ?: return null
    return reparser.reparseLeaf(leaf, newText)
  }
}

/**
 * Gives a leaf of a [JavaReparseableTokenType] a new text.
 * The Java PSI implementation provides this application service.
 */
@ApiStatus.Internal
interface JavaLeafReparser {
  /**
   * Returns a new leaf with [newText], or null if the platform must reparse a larger node.
   * See [IReparseableLeafElementType.reparseLeaf].
   */
  fun reparseLeaf(leaf: ASTNode, newText: CharSequence): ASTNode?
}

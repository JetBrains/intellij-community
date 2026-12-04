// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.test.util

import com.intellij.xdebugger.XDebuggerTestUtil
import com.intellij.xdebugger.XTestValueNode
import com.intellij.xdebugger.frame.XValue
import com.intellij.xdebugger.frame.XValuePlace
import com.intellij.xdebugger.frame.presentation.XValuePresentation
import javax.swing.Icon

/**
 * Computes the tree presentation of this value and waits for a presentation that is not temporary.
 *
 * [XTestValueNode.waitFor] returns after the first presentation.
 * At that time, an asynchronous part of the label can be missing, for example the array length in `int[2]`.
 */
internal fun XValue.computeNonTemporaryPresentation(): XTestValueNode {
    val node = NonTemporaryXTestValueNode()
    computePresentation(node, XValuePlace.TREE)
    node.waitFor(XDebuggerTestUtil.TIMEOUT_MS.toLong())
    return node
}

private class NonTemporaryXTestValueNode : XTestValueNode() {
    override fun applyPresentation(icon: Icon?, valuePresentation: XValuePresentation, hasChildren: Boolean) {
        // Check the flag first: the type and the value of a presentation can change until the flag is false
        if (valuePresentation.isTemporary) return
        super.applyPresentation(icon, valuePresentation, hasChildren)
    }
}

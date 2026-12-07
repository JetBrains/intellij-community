// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.render

import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.ui.tree.NodeDescriptor
import com.intellij.debugger.ui.tree.render.ChildrenBuilder
import com.intellij.debugger.ui.tree.render.CompoundReferenceRenderer
import com.sun.jdi.ClassType
import com.sun.jdi.Type
import com.sun.jdi.Value
import org.jetbrains.kotlin.idea.debugger.KotlinClassRenderer
import org.jetbrains.kotlin.idea.debugger.core.KotlinDebuggerCoreBundle
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind
import java.util.concurrent.CompletableFuture

/**
 * Renders an instance of `kotlin.UByte`, `kotlin.UShort`, `kotlin.UInt` or `kotlin.ULong` like a value of a primitive type:
 * with the label of [KotlinClassRenderer], but with no type label and no children.
 * The only child would be the signed underlying value, for example `data: int = -1` for `4294967295u`.
 * [KotlinClassRenderer] does not apply to these types, see [isUnsignedNumberType].
 */
internal class KotlinUnsignedNumberRenderer private constructor(classRenderer: KotlinClassRenderer) :
    CompoundReferenceRenderer(KotlinDebuggerCoreBundle.message("renderer.kotlin.unsigned.number"), classRenderer, classRenderer) {

    constructor() : this(KotlinClassRenderer())

    init {
        isShowType = false
        isEnabled = true
        setIsApplicableChecker { type -> CompletableFuture.completedFuture(type.isUnsignedNumberType()) }
    }

    override fun isExpandableAsync(value: Value?, evaluationContext: EvaluationContext?, parentDescriptor: NodeDescriptor?): CompletableFuture<Boolean> =
        CompletableFuture.completedFuture(false)

    // An expanded node asks for children after a switch from a renderer with children, so the answer must come
    override fun buildChildren(value: Value?, builder: ChildrenBuilder, evaluationContext: EvaluationContext?) {
        builder.setChildren(emptyList())
    }
}

/**
 * Returns `true` if this type is `kotlin.UByte`, `kotlin.UShort`, `kotlin.UInt` or `kotlin.ULong`.
 */
internal fun Type?.isUnsignedNumberType(): Boolean = this is ClassType && UnsignedArrayKind.isUnsignedNumber(name())

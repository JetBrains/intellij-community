// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.render

import com.intellij.debugger.DebuggerContext
import com.intellij.debugger.engine.DebugProcess
import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.ui.tree.DebuggerTreeNode
import com.intellij.debugger.ui.tree.NodeDescriptor
import com.intellij.debugger.ui.tree.ValueDescriptor
import com.intellij.debugger.ui.tree.render.ChildrenBuilder
import com.intellij.debugger.ui.tree.render.DescriptorLabelListener
import com.intellij.debugger.ui.tree.render.NodeRendererImpl
import com.intellij.psi.PsiElement
import com.sun.jdi.ArrayReference
import com.sun.jdi.ClassType
import com.sun.jdi.ObjectReference
import com.sun.jdi.Type
import com.sun.jdi.Value
import org.jetbrains.kotlin.idea.debugger.core.KotlinDebuggerCoreBundle
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayRenderer
import java.util.concurrent.CompletableFuture

/**
 * Renders an instance of `kotlin.UByteArray`, `kotlin.UShortArray`, `kotlin.UIntArray` or `kotlin.ULongArray`
 * as [UnsignedArrayRenderer] renders the underlying array.
 * Such an instance is a box, for example the result of an evaluated expression or an element of a `List<UByteArray>`.
 */
internal class KotlinBoxedUnsignedArrayRenderer :
    NodeRendererImpl(KotlinDebuggerCoreBundle.message("renderer.kotlin.unsigned.array"), true) {

    private val arrayRenderers = UnsignedArrayKind.entries.associateWith { UnsignedArrayRenderer(it) }

    override fun getUniqueId(): String = "KotlinBoxedUnsignedArrayRenderer"

    override fun isApplicable(type: Type?): Boolean = type.isBoxedUnsignedArrayType()

    /** Returns the renderer of the underlying array of [value] and the array, or `null` if [value] is not a box. */
    private fun underlyingArray(value: Value?): Pair<UnsignedArrayRenderer, ArrayReference>? {
        val instance = value as? ObjectReference ?: return null
        val type = instance.referenceType()
        val kind = UnsignedArrayKind.of(type.name()) ?: return null
        val field = type.fieldByName(STORAGE_FIELD_NAME) ?: return null
        val array = instance.getValue(field) as? ArrayReference ?: return null
        return arrayRenderers.getValue(kind) to array
    }

    override fun calcLabel(descriptor: ValueDescriptor, evaluationContext: EvaluationContext, listener: DescriptorLabelListener): String {
        val (renderer, array) = underlyingArray(descriptor.value) ?: return descriptor.value?.toString() ?: "null"
        return renderer.valueLabel(array)
    }

    override fun calcIdLabel(descriptor: ValueDescriptor, process: DebugProcess, labelListener: DescriptorLabelListener): String? {
        val (renderer, array) = underlyingArray(descriptor.value) ?: return super.calcIdLabel(descriptor, process, labelListener)
        if (!isShowType) return null
        return renderer.idLabel(array.length(), (descriptor.value as ObjectReference).uniqueID())
    }

    override fun buildChildren(value: Value?, builder: ChildrenBuilder, evaluationContext: EvaluationContext) {
        val (renderer, array) = underlyingArray(value) ?: return builder.setChildren(emptyList())
        renderer.buildChildren(array, builder, evaluationContext)
    }

    override fun isExpandableAsync(value: Value?, evaluationContext: EvaluationContext?, parentDescriptor: NodeDescriptor?): CompletableFuture<Boolean> =
        CompletableFuture.completedFuture((underlyingArray(value)?.second?.length() ?: 0) > 0)

    // An element is an element of the underlying array, and an unsigned array has the same index operator
    override fun getChildValueExpression(node: DebuggerTreeNode, context: DebuggerContext): PsiElement? =
        arrayRenderers.values.first().getChildValueExpression(node, context)

    private companion object {
        /** The field of `kotlin.UByteArray` and the other unsigned array classes that holds the underlying array. */
        const val STORAGE_FIELD_NAME = "storage"
    }
}

/** Returns `true` if this type is `kotlin.UByteArray`, `kotlin.UShortArray`, `kotlin.UIntArray` or `kotlin.ULongArray`. */
internal fun Type?.isBoxedUnsignedArrayType(): Boolean = this is ClassType && UnsignedArrayKind.of(name()) != null

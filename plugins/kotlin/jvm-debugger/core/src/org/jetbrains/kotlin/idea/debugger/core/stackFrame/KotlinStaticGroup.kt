// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.engine.JavaStaticGroup
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.ui.impl.watch.FieldDescriptorImpl
import com.intellij.debugger.ui.impl.watch.NodeManagerImpl
import com.intellij.debugger.ui.impl.watch.StaticDescriptorImpl
import com.sun.jdi.Field
import org.jetbrains.kotlin.idea.debugger.core.underlyingValueClassFqName

/**
 * The static fields of the class of a frame.
 * The field of a top-level property, an object property or a companion property of an inline class type
 * shows an instance of the inline class, see [ValueClassFieldData].
 */
internal class KotlinStaticGroup(
    private val staticDescriptor: StaticDescriptorImpl,
    private val evaluationContext: EvaluationContextImpl,
    private val nodeManager: NodeManagerImpl
) : JavaStaticGroup(staticDescriptor, evaluationContext, nodeManager) {
    override fun createFieldDescriptor(field: Field): FieldDescriptorImpl {
        val valueClassFqName = field.underlyingValueClassFqName(evaluationContext) ?: return super.createFieldDescriptor(field)
        return nodeManager.getDescriptor(staticDescriptor, ValueClassFieldData(null, field, valueClassFqName))
    }
}

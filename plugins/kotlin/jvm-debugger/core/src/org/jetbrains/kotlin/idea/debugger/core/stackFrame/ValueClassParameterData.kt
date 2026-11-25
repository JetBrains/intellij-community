// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.DebuggerManagerEx
import com.intellij.debugger.engine.JavaValue
import com.intellij.debugger.engine.JavaValueModifier
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.impl.descriptors.data.DescriptorData
import com.intellij.debugger.impl.descriptors.data.DisplayKey
import com.intellij.debugger.impl.descriptors.data.SimpleDisplayKey
import com.intellij.debugger.jdi.LocalVariableProxyImpl
import com.intellij.debugger.ui.impl.watch.FieldDescriptorImpl
import com.intellij.debugger.ui.impl.watch.LocalVariableDescriptorImpl
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.frame.XValueModifier
import com.sun.jdi.ClassType
import com.sun.jdi.Field
import com.sun.jdi.ObjectReference
import com.sun.jdi.PrimitiveType
import com.sun.jdi.Type
import com.sun.jdi.Value
import org.jetbrains.kotlin.idea.debugger.base.util.decodeValueClassVariableName
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind.Companion.toUnsignedUnderlyingValue
import org.jetbrains.kotlin.idea.debugger.core.ValueClassRef
import org.jetbrains.kotlin.idea.debugger.core.boxValueClassValue
import org.jetbrains.kotlin.idea.debugger.core.findValueClassRef
import org.jetbrains.kotlin.idea.debugger.core.setUnsignedArrayRenderer
import org.jetbrains.kotlin.idea.debugger.core.unboxValueClassValue
import org.jetbrains.kotlin.load.java.ValueClassParameterNames

/**
 * A local variable that holds the underlying value of the inline class [classFqName], see [ValueClassParameterNames].
 * The local variable of a captured `var` holds a `Ref` with the underlying value, see [ValueClassRef].
 * The variables view shows the variable as an instance of the inline class.
 */
data class ValueClassParameterData(
    val localVariable: LocalVariableProxyImpl,
    val classFqName: String
) : DescriptorData<LocalVariableDescriptorImpl>() {
    override fun createDescriptorImpl(project: Project): LocalVariableDescriptorImpl =
        ValueClassParameterDescriptorImpl(project, localVariable, classFqName)

    override fun getDisplayKey(): DisplayKey<LocalVariableDescriptorImpl> = SimpleDisplayKey(classFqName + "#" + localVariable.name())
}

internal class ValueClassParameterDescriptorImpl(
    project: Project,
    localVariable: LocalVariableProxyImpl,
    private val classFqName: String
) : LocalVariableDescriptorImpl(project, localVariable) {
    private var valueClassType: ClassType? = null
    private var valueClassRef: ValueClassRef? = null

    private val unsignedArrayKind = UnsignedArrayKind.of(classFqName)

    override fun calcValue(evaluationContext: EvaluationContextImpl?): Value? {
        val slotValue = super.calcValue(evaluationContext)
        val ref = evaluationContext?.let { findValueClassRef(it, classFqName, slotValue, localVariable.typeName()) }
        valueClassRef = ref
        val underlyingValue = if (ref != null) ref.value else slotValue
        if (unsignedArrayKind != null) {
            setUnsignedArrayRenderer(this, unsignedArrayKind)
            return underlyingValue
        }
        val variable = localVariable
        val instance = if (evaluationContext != null && variable.frame.isLocalVariableVisible(variable)) {
            boxValueClassValue(evaluationContext, classFqName, underlyingValue)
        } else {
            null
        }
        valueClassType = instance?.type
        return if (instance != null) instance.value else underlyingValue
    }

    override fun getDeclaredType(): String? = unsignedArrayKind?.arrayClassFqName ?: valueClassType?.name() ?: super.getDeclaredType()

    override fun isPrimitive(): Boolean = valueClassType == null && super.isPrimitive()

    override fun getModifier(value: JavaValue): XValueModifier = object : JavaValueModifier(value) {
        override fun setValueImpl(expression: XExpression, callback: XModificationCallback) {
            val variable = localVariable
            val debuggerContext = DebuggerManagerEx.getInstanceEx(project).context
            set(expression, callback, debuggerContext, object : SetValueRunnable {
                override fun setValue(evaluationContext: EvaluationContextImpl, newValue: Value?) {
                    // The slot holds the underlying value, so a new instance of the inline class needs unboxing.
                    // An unsigned slot accepts any integer, for example 255u, which has the type UInt, for a UByte.
                    val ref = valueClassRef
                    val slotType = ref?.element?.type() ?: variable.type
                    val unsignedValue = if (slotType is PrimitiveType) toUnsignedUnderlyingValue(evaluationContext, classFqName, newValue) else null
                    val underlyingValue = unsignedValue ?: unboxValueClassValue(evaluationContext, classFqName, newValue)
                    if (ref != null) {
                        ref.setValue(preprocessValue(evaluationContext, underlyingValue, slotType))
                    } else {
                        debuggerContext.frameProxy?.setValue(variable, preprocessValue(evaluationContext, underlyingValue, slotType))
                    }
                    update(debuggerContext)
                }

                override fun getLType(): Type = valueClassRef?.element?.type() ?: variable.type
            })
        }
    }
}

/**
 * A field that holds the underlying value of the inline class [classFqName], see [decodeValueClassVariableName].
 * A lambda or a local class stores a captured value in such a field.
 * The field of a captured `var` holds a `Ref` with the underlying value, see [ValueClassRef].
 * The variables view shows the field as an instance of the inline class.
 */
internal class ValueClassFieldDescriptorImpl(
    project: Project,
    obj: ObjectReference,
    field: Field,
    private val classFqName: String
) : FieldDescriptorImpl(project, obj, field) {
    private var valueClassType: ClassType? = null
    private val unsignedArrayKind = UnsignedArrayKind.of(classFqName)

    override fun calcValue(evaluationContext: EvaluationContextImpl?): Value? {
        val fieldValue = super.calcValue(evaluationContext)
        val ref = evaluationContext?.let { findValueClassRef(it, classFqName, fieldValue, field.typeName()) }
        val underlyingValue = if (ref != null) ref.value else fieldValue
        if (unsignedArrayKind != null) {
            setUnsignedArrayRenderer(this, unsignedArrayKind)
            return underlyingValue
        }
        val instance = evaluationContext?.let { boxValueClassValue(it, classFqName, underlyingValue) }
        valueClassType = instance?.type
        return if (instance != null) instance.value else underlyingValue
    }

    override fun getDeclaredType(): String? = unsignedArrayKind?.arrayClassFqName ?: valueClassType?.name() ?: super.getDeclaredType()

    override fun isPrimitive(): Boolean = valueClassType == null && super.isPrimitive()
}

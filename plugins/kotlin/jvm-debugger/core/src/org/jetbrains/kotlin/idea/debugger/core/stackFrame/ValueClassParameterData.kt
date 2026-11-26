// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.DebuggerManagerEx
import com.intellij.debugger.engine.JavaValue
import com.intellij.debugger.engine.JavaValueModifier
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.impl.DebuggerContextImpl
import com.intellij.debugger.impl.descriptors.data.DescriptorData
import com.intellij.debugger.impl.descriptors.data.DisplayKey
import com.intellij.debugger.impl.descriptors.data.SimpleDisplayKey
import com.intellij.debugger.jdi.LocalVariableProxyImpl
import com.intellij.debugger.ui.impl.watch.FieldDescriptorImpl
import com.intellij.debugger.ui.impl.watch.LocalVariableDescriptorImpl
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.frame.XValueModifier
import com.sun.jdi.ClassLoaderReference
import com.sun.jdi.ClassType
import com.sun.jdi.Field
import com.sun.jdi.ObjectReference
import com.sun.jdi.PrimitiveType
import com.sun.jdi.Type
import com.sun.jdi.Value
import org.jetbrains.kotlin.idea.debugger.base.util.decodeValueClassVariableName
import org.jetbrains.kotlin.idea.debugger.base.util.valueClassVariableNameOrSelf
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind.Companion.toUnsignedUnderlyingValue
import org.jetbrains.kotlin.idea.debugger.core.ValueClassRef
import org.jetbrains.kotlin.idea.debugger.core.boxValueClassValue
import org.jetbrains.kotlin.idea.debugger.core.findValueClassRef
import org.jetbrains.kotlin.idea.debugger.core.setUnsignedArrayRenderer
import org.jetbrains.kotlin.idea.debugger.core.unboxValueClassValue
import org.jetbrains.kotlin.load.java.ValueClassParameterNames
import java.util.concurrent.CompletableFuture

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
                    val ref = valueClassRef
                    if (ref != null) {
                        val elementType = ref.element.type()
                        val underlyingValue = toUnderlyingValue(evaluationContext, classFqName, newValue, elementType is PrimitiveType)
                        ref.setValue(preprocessValue(evaluationContext, underlyingValue, elementType))
                    } else {
                        val underlyingValue = toUnderlyingValue(evaluationContext, classFqName, newValue, variable.type is PrimitiveType)
                        debuggerContext.frameProxy?.setValue(variable, preprocessValue(evaluationContext, underlyingValue, variable.type))
                    }
                    update(debuggerContext)
                }

                override fun getLType(): Type = valueClassRef?.element?.type() ?: variable.type
            })
        }
    }
}

/**
 * The field of a property of the inline class type [classFqName] that holds the underlying value of the inline class.
 * A field of an anonymous object or a local class can hold a captured value of the local [capturedName].
 * The variables view shows the field as an instance of the inline class.
 */
data class ValueClassFieldData(
    val obj: ObjectReference?,
    val field: Field,
    val classFqName: String,
    val capturedName: String? = null,
) : DescriptorData<FieldDescriptorImpl>() {
    override fun createDescriptorImpl(project: Project): FieldDescriptorImpl =
        ValueClassFieldDescriptorImpl(project, obj, field, classFqName, capturedName)

    override fun getDisplayKey(): DisplayKey<FieldDescriptorImpl> = SimpleDisplayKey(field)
}

/**
 * A field that holds the underlying value of the inline class [classFqName].
 * A property of the inline class type stores the value in such a field, see [ValueClassFieldData].
 * A lambda or a local class stores a captured value in such a field, see [decodeValueClassVariableName].
 * The field of a captured `var` holds a `Ref` with the underlying value, see [ValueClassRef].
 * The variables view shows the field as an instance of the inline class.
 */
internal class ValueClassFieldDescriptorImpl(
    project: Project,
    obj: ObjectReference?,
    field: Field,
    private val classFqName: String,
    private val capturedName: String? = null,
) : FieldDescriptorImpl(project, obj, field) {
    // A captured value shows the name without the encoded inline class, for example `$x`. The evaluation keeps the JVM name.
    override fun calcValueName(): String {
        val jvmName = field.name()
        val shownName = valueClassVariableNameOrSelf(jvmName)
        val valueName = super.calcValueName()
        return if (shownName == jvmName) valueName else valueName.removeSuffix(jvmName) + shownName
    }

    override fun getTreeEvaluation(value: JavaValue, context: DebuggerContextImpl): CompletableFuture<PsiElement> {
        if (capturedName != null) {
            capturedValueTreeEvaluation(capturedName, value, context, project)?.let { return it }
        }
        return super.getTreeEvaluation(value, context)
    }

    private var valueClassType: ClassType? = null
    private var valueClassRef: ValueClassRef? = null
    private val unsignedArrayKind = UnsignedArrayKind.of(classFqName)

    override fun calcValue(evaluationContext: EvaluationContextImpl?): Value? {
        val fieldValue = super.calcValue(evaluationContext)
        val ref = evaluationContext?.let { findValueClassRef(it, classFqName, fieldValue, field.typeName()) }
        valueClassRef = ref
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

    override fun getModifier(value: JavaValue): XValueModifier = object : JavaValueModifier(value) {
        override fun setValueImpl(expression: XExpression, callback: XModificationCallback) {
            val field = field
            val obj = `object`
            val debuggerContext = DebuggerManagerEx.getInstanceEx(project).context
            set(expression, callback, debuggerContext, object : SetValueRunnable {
                override fun setValue(evaluationContext: EvaluationContextImpl, newValue: Value?) {
                    val ref = valueClassRef
                    if (ref != null) {
                        val elementType = ref.element.type()
                        val underlyingValue = toUnderlyingValue(evaluationContext, classFqName, newValue, elementType is PrimitiveType)
                        ref.setValue(preprocessValue(evaluationContext, underlyingValue, elementType))
                        update(debuggerContext)
                        return
                    }
                    val fieldType = field.type()
                    val underlyingValue = toUnderlyingValue(evaluationContext, classFqName, newValue, fieldType is PrimitiveType)
                    val preprocessedValue = preprocessValue(evaluationContext, underlyingValue, fieldType)
                    if (obj != null && !field.isStatic) {
                        obj.setValue(field, preprocessedValue)
                    } else {
                        (field.declaringType() as ClassType).setValue(field, preprocessedValue)
                    }
                    update(debuggerContext)
                }

                override fun getClassLoader(evaluationContext: EvaluationContextImpl): ClassLoaderReference? = field.declaringType().classLoader()

                override fun getLType(): Type = valueClassRef?.element?.type() ?: field.type()
            })
        }
    }
}

/**
 * Converts [newValue] into the underlying value of the inline class [classFqName], for a slot or a field that holds it.
 * A new instance of the inline class needs unboxing.
 * A slot of a primitive type of an unsigned class accepts any integer, for example 255u, which has the type UInt, for a UByte.
 */
private fun toUnderlyingValue(evaluationContext: EvaluationContextImpl, classFqName: String, newValue: Value?, isPrimitiveSlot: Boolean): Value? {
    val unsignedValue = if (isPrimitiveSlot) toUnsignedUnderlyingValue(evaluationContext, classFqName, newValue) else null
    return unsignedValue ?: unboxValueClassValue(evaluationContext, classFqName, newValue)
}

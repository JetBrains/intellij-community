// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.coroutine.data

import com.intellij.debugger.DebuggerContext
import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl
import com.sun.jdi.ObjectReference
import com.sun.jdi.Value
import org.jetbrains.kotlin.idea.debugger.base.util.decodeValueClassVariableName
import org.jetbrains.kotlin.idea.debugger.base.util.evaluate.DefaultExecutionContext
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind
import org.jetbrains.kotlin.idea.debugger.core.boxValueClassValue
import org.jetbrains.kotlin.idea.debugger.core.findValueClassRef
import org.jetbrains.kotlin.idea.debugger.core.setUnsignedArrayRenderer

class ContinuationVariableValueDescriptorImpl(
  defaultExecutionContext: DefaultExecutionContext,
  val continuation: ObjectReference,
  val fieldName: String,
  private val variableName: String,
  private val valueClassFqName: String? = null
) : ValueDescriptorImpl(defaultExecutionContext.project) {

    // The initializer calls calcValue, so the property goes first
    private val unsignedArrayKind = valueClassFqName?.let(UnsignedArrayKind::of)

    init {
        setContext(defaultExecutionContext.evaluationContext)
    }

    override fun calcValueName() = variableName

    override fun getDeclaredType(): String? = unsignedArrayKind?.arrayClassFqName ?: super.getDeclaredType()

    /**
     * Shows the variable as an instance of the inline class [valueClassFqName] if the field holds its underlying value,
     * see [decodeValueClassVariableName].
     * The field of a captured `var` holds a `Ref` with the underlying value, see [findValueClassRef].
     */
    override fun calcValue(evaluationContext: EvaluationContextImpl?): Value? {
        val fieldValue = calcUnderlyingValue()
        // The field type is `Object`, so the check uses the type of the value
        val ref = if (valueClassFqName != null && evaluationContext != null) {
            findValueClassRef(evaluationContext, valueClassFqName, fieldValue, declaredTypeName = null)
        } else {
            null
        }
        val underlyingValue = if (ref != null) ref.value else fieldValue
        if (unsignedArrayKind != null) {
            setUnsignedArrayRenderer(this, unsignedArrayKind)
            return underlyingValue
        }
        if (valueClassFqName == null || evaluationContext == null) return underlyingValue
        val instance = boxValueClassValue(evaluationContext, valueClassFqName, underlyingValue) ?: return underlyingValue
        return instance.value
    }

    /**
     * Returns the value of the field as the continuation stores it.
     * For an inline class, this is the underlying value, which the evaluator needs.
     * For a captured `var`, this is the `Ref`.
     */
    fun calcUnderlyingValue(): Value? {
        val referenceType = continuation.referenceType() ?: return null
        val field = DebuggerUtils.findField(referenceType, fieldName) ?: return null
        return continuation.getValue(field)
    }

    fun updateValue(value: Value?) {
        val referenceType = continuation.referenceType() ?: return
        val field = DebuggerUtils.findField(referenceType, fieldName) ?: return
        continuation.setValue(field, value)
    }

    /**
     * @TODO implement
     */
    override fun getDescriptorEvaluation(context: DebuggerContext?) =
        throw EvaluateException("Spilled variable evaluation is not supported")
}

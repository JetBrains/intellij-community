// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.impl.descriptors.data.DescriptorData
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl
import com.sun.jdi.Field
import com.sun.jdi.ObjectReference
import org.jetbrains.kotlin.codegen.AsmUtil
import org.jetbrains.kotlin.idea.debugger.base.util.KotlinDebuggerConstants.INLINE_TRANSFORMATION_SUFFIX
import org.jetbrains.kotlin.idea.debugger.base.util.decodeValueClassVariableName
import org.jetbrains.kotlin.idea.debugger.base.util.safeFields
import java.util.ArrayDeque
import java.util.Deque

private sealed class PendingValue {
    class Ordinary(val name: String, val field: Field, val container: Container, val valueClassFqName: String?) : PendingValue() {
        override fun addTo(existingVariables: ExistingVariables): CapturedAsFieldValueData? {
            if (!existingVariables.add(ExistingVariable.Ordinary(name))) {
                return null
            }

            return CapturedAsFieldValueData(name, container.value, field, valueClassFqName)
        }
    }

    /**
     * A captured `this` with the [label].
     * The [createData] function gets the name that the variables view shows.
     */
    class This(val label: String, val createData: (thisName: String) -> DescriptorData<out ValueDescriptorImpl>) : PendingValue() {
        override fun addTo(existingVariables: ExistingVariables): DescriptorData<out ValueDescriptorImpl>? {
            val thisName = if (existingVariables.hasThisVariables) {
              if (!existingVariables.add(ExistingVariable.LabeledThis(label))) {
                // Avoid item duplication
                return null
              }

              getThisName(label)
            }
            else {
              if (!existingVariables.add(ExistingVariable.LabeledThis(label))) {
                return null
              }
              AsmUtil.THIS
            }

            return createData(thisName)
        }
    }

    class Container(val value: ObjectReference) : PendingValue() {
        fun getChildren(): List<PendingValue> {
            return value.referenceType().safeFields()
                .filter { it.isApplicable() }
                .mapNotNull { createPendingValue(this, it) }
        }

        private fun Field.isApplicable(): Boolean {
            val name = name()
            return name.startsWith(AsmUtil.CAPTURED_PREFIX) || name == AsmUtil.CAPTURED_THIS_FIELD
        }

        override fun addTo(existingVariables: ExistingVariables): DescriptorData<out ValueDescriptorImpl> {
            throw IllegalStateException("Should not be called on a container")
        }
    }

    abstract fun addTo(existingVariables: ExistingVariables): DescriptorData<out ValueDescriptorImpl>?
}

internal fun attachCapturedValues(
    containerValue: ObjectReference,
    existingVariables: ExistingVariables,
    collector: (DescriptorData<out ValueDescriptorImpl>) -> Unit
) {
    val values = collectPendingValues(PendingValue.Container(containerValue))

    for (value in values) {
        val descriptorData = value.addTo(existingVariables) ?: continue
        collector(descriptorData)
    }
}

private fun collectPendingValues(container: PendingValue.Container): List<PendingValue> {
    val queue = ArrayDeque<PendingValue>()
    queue.offer(container)
    val values = mutableListOf<PendingValue>()
    collectValuesBfs(queue, values)
    return values
}

private tailrec fun collectValuesBfs(queue: Deque<PendingValue>, consumer: MutableList<PendingValue>) {
    val deeperValues = ArrayDeque<PendingValue>()

    while (queue.isNotEmpty()) {
        val value = queue.removeFirst() ?: break

        if (value is PendingValue.Container) {
            val children = value.getChildren()
            deeperValues.addAll(children)
            continue
        }

        consumer += value
    }

    if (deeperValues.isNotEmpty()) {
        collectValuesBfs(deeperValues, consumer)
    }
}

private fun createPendingValue(container: PendingValue.Container, field: Field): PendingValue? {
    val name = field.name()

    if (name == AsmUtil.CAPTURED_THIS_FIELD) {
        /*
         * Captured entities.
         * In case of captured lambda, we just add values captured to the lambda to the list.
         * In case of captured this (outer this, for example), we add the 'this' value.
         */
        val value = container.value.getValue(field) as? ObjectReference ?: return null
        return when (val label = getThisValueLabel(value)) {
            null -> PendingValue.Container(value)
            else -> PendingValue.This(label) { LabeledThisData(label, it, value) }
        }
    } else if (name.startsWith(AsmUtil.CAPTURED_LABELED_THIS_FIELD)) {
        // Extension receivers for a new scheme ($this_<label>)
        val value = container.value.getValue(field)
        val label = name.drop(AsmUtil.CAPTURED_LABELED_THIS_FIELD.length).takeIf { it.isNotEmpty() } ?: return null
        return PendingValue.This(label) { LabeledThisData(label, it, value) }
    }

    val valueClassName = decodeValueClassVariableName(name)
    if (valueClassName != null) {
        // The field holds the underlying value of an inline class
        val parameterName = valueClassName.parameterName
        val classFqName = valueClassName.classFqName
        val label = when {
            parameterName == AsmUtil.THIS -> classFqName.substringAfterLast('.')
            parameterName.startsWith(AsmUtil.LABELED_THIS_PARAMETER) -> parameterName.drop(AsmUtil.LABELED_THIS_PARAMETER.length)
            else -> null
        }
        if (label != null) {
            if (label.isEmpty()) return null
            return PendingValue.This(label) { CapturedAsFieldValueData(it, container.value, field, classFqName) }
        }
        val capturedValueName = parameterName.removeSuffix(INLINE_TRANSFORMATION_SUFFIX).takeIf { it.isNotEmpty() } ?: return null
        return PendingValue.Ordinary(capturedValueName, field, container, classFqName)
    }

    // Ordinary values (everything but 'this')
    assert(name.startsWith(AsmUtil.CAPTURED_PREFIX))

    val capturedValueName = capturedValueName(name) ?: return null
    return PendingValue.Ordinary(capturedValueName, field, container, valueClassFqName = null)
}

/** The source name of a local captured in the field [fieldName] (`$default` gives `default`), or `null`. */
internal fun capturedValueName(fieldName: String): String? {
    if (!fieldName.startsWith(AsmUtil.CAPTURED_PREFIX)) return null
    if (fieldName.startsWith(AsmUtil.CAPTURED_LABELED_THIS_FIELD) || fieldName.startsWith(AsmUtil.LABELED_THIS_PARAMETER)) return null
    return fieldName.drop(1).removeSuffix(INLINE_TRANSFORMATION_SUFFIX).takeIf { it.isNotEmpty() }
}
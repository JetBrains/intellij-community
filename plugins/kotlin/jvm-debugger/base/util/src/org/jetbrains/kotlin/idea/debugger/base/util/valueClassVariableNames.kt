// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.base.util

import org.jetbrains.kotlin.codegen.AsmUtil
import org.jetbrains.kotlin.load.java.ValueClassParameterNames

/**
 * The decoded JVM name of a variable or a field that holds the underlying value of the inline class [classFqName],
 * see [ValueClassParameterNames].
 *
 * A lambda, a local function and a local class get a captured value with [AsmUtil.CAPTURED_PREFIX] before the encoded name.
 * Then [isCaptured] is `true`, and [parameterName] is the name of the captured parameter.
 */
class ValueClassVariableName(val classFqName: String, val parameterName: String, val isCaptured: Boolean) {
    /**
     * The JVM name without the inline class.
     * A captured value keeps [AsmUtil.CAPTURED_PREFIX], like a captured value of another type.
     */
    val variableName: String
        get() = if (isCaptured) AsmUtil.CAPTURED_PREFIX + parameterName else parameterName

    /**
     * The label of `this` if the value is a receiver, or `null` otherwise.
     * The dispatch receiver of an inline class member gets the simple name of [classFqName] as the label.
     * The label is empty if the name has no label after [AsmUtil.LABELED_THIS_PARAMETER].
     */
    val thisLabel: String?
        get() = when {
            parameterName == AsmUtil.THIS -> classFqName.substringAfterLast('.')
            parameterName.startsWith(AsmUtil.LABELED_THIS_PARAMETER) -> parameterName.drop(AsmUtil.LABELED_THIS_PARAMETER.length)
            else -> null
        }
}

/**
 * Decodes the JVM name of a variable or a field that holds the underlying value of an inline class.
 * Returns `null` if [jvmName] is not such a name.
 */
fun decodeValueClassVariableName(jvmName: String): ValueClassVariableName? {
    ValueClassParameterNames.decodeValueClassParameterNameOrNull(jvmName)?.let {
        return ValueClassVariableName(it.classFqName, it.parameterName, isCaptured = false)
    }
    if (!jvmName.startsWith(AsmUtil.CAPTURED_PREFIX)) return null
    val decoded = ValueClassParameterNames.decodeValueClassParameterNameOrNull(jvmName.drop(AsmUtil.CAPTURED_PREFIX.length)) ?: return null
    return ValueClassVariableName(decoded.classFqName, decoded.parameterName, isCaptured = true)
}

/**
 * Returns [ValueClassVariableName.variableName] if [jvmName] encodes an inline class, or [jvmName] itself otherwise.
 */
fun valueClassVariableNameOrSelf(jvmName: String): String = decodeValueClassVariableName(jvmName)?.variableName ?: jvmName

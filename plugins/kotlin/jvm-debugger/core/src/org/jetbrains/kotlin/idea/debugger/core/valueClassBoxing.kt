// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core

import com.intellij.debugger.engine.DebuggerUtils
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.sun.jdi.ClassType
import com.sun.jdi.Field
import com.sun.jdi.Method
import com.sun.jdi.ObjectReference
import com.sun.jdi.ReferenceType
import com.sun.jdi.Value
import org.jetbrains.kotlin.builtins.PrimitiveType
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.idea.debugger.base.util.wrapEvaluateException
import org.jetbrains.kotlin.load.java.ValueClassParameterNames
import org.jetbrains.kotlin.name.FqName
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmType
import kotlin.metadata.KmTypeParameter
import kotlin.metadata.isDefinitelyNonNull
import kotlin.metadata.isNullable
import kotlin.metadata.jvm.KotlinClassMetadata

internal const val BOX_METHOD_NAME = "box-impl"
internal const val UNBOX_METHOD_NAME = "unbox-impl"
private const val TO_STRING_METHOD_NAME = "toString-impl"

/**
 * An instance of the inline class [type].
 * The [value] is `null` if the instance itself is `null`.
 */
class ValueClassInstance(val type: ClassType, val value: Value?)

/**
 * Boxes [underlyingValue] into an instance of the inline class [classFqName].
 * The [underlyingValue] comes from a slot with a name from [ValueClassParameterNames].
 * Returns `null` if the debugger cannot find the inline class or cannot box the value.
 */
fun boxValueClassValue(evaluationContext: EvaluationContextImpl, classFqName: String, underlyingValue: Value?): ValueClassInstance? {
    val type = findValueClassType(evaluationContext, classFqName) ?: return null
    if (type.isNullInstance(evaluationContext, underlyingValue) ?: return null) return ValueClassInstance(type, null)

    val boxMethod = type.boxMethod() ?: return null
    val boxedValue = wrapEvaluateException {
        evaluationContext.debugProcess.invokeMethod(evaluationContext, type, boxMethod, listOf(underlyingValue), true)
    } ?: return null
    evaluationContext.keep(boxedValue)
    return ValueClassInstance(type, boxedValue)
}

/**
 * Returns the result of `toString` of the instance of the inline class [type] with the underlying value [underlyingValue].
 * It makes one call in the debuggee and creates no instance.
 * Returns `null` if the debugger cannot find the method or cannot read the Kotlin metadata of the class.
 * Throws [EvaluateException] if the call fails.
 */
fun valueClassValueAsString(evaluationContext: EvaluationContextImpl, type: ClassType, underlyingValue: Value?): String? {
    if (type.isNullInstance(evaluationContext, underlyingValue) ?: return null) return "null"
    // A member `toString` with parameters has the same name and more arguments
    val toStringMethod = type.methodsByName(TO_STRING_METHOD_NAME).singleOrNull { it.isStatic && it.argumentTypeNames().size == 1 } ?: return null
    return DebuggerUtils.getInstance().processCollectibleValue(
        { evaluationContext.debugProcess.invokeMethod(evaluationContext, type, toStringMethod, listOf(underlyingValue)) },
        { DebuggerUtils.getValueAsString(evaluationContext, it) },
        evaluationContext,
    )
}

/**
 * Returns the underlying value of [value] if it is an instance of the inline class [classFqName], or [value] itself otherwise.
 * The underlying value comes from `unbox-impl`.
 */
fun unboxValueClassValue(evaluationContext: EvaluationContextImpl, classFqName: String, value: Value?): Value? {
    if (value !is ObjectReference) return value
    val type = value.referenceType() as? ClassType ?: return value
    if (type.name() !in jvmClassNameCandidates(classFqName)) return value
    val unboxMethod = type.methodsByName(UNBOX_METHOD_NAME).singleOrNull { !it.isStatic } ?: return value
    return evaluationContext.debugProcess.invokeMethod(evaluationContext, value, unboxMethod, emptyList())
}

/**
 * The `kotlin.jvm.internal.Ref` of a captured `var` of an inline class.
 * Its [element] field holds the underlying value of the inline class, see [ValueClassParameterNames].
 */
class ValueClassRef(val ref: ObjectReference, val element: Field) {
    val value: Value?
        get() = ref.getValue(element)

    fun setValue(newValue: Value?) {
        ref.setValue(element, newValue)
    }
}

/**
 * Returns the `Ref` in [value] if [value] is the `Ref` of a captured `var` of the inline class [classFqName], or `null` otherwise.
 * [declaredTypeName] is the JVM type of the slot or the field that holds [value]. If it is `null`, the check uses the type of [value].
 * The underlying type of an inline class can be a `Ref` too. Then [value] is the underlying value, and the result is `null`.
 */
fun findValueClassRef(
    evaluationContext: EvaluationContextImpl,
    classFqName: String,
    value: Value?,
    declaredTypeName: String?
): ValueClassRef? {
    if (value !is ObjectReference) return null
    val type = value.referenceType()
    if (!(declaredTypeName ?: type.name()).isRefClassName()) return null
    val element = type.fieldByName(REF_ELEMENT_FIELD_NAME) ?: return null
    val underlyingTypeName = findValueClassType(evaluationContext, classFqName)?.boxMethod()?.argumentTypeNames()?.singleOrNull()
    if (underlyingTypeName != null && underlyingTypeName.isRefClassName()) return null
    return ValueClassRef(value, element)
}

private const val REF_CLASS_NAME_PREFIX = "kotlin.jvm.internal.Ref$"
private const val REF_ELEMENT_FIELD_NAME = "element"

private fun String.isRefClassName(): Boolean = startsWith(REF_CLASS_NAME_PREFIX)

/**
 * Returns `true` if [classFqName] is an inline class.
 * The check loads the class if it is not loaded.
 * A Kotlin type that the JVM shows as a Java type, for example `kotlin.Int` or `kotlin.collections.List`, is not an inline class,
 * so the check does not try to load it.
 */
fun isValueClass(evaluationContext: EvaluationContextImpl, classFqName: String): Boolean {
    if (UnsignedArrayKind.of(classFqName) != null || UnsignedArrayKind.isUnsignedNumber(classFqName)) return true
    if (isMappedToJavaType(FqName(classFqName))) return false
    return findValueClassType(evaluationContext, classFqName) != null
}

private fun isMappedToJavaType(classFqName: FqName): Boolean =
    PrimitiveType.entries.any { it.typeFqName == classFqName || it.arrayTypeFqName == classFqName } ||
            classFqName == StandardNames.FqNames.array.toSafe() ||
            classFqName == StandardNames.FqNames.nothing.toSafe() ||
            JavaToKotlinClassMap.mapKotlinToJava(classFqName.toUnsafe()) != null

/**
 * Finds the inline class [classFqName] among the classes with the same fq name, see [jvmClassNameCandidates].
 */
fun findValueClassType(evaluationContext: EvaluationContextImpl, classFqName: String): ClassType? {
    if (classFqName.isEmpty()) return null
    val debugProcess = evaluationContext.debugProcess
    val classLoader = evaluationContext.classLoader
    val jvmNames = jvmClassNameCandidates(classFqName)
    jvmNames
        .firstNotNullOfOrNull { debugProcess.findLoadedClass(evaluationContext.suspendContext, it, classLoader).asValueClass() }
        ?.let { return it }
    return jvmNames.firstNotNullOfOrNull {
        wrapEvaluateException { debugProcess.findClass(evaluationContext, it, classLoader) }.asValueClass()
    }
}

/**
 * Returns this type if it is an inline class. Only an inline class has `box-impl`.
 */
private fun ReferenceType?.asValueClass(): ClassType? = (this as? ClassType)?.takeIf { it.boxMethod() != null }

private fun ClassType.boxMethod(): Method? = methodsByName(BOX_METHOD_NAME).singleOrNull { it.isStatic }

/**
 * The fq name does not show where the package ends and the outer classes start.
 * Thus, each split is a candidate, from the top-level class to the most nested one.
 */
private fun jvmClassNameCandidates(classFqName: String): List<String> {
    val segments = classFqName.split('.')
    return (segments.lastIndex downTo 0).map { classStart ->
        val packageName = segments.subList(0, classStart).joinToString(".")
        val className = segments.subList(classStart, segments.size).joinToString("$")
        if (packageName.isEmpty()) className else "$packageName.$className"
    }
}

/**
 * Returns `true` if [underlyingValue] stands for a null instance of this inline class.
 * A null value is a null instance, or an instance that wraps null if the underlying type is nullable.
 * Returns `null` if the debugger cannot read the Kotlin metadata of the class.
 */
private fun ClassType.isNullInstance(evaluationContext: EvaluationContextImpl, underlyingValue: Value?): Boolean? =
    if (underlyingValue != null) false else hasNullableUnderlyingType(evaluationContext)?.not()

/**
 * Returns `true` if the underlying type of this inline class is nullable.
 * Returns `null` if the debugger cannot read the Kotlin metadata of the class.
 */
private fun ClassType.hasNullableUnderlyingType(evaluationContext: EvaluationContextImpl): Boolean? {
    val metadata = KotlinMetadataCacheService.getKotlinMetadata(this, evaluationContext) as? KotlinClassMetadata.Class ?: return null
    val kmClass = metadata.kmClass
    val underlyingType = kmClass.inlineClassUnderlyingType ?: return null
    return underlyingType.canBeNull(kmClass.typeParameters)
}

private fun KmType.canBeNull(typeParameters: List<KmTypeParameter>): Boolean {
    if (isNullable) return true
    if (isDefinitelyNonNull) return false
    val classifier = classifier as? KmClassifier.TypeParameter ?: return false
    val typeParameter = typeParameters.find { it.id == classifier.id } ?: return false
    // A type parameter without bounds has the `Any?` bound
    return typeParameter.upperBounds.isEmpty() || typeParameter.upperBounds.any { it.canBeNull(typeParameters) }
}

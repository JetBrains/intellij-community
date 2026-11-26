// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core

import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.sun.jdi.Field
import com.sun.jdi.Method
import com.sun.jdi.ReferenceType
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmProperty
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.fieldSignature
import kotlin.metadata.jvm.getterSignature

/**
 * Returns the inline class of the property of this field if the field holds the underlying value of the inline class.
 * The Kotlin metadata gives the property type, and the JVM type of the field is a different type.
 */
fun Field.underlyingValueClassFqName(evaluationContext: EvaluationContextImpl): String? {
    val property = findProperty(declaringType(), evaluationContext) { it.fieldSignature?.name == name() } ?: return null
    return property.underlyingValueClassFqName(typeName(), evaluationContext)
}

/**
 * Returns the inline class of the property of this getter if the getter returns the underlying value of the inline class.
 * The Kotlin metadata gives the property type, and the JVM return type of the getter is a different type.
 */
fun Method.underlyingValueClassFqName(evaluationContext: EvaluationContextImpl): String? {
    val property = findProperty(declaringType(), evaluationContext) { property ->
        property.getterSignature.let { it != null && it.name == name() && it.descriptor == signature() }
    } ?: return null
    return property.underlyingValueClassFqName(returnTypeName(), evaluationContext)
}

/**
 * Finds the property of a member of [type] in the Kotlin metadata.
 * A class declares its own properties. The outer class stores the fields of the properties of its companion object.
 * A file facade and a part of a multi-file facade declare the top-level properties.
 */
private fun findProperty(type: ReferenceType, evaluationContext: EvaluationContextImpl, predicate: (KmProperty) -> Boolean): KmProperty? {
    if (!type.isInKotlinSources()) return null
    return when (val metadata = KotlinMetadataCacheService.getKotlinMetadata(type, evaluationContext)) {
        is KotlinClassMetadata.Class -> {
            val kmClass = metadata.kmClass
            kmClass.properties.find(predicate) ?: kmClass.companionObject?.let { companionName ->
                val companionType = type.nestedTypes().find { it.name() == type.name() + "$" + companionName } ?: return null
                val companionMetadata = KotlinMetadataCacheService.getKotlinMetadata(companionType, evaluationContext)
                (companionMetadata as? KotlinClassMetadata.Class)?.kmClass?.properties?.find(predicate)
            }
        }
        is KotlinClassMetadata.FileFacade -> metadata.kmPackage.properties.find(predicate)
        is KotlinClassMetadata.MultiFileClassPart -> metadata.kmPackage.properties.find(predicate)
        else -> null
    }
}

private fun KmProperty.underlyingValueClassFqName(jvmTypeName: String, evaluationContext: EvaluationContextImpl): String? {
    // The name has the form `package/Outer.Inner`
    val className = (returnType.classifier as? KmClassifier.Class)?.name ?: return null
    // A member of the type of the class holds an instance, for example the field of a property of a nullable type
    if (jvmTypeName == className.replace('.', '$').replace('/', '.')) return null
    val classFqName = className.replace('/', '.')
    return classFqName.takeIf { isValueClass(evaluationContext, it) }
}

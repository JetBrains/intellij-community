// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.codegen.impl.writer.entityImplementation

import com.intellij.workspaceModel.codegen.deft.meta.ObjClass
import com.intellij.workspaceModel.codegen.deft.meta.ObjProperty
import com.intellij.workspaceModel.codegen.deft.meta.ValueType
import com.intellij.workspaceModel.codegen.impl.dsl.CodeContext
import com.intellij.workspaceModel.codegen.impl.dsl.GeneratorContext
import com.intellij.workspaceModel.codegen.impl.dsl.additionalAnnotations
import com.intellij.workspaceModel.codegen.impl.dsl.annotation
import com.intellij.workspaceModel.codegen.impl.dsl.apiVersionAnnotation
import com.intellij.workspaceModel.codegen.impl.dsl.implVersionAnnotation
import com.intellij.workspaceModel.codegen.impl.dsl.notReferenceError
import com.intellij.workspaceModel.codegen.impl.dsl.optInWorkspaceEntityInternalApi
import com.intellij.workspaceModel.codegen.impl.dsl.packageDirective
import com.intellij.workspaceModel.codegen.impl.dsl.unsupportedTypeError
import com.intellij.workspaceModel.codegen.impl.writer.ConnectionId
import com.intellij.workspaceModel.codegen.impl.writer.EntitySource
import com.intellij.workspaceModel.codegen.impl.writer.EntityStorageInstrumentationApi
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntityBase
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntityBaseMembers
import com.intellij.workspaceModel.codegen.impl.writer.checkReference
import com.intellij.workspaceModel.codegen.impl.writer.entitySourcePropertyName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.defaultJavaBuilderName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.hasSetter
import com.intellij.workspaceModel.codegen.impl.writer.extensions.implPackage
import com.intellij.workspaceModel.codegen.impl.writer.extensions.isOverride
import com.intellij.workspaceModel.codegen.impl.writer.extensions.isReferenceType
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaFullName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaImplName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.kotlinClassName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.refsFields
import com.intellij.workspaceModel.codegen.impl.writer.extensions.unwrapReferenceType
import com.intellij.workspaceModel.codegen.impl.writer.getAllProperties
import com.intellij.workspaceModel.codegen.impl.writer.getAllReferenceProperties
import com.intellij.workspaceModel.codegen.impl.writer.getJavaType
import com.intellij.workspaceModel.codegen.impl.writer.getToStringProperty
import com.intellij.workspaceModel.codegen.impl.writer.referencesInSymbolicId
import com.intellij.workspaceModel.codegen.impl.writer.symbolicIdImplementationCode
import com.intellij.workspaceModel.codegen.impl.writer.symbolicIdPropertyName
import com.intellij.workspaceModel.codegen.impl.writer.toQualifiedName

fun CodeContext.entityImplementationClassCode(objClass: ObjClass<*>) {
  val inheritanceModifier = when {
    objClass.openness.extendable && !objClass.openness.instantiatable -> "abstract "
    objClass.openness.extendable && objClass.openness.instantiatable -> "open "
    else -> ""
  }

  val entityReferenceProperties = getAllReferenceProperties(objClass)
  val hasConnections = entityReferenceProperties.isNotEmpty()
  val referencesInSymbolicId = referencesInSymbolicId(objClass)

  annotation("file:OptIn($EntityStorageInstrumentationApi::class)")
  packageDirective(objClass.module.implPackage)
  +"import ${objClass.module}.${objClass.defaultJavaBuilderName}"
  entityImplementationAnnotations(objClass)
  section("internal ${inheritanceModifier}class ${objClass.javaImplName}(private val dataSource: ${objClass.javaDataName}): ${objClass.javaFullName}, ${WorkspaceEntityBase}(dataSource)") {
    if (hasConnections) {
      val companionVisibility = if (referencesInSymbolicId.isNullOrEmpty()) "private " else "internal "
      section("${companionVisibility}companion object") {
        for (refField in entityReferenceProperties) {
          connectionInitialization(refField)
        }
        +entityReferenceProperties.joinToString(prefix = "private val connections = listOf<$ConnectionId>(",
                                                postfix = ")",
                                                separator = ",") { connectionIdForReference(it) }
        val parentReferencesInSymbolicId = parentReferencesInSymbolicId(objClass, referencesInSymbolicId ?: emptySet())
        if (parentReferencesInSymbolicId.isNotEmpty()) {
          +parentReferencesInSymbolicId.joinToString(prefix = "internal val $CONNECTIONS_IN_SYMBOLIC_ID_FIELD_NAME: Set<$ConnectionId> = setOf(",
                                                     postfix = ")",
                                                     separator = ", ") { it.connectionId }
        }
      }
    }

    symbolicIdImplementationCode(objClass, referencesInSymbolicId)

    for (property in getAllProperties(objClass).filter { it.name !in listOf(entitySourcePropertyName, symbolicIdPropertyName) }) {
      entityImplementationPropertyCode(property)
    }

    +"override val $entitySourcePropertyName: $EntitySource"
    section("get()") {
      +"readField(\"$entitySourcePropertyName\")"
      +"return dataSource.entitySource"
    }
    
    if (hasConnections) {
      section("override fun ${WorkspaceEntityBaseMembers.connectionIdListFun}(): List<${ConnectionId}>") {
        +"return connections"
      }
    }

    customToString(objClass)

    entityBuilderImplementationCode(objClass, hasConnections)
  }
}

private fun CodeContext.entityImplementationAnnotations(objClass: ObjClass<*>) {
  additionalAnnotations(objClass)
  apiVersionAnnotation()
  implVersionAnnotation()
  optInWorkspaceEntityInternalApi()
}

fun CodeContext.entityImplementationPropertyCode(objProperty: ObjProperty<*, *>) {
  if (objProperty.hasSetter) {
    // TODO: name?!
    if (objProperty.isOverride && objProperty.name !in listOf("name", entitySourcePropertyName)) {
      implWsBlockingCodeOverride(objProperty)
    }
    else {
      implWsBlockCode(objProperty)
    }
  }
  else {
    +"override var ${objProperty.javaName}: ${getJavaType(objProperty)} = dataSource.${objProperty.javaName}"
  }
}

internal fun CodeContext.implWsBlockCode(objProperty: ObjProperty<*, *>) {
  val rawType = objProperty.valueType
  val (isOptional, propertyType) = if (rawType is ValueType.Optional<*>)
    true to rawType.type
  else
    false to rawType
  val name = objProperty.javaName
  val optionalSuffix = if (isOptional) "?" else ""
  when (propertyType) {
    is ValueType.Primitive<*> -> {
      +"override val $name: ${getJavaType(objProperty, propertyType)}$optionalSuffix"
      section("get()") {
        +"readField(\"$name\")"
        +"return dataSource.$name"
      }
    }
    is ValueType.ObjRef -> {
      val notNullAssertion = if (!isOptional) " ?: error(\"Parent $name not found for ${objProperty.receiver.name}\")" else ""
      +"override val $name: ${getJavaType(objProperty, propertyType)}$optionalSuffix"
      +"get() = ${refsConnectionMethodCode(objProperty)}$notNullAssertion"
    }
    is ValueType.List<*> -> {
      if (propertyType.isReferenceType()) {
        val connectionId = connectionIdForReference(objProperty)
        if (isOptional) {
          reportPropertyError("Nullable reference lists are prohibited", objProperty)
          return
        }
        val notNullAssertion = " ?: error(\"Children list $name not found for ${objProperty.receiver.name}\")"
        +"override val $name: ${getJavaType(objProperty, propertyType)}"
        +"get() = ${WorkspaceEntityBaseMembers.getChildrenFun}($connectionId)$notNullAssertion"
      }
      else {
        +"override val $name: ${getJavaType(objProperty, propertyType)}$optionalSuffix"
        section("get()") {
          +"readField(\"$name\")"
          +"return dataSource.$name"
        }
      }
    }
    is ValueType.Set<*> -> {
      if (propertyType.isReferenceType()) {
        reportPropertyError("Set of references is not supported", objProperty)
        return
      }
      +"override val ${objProperty.javaName}: ${getJavaType(objProperty, propertyType)}$optionalSuffix"
      section("get()") {
        +"readField(\"$name\")"
        +"return dataSource.$name"
      }
    }
    is ValueType.Map<*, *> -> {
      +"override val $name: ${getJavaType(objProperty, propertyType)}$optionalSuffix"
      section("get()") {
        +"readField(\"$name\")"
        +"return dataSource.$name"
      }
    }
    is ValueType.JvmClass -> {
      +"override val $name: ${propertyType.kotlinClassName.toQualifiedName()}$optionalSuffix"
      section("get()") {
        +"readField(\"$name\")"
        +"return dataSource.$name"
      }
    }
    is ValueType.Optional<*> -> {
      reportPropertyError("Optional properties should be unwrapped at this point in implementation", objProperty)
    }
    else -> {
      unsupportedTypeError(propertyType, objProperty)
    }
  }
}

internal fun CodeContext.implWsBlockingCodeOverride(objProperty: ObjProperty<*, *>) {
  val originalField = objProperty.receiver.refsFields.first { getJavaType(it) == getJavaType(objProperty) }
  val connectionName = connectionIdForReference(originalField)
  var valueType = getReferencedField(objProperty)?.valueType ?: return
  if (valueType is ValueType.Optional<*>) {
    valueType = valueType.type
  }
  val getterName = when (valueType) {
    is ValueType.List<*>, is ValueType.ObjRef<*>  -> WorkspaceEntityBaseMembers.getParentFun
    else -> {
      reportPropertyError("Unsupported reference type", objProperty)
      return
    }
  }
  +"${explicitApiModifier}override val ${objProperty.name}: ${getJavaType(objProperty)}"
  +"get() = $getterName($connectionName) ?: error(\"Parent ${objProperty.name} not found for ${objProperty.receiver.name}\")"
}

internal fun GeneratorContext.getReferencedField(objProperty: ObjProperty<*, *>): ObjProperty<*, *>? {
  checkReference(objProperty)
  val ref = unwrapReferenceType(objProperty.valueType)
  if (ref == null) {
    notReferenceError("getReferencedField", objProperty)
    return null
  }
  // TODO
  val crossReferenceInEntity = ref.target.refsFields
    .filter { unwrapReferenceType(it.valueType)?.target == objProperty.receiver && it != objProperty }
  val crossReferenceExtension = setOf(ref.target.module, objProperty.receiver.module).flatMap { it.extensions }
    .filter { unwrapReferenceType(it.valueType)?.target == objProperty.receiver && it.receiver == ref.target && it != objProperty }
  val allCrossReferences = crossReferenceInEntity + crossReferenceExtension
  if (allCrossReferences.size != 1) {
    reportPropertyError("Found ${allCrossReferences.size} cross references for ${objProperty.name}, should be 1: ${allCrossReferences.map { it.name }}", objProperty)
  }
  return allCrossReferences.firstOrNull()
}

private fun CodeContext.customToString(objClass: ObjClass<*>) {
  val toStringProperty = getToStringProperty(objClass) ?: return
  +"override fun toString() = ${toStringProperty.property.name}"
}

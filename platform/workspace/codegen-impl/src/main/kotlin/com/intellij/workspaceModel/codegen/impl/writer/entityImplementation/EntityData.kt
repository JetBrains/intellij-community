// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.codegen.impl.writer.entityImplementation

import com.intellij.workspaceModel.codegen.deft.meta.ObjClass
import com.intellij.workspaceModel.codegen.deft.meta.ObjProperty
import com.intellij.workspaceModel.codegen.deft.meta.ValueType
import com.intellij.workspaceModel.codegen.impl.dsl.CodeContext
import com.intellij.workspaceModel.codegen.impl.dsl.GeneratorContext
import com.intellij.workspaceModel.codegen.impl.dsl.optInWorkspaceEntityInternalApi
import com.intellij.workspaceModel.codegen.impl.dsl.unsupportedTypeError
import com.intellij.workspaceModel.codegen.impl.metadata.getFullName
import com.intellij.workspaceModel.codegen.impl.writer.ConnectionId
import com.intellij.workspaceModel.codegen.impl.writer.EntityMetadata
import com.intellij.workspaceModel.codegen.impl.writer.MetadataStorage
import com.intellij.workspaceModel.codegen.impl.writer.ModifiableWorkspaceEntityBase
import com.intellij.workspaceModel.codegen.impl.writer.SoftLinkable
import com.intellij.workspaceModel.codegen.impl.writer.StorageCollection
import com.intellij.workspaceModel.codegen.impl.writer.SymbolicEntityId
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntity
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntityData
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntityWithSymbolicId
import com.intellij.workspaceModel.codegen.impl.writer.WithDependentSymbolicId
import com.intellij.workspaceModel.codegen.impl.writer.collectionProperties
import com.intellij.workspaceModel.codegen.impl.writer.entitySourcePropertyName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.hasSetter
import com.intellij.workspaceModel.codegen.impl.writer.extensions.isOverride
import com.intellij.workspaceModel.codegen.impl.writer.extensions.isReferenceType
import com.intellij.workspaceModel.codegen.impl.writer.extensions.isReplaceBySourceKey
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaFullName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaImplName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.unwrapReferenceType
import com.intellij.workspaceModel.codegen.impl.writer.getAllProperties
import com.intellij.workspaceModel.codegen.impl.writer.getAllReferenceProperties
import com.intellij.workspaceModel.codegen.impl.writer.getJavaBuilderTypeWithGeneric
import com.intellij.workspaceModel.codegen.impl.writer.getJavaMutableType
import com.intellij.workspaceModel.codegen.impl.writer.getJavaType
import com.intellij.workspaceModel.codegen.impl.writer.mandatoryProperties
import com.intellij.workspaceModel.codegen.impl.writer.referenceNameToSyntheticSymbolicIdFieldName
import com.intellij.workspaceModel.codegen.impl.writer.referencesInSymbolicId
import com.intellij.workspaceModel.codegen.impl.writer.symbolicIdProperty

val ObjClass<*>.javaDataName
  get() = "${name.replace(".", "")}Data"

val ObjClass<*>.isEntityWithSymbolicId: Boolean
  get() = superTypes.any {
    it is ObjClass<*> && (it.javaFullName.decoded == WorkspaceEntityWithSymbolicId.decoded || it.isEntityWithSymbolicId)
  }

fun Regex.getFirstMatch(input: String): String? {
  return matchEntire(input)?.groupValues?.getOrNull(1)
}

internal data class ParentReferenceInSymbolicId(val connectionId: String, val syntheticName: String, val symbolicIdType: String)

internal const val CONNECTIONS_IN_SYMBOLIC_ID_FIELD_NAME = "CONNECTIONS_IN_SYMBOLIC_ID"

internal fun GeneratorContext.parentReferencesInSymbolicId(
  objClass: ObjClass<*>,
  referencesInSymbolicId: Set<ObjProperty<*, *>>,
): List<ParentReferenceInSymbolicId> {
  return referencesInSymbolicId.mapNotNull { reference ->
    val referenceType = unwrapReferenceType(reference.valueType) ?: return@mapNotNull null
    if (referenceType.child) return@mapNotNull null
    val referencedSymbolicId = referenceType.target.symbolicIdProperty ?: return@mapNotNull null
    ParentReferenceInSymbolicId(connectionIdForReference(reference),
                                referenceNameToSyntheticSymbolicIdFieldName(reference.name),
                                getJavaType(referencedSymbolicId).toString())
  }
}

private fun CodeContext.withDependentSymbolicIdCode(objClass: ObjClass<*>, parentReferences: List<ParentReferenceInSymbolicId>) {
  if (parentReferences.isEmpty()) return
  val implName = objClass.javaImplName

  section("override fun updateParentSymbolicId(connectionId: $ConnectionId, parentId: $SymbolicEntityId<*>): Boolean") {
    val singleReference = parentReferences.singleOrNull()
    if (singleReference != null) {
      val (connectionId, syntheticName, symbolicIdType) = singleReference
      `if`("connectionId != $implName.$connectionId || $syntheticName == parentId") {
        line("return false")
      }
      line("$syntheticName = parentId as $symbolicIdType")
      line("return true")
    }
    else {
      section("when") {
        for ((connectionId, syntheticName, symbolicIdType) in parentReferences) {
          section("connectionId == $implName.$connectionId && $syntheticName != parentId ->") {
            line("$syntheticName = parentId as $symbolicIdType")
            line("return true")
          }
        }
      }
      line("return false")
    }
  }

  section("override fun connectionsInSymbolicId(): Set<$ConnectionId>") {
    line("return $implName.$CONNECTIONS_IN_SYMBOLIC_ID_FIELD_NAME")
  }
}

fun CodeContext.entityDataClassCode(objClass: ObjClass<*>) {
  val entityDataBaseClass = "${WorkspaceEntityData}<${objClass.javaFullName}>()"
  val referencesInSymbolicId = referencesInSymbolicId(objClass) ?: emptySet()
  val hasSoftLinks = objClass.hasSoftLinks() || referencesInSymbolicId.isNotEmpty()
  val softLinkable = if (hasSoftLinks) SoftLinkable else null
  val parentReferencesInSymbolicId = parentReferencesInSymbolicId(objClass, referencesInSymbolicId)
  val withDependentSymbolicId = if (parentReferencesInSymbolicId.isNotEmpty()) WithDependentSymbolicId else null

  optInWorkspaceEntityInternalApi()
  val supers = listOfNotNull(entityDataBaseClass, softLinkable?.encodedString, withDependentSymbolicId?.encodedString)
    .joinToString(separator = ", ")
  section("internal class ${objClass.javaDataName} : $supers") {
    for (property in getAllProperties(objClass, withSymbolicId = false, withRefs = false, withEntitySource = false)) {
      implWsDataFieldCode(property)
    }

    for (reference in referencesInSymbolicId) {
      val syntheticName = referenceNameToSyntheticSymbolicIdFieldName(reference.name)
      val referencedSymbolicId = unwrapReferenceType(reference.valueType)?.target?.symbolicIdProperty
      if (referencedSymbolicId == null) {
        reportPropertyError("Cannot find reference ${reference.name} or the referenced entity symbolic id", reference)
      }
      else {
        line("lateinit var $syntheticName: ${getJavaType(referencedSymbolicId)}")
      }
    }

    for (property in getAllProperties(objClass,
                                      withSymbolicId = false,
                                      withRefs = false,
                                      withEntitySource = false,
                                      withOptional = false,
                                      withDefault = false)) {
      dataPropertyIsInitializedCode(property)
    }

    for (reference in referencesInSymbolicId) {
      val syntheticName = referenceNameToSyntheticSymbolicIdFieldName(reference.name)
      val capitalizedSyntheticName = syntheticName.replaceFirstChar { it.titlecaseChar() }
      line("internal fun is${capitalizedSyntheticName}Initialized(): Boolean = ::$syntheticName.isInitialized")
    }

    withDependentSymbolicIdCode(objClass, parentReferencesInSymbolicId)

    softLinksCode(objClass, hasSoftLinks, referencesInSymbolicId)

    // --- newInstance
    line("override fun newInstance(): ${objClass.javaFullName} = ${objClass.javaImplName}(this)")
    // --- newBuilderInstance
    line("override fun newBuilderInstance(): ${ModifiableWorkspaceEntityBase}<${objClass.javaFullName}, *> = ${objClass.javaImplName}.Builder(null)")

    section("override fun getMetadata(): $EntityMetadata") {
      line("return ${MetadataStorage.IMPL_NAME}.${MetadataStorage.getMetadataByTypeFqn}(${getFullName(objClass)}) as $EntityMetadata")
    }

    val collectionFields = collectionProperties(objClass)
    if (collectionFields.isNotEmpty()) {
      section("override fun clone(): ${objClass.javaDataName}") {
        val fieldName = "clonedEntity"
        line("val $fieldName = super.clone()")
        line("$fieldName as ${objClass.javaDataName}")
        collectionFields.forEach { field ->
          if (field.valueType is ValueType.Set<*>) {
            line("$fieldName.${field.name} = $fieldName.${field.name}.${StorageCollection.toMutableWorkspaceSet}()")
          }
          else {
            line("$fieldName.${field.name} = $fieldName.${field.name}.${StorageCollection.toMutableWorkspaceList}()")
          }
        }
        line("return $fieldName")
      }
    }

    section("override fun getEntityInterface(): Class<out ${WorkspaceEntity}>") {
      line("return ${objClass.name}::class.java")
    }

    section("override fun createDetachedEntity(parents: List<${WorkspaceEntity.Builder}<*>>): ${WorkspaceEntity.Builder}<*>") {
      val noRefs = getAllProperties(objClass, withSymbolicId = false, withRefs = false)
      val mandatoryFields = mandatoryProperties(objClass)
      val constructor = mandatoryFields.joinToString(", ") { it.name }.let { if (it.isNotBlank()) "($it)" else "" }
      val optionalFields = noRefs.filterNot { it in mandatoryFields }
      val parentFields = getAllReferenceProperties(objClass, onlyParents = true)

      if (optionalFields.isEmpty() && parentFields.isEmpty()) {
        line("return ${objClass.javaFullName}$constructor")
      }
      else {
        section("return ${objClass.javaFullName}$constructor") {
          optionalFields.forEach { field ->
            val toMutable = when (field.valueType) {
              is ValueType.List<*> -> ".${StorageCollection.toMutableWorkspaceList}()"
              is ValueType.Set<*> -> ".${StorageCollection.toMutableWorkspaceSet}()"
              else -> ""
            }
            line("this.${field.name} = this@${objClass.javaDataName}.${field.name}$toMutable")
          }
          parentFields.forEach { parentField ->
            val parentType = parentField.valueType
            if (parentType is ValueType.Optional) {
              line("this.${parentField.name} = parents.filterIsInstance<${
                getJavaBuilderTypeWithGeneric(parentField,
                                              parentType.type)
              }>().singleOrNull()")
            }
            else {
              line("parents.filterIsInstance<${getJavaBuilderTypeWithGeneric(parentField)}>().singleOrNull()?.let { this.${parentField.name} = it }")
            }
          }
        }
      }
    }

    val requiredParents = getAllReferenceProperties(objClass, onlyParents = true).filter { it.valueType !is ValueType.Optional }
    if (requiredParents.isNotEmpty()) {
      section("override fun getRequiredParents(): List<Class<out $WorkspaceEntity>>") {
        line("val res = mutableListOf<Class<out $WorkspaceEntity>>()")
        for (parentProperty in requiredParents) {
          line("res.add(${getJavaType(parentProperty)}::class.java)")
        }
        line("return res")
      }
    }

    val keyFields = getAllProperties(objClass).filter { it.isReplaceBySourceKey }
    section("override fun equals(other: Any?): Boolean") {
      line("if (other == null) return false")
      line("if (this.javaClass != other.javaClass) return false")

      line("other as ${objClass.javaDataName}")

      for (property in getAllProperties(objClass, withSymbolicId = false, withRefs = false)) {
        val name = property.name
        +"if (this.$name != other.$name) return false"
      }
      for (reference in referencesInSymbolicId) {
        val referencedSymbolicId = unwrapReferenceType(reference.valueType)?.target?.symbolicIdProperty
        if (referencedSymbolicId != null) {
          val syntheticName = referenceNameToSyntheticSymbolicIdFieldName(reference.name)
          +"if (this.$syntheticName != other.$syntheticName) return false"
        }
      }

      line("return true")
    }

    section("override fun equalsIgnoringEntitySource(other: Any?): Boolean") {
      line("if (other == null) return false")
      line("if (this.javaClass != other.javaClass) return false")

      line("other as ${objClass.javaDataName}")

      for(property in getAllProperties(objClass, withSymbolicId = false, withRefs = false, withEntitySource = false)) {
        val name = property.name
        +"if (this.$name != other.$name) return false"
      }
      for (reference in referencesInSymbolicId) {
        val referencedSymbolicId = unwrapReferenceType(reference.valueType)?.target?.symbolicIdProperty
        if (referencedSymbolicId != null) {
          val syntheticName = referenceNameToSyntheticSymbolicIdFieldName(reference.name)
          +"if (this.$syntheticName != other.$syntheticName) return false"
        }
      }

      line("return true")
    }

    section("override fun hashCode(): Int") {
      line("var result = $entitySourcePropertyName.hashCode()")
      for (property in getAllProperties(objClass, withSymbolicId = false, withRefs = false, withEntitySource = false)) {
        val name = property.name
        +"result = 31 * result + $name.hashCode()"
      }
      line("return result")
    }

    section("override fun hashCodeIgnoringEntitySource(): Int") {
      line("var result = javaClass.hashCode()")
      for(property in getAllProperties(objClass, withSymbolicId = false, withRefs = false, withEntitySource = false)) {
        val name = property.name
        +"result = 31 * result + $name.hashCode()"
      }
      line("return result")
    }

    if (keyFields.isNotEmpty()) {
      section("override fun equalsByKey(other: Any?): Boolean") {
        line("if (other == null) return false")
        line("if (this.javaClass != other.javaClass) return false")

        line("other as ${objClass.javaDataName}")

        for (keyProperty in keyFields) {
          val name = keyProperty.name
          +"if (this.$name != other.$name) return false"
        }

        line("return true")
      }
      section("override fun hashCodeByKey(): Int") {
        line("var result = javaClass.hashCode()")
        for (keyProperty in keyFields) {
          val name = keyProperty.name
          +"result = 31 * result + $name.hashCode()"
        }
        line("return result")
      }
    }
  }
}

internal fun CodeContext.implWsDataFieldCode(objProperty: ObjProperty<*, *>) {
  if (objProperty.hasSetter) {
    // TODO: name?
    if (objProperty.isOverride && objProperty.name !in listOf("name", entitySourcePropertyName)) {
      implWsBlockingCodeOverride(objProperty)
    }
    else {
      implWsDataBlockCode(objProperty)
    }
  }
  else {
    val expression = when (val kind = objProperty.valueKind) {
      is ObjProperty.ValueKind.Computable -> kind.expression
      is ObjProperty.ValueKind.WithDefault -> kind.value
      else -> {
        reportPropertyError("Property has wrong kind: ${objProperty.valueKind}", objProperty)
        return
      }
    }
    val changeToMutable = objProperty.valueType is ValueType.Collection<*, *> && !objProperty.valueType.isReferenceType()
    val javaType = if (changeToMutable) getJavaMutableType(objProperty) else getJavaType(objProperty)
    val toMutable = when {
      changeToMutable && objProperty.valueType is ValueType.List<*> -> ".${StorageCollection.toMutableWorkspaceList}()"
      changeToMutable && objProperty.valueType is ValueType.Set<*> -> ".${StorageCollection.toMutableWorkspaceSet}()"
      else -> ""
    }
    if (expression.startsWith("=")) {
      +"${explicitApiModifier}var ${objProperty.javaName}: $javaType $expression$toMutable"
    }
    else {
      +"${explicitApiModifier}var ${objProperty.javaName}: $javaType = $expression$toMutable"
    }
  }
}

private fun GeneratorContext.getPrimitiveDefaultValue(
  objProperty: ObjProperty<*, *>,
  valueType: ValueType.Primitive<*>,
  isOptional: Boolean,
): String {
  if (isOptional) return "null"
  return when (valueType) {
    ValueType.Int, ValueType.Long, ValueType.Short, ValueType.Byte -> "0"
    ValueType.UShort, ValueType.UInt, ValueType.ULong, ValueType.UByte -> "0u"
    ValueType.Boolean -> "false"
    ValueType.Char -> "0.toChar()"
    ValueType.Float -> "0f"
    ValueType.Double -> "0.0"
    ValueType.String -> {
      reportPropertyError("String should be `lateinit` without a default value", objProperty)
      ""
    }
  }
}

private fun CodeContext.implWsDataBlockCode(objProperty: ObjProperty<*, *>) {
  val rawType = objProperty.valueType
  val (isOptional, propertyType) = if (rawType is ValueType.Optional<*>)
    true to rawType.type
  else
    false to rawType
  val name = objProperty.javaName
  when (propertyType) {
    is ValueType.Primitive<*> -> {
      if (propertyType is ValueType.String && !isOptional) {
        +"${explicitApiModifier}lateinit var $name: String"
        return
      }
      val javaType = getJavaType(objProperty, propertyType)
      val defaultValue = getPrimitiveDefaultValue(objProperty, propertyType, isOptional)
      val optionalSuffix = if (isOptional) "?" else "" // non-optional propertyType is passed to `getJavaType`
      +"${explicitApiModifier}var $name: $javaType$optionalSuffix = $defaultValue"
    }
    is ValueType.ObjRef<*> -> {
      reportPropertyError("Reference type at EntityData not supported", objProperty)
    }
    is ValueType.Collection<*, *> -> {
      if (propertyType.isReferenceType()) {
        reportPropertyError("Reference type at EntityData not supported", objProperty)
        return
      }
      if (isOptional) {
        +"var $name: ${getJavaMutableType(objProperty, propertyType)}? = null"
      }
      else {
        +"lateinit var $name: ${getJavaMutableType(objProperty, propertyType)}"
      }
    }
    is ValueType.Map<*, *>, is ValueType.JvmClass -> {
      if (isOptional) {
        +"var $name: ${getJavaType(objProperty, propertyType)}? = null"
      }
      else {
        +"lateinit var $name: ${getJavaType(objProperty, propertyType)}"
      }
    }
    is ValueType.Optional<*> -> {
      reportPropertyError("Optional properties should be unwrapped at this point in data class", objProperty)
    }
    else -> {
      reportPropertyError("Unsupported property type: $propertyType", objProperty)
    }
  }
}

private fun CodeContext.dataPropertyIsInitializedCode(objProperty: ObjProperty<*, *>) {
  when (objProperty.valueType) {
    ValueType.Int, ValueType.Boolean, ValueType.Char, ValueType.Long, ValueType.Float, ValueType.Double,
    ValueType.Short, ValueType.Byte, ValueType.UByte, ValueType.UShort, ValueType.UInt, ValueType.ULong,
      -> { /* do nothing */
    }
    is ValueType.String, is ValueType.JvmClass, is ValueType.Collection<*, *>, is ValueType.Map<*, *> -> {
      val capitalizedPropertyName = objProperty.javaName.replaceFirstChar { it.titlecaseChar() }
      +"internal fun is${capitalizedPropertyName}Initialized(): Boolean = ::${objProperty.javaName}.isInitialized"
    }
    else -> unsupportedTypeError(objProperty.valueType, objProperty)
  }
}
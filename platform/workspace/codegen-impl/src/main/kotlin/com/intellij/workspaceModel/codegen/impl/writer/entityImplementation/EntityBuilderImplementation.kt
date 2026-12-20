// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.codegen.impl.writer.entityImplementation

import com.intellij.workspaceModel.codegen.deft.meta.ObjClass
import com.intellij.workspaceModel.codegen.deft.meta.ValueType
import com.intellij.workspaceModel.codegen.impl.dsl.CodeContext
import com.intellij.workspaceModel.codegen.impl.writer.ConnectionId
import com.intellij.workspaceModel.codegen.impl.writer.LibraryEntity
import com.intellij.workspaceModel.codegen.impl.writer.ModifiableWorkspaceEntityBase
import com.intellij.workspaceModel.codegen.impl.writer.MutableWorkspaceList
import com.intellij.workspaceModel.codegen.impl.writer.MutableWorkspaceSet
import com.intellij.workspaceModel.codegen.impl.writer.VirtualFileUrl
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntity
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntityBaseMembers
import com.intellij.workspaceModel.codegen.impl.writer.WorkspaceEntityBaseMembers.calculateSymbolicIdFun
import com.intellij.workspaceModel.codegen.impl.writer.collectionProperties
import com.intellij.workspaceModel.codegen.impl.writer.extensions.compatibleJavaBuilderName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaFullName
import com.intellij.workspaceModel.codegen.impl.writer.extensions.javaName
import com.intellij.workspaceModel.codegen.impl.writer.getAllProperties
import com.intellij.workspaceModel.codegen.impl.writer.getToStringProperty
import com.intellij.workspaceModel.codegen.impl.writer.getVfuProperties
import com.intellij.workspaceModel.codegen.impl.writer.referenceNameToSyntheticSymbolicIdFieldName
import com.intellij.workspaceModel.codegen.impl.writer.referencesInSymbolicId
import com.intellij.workspaceModel.codegen.impl.writer.symbolicIdIsInitializedCode

fun CodeContext.entityBuilderImplementationCode(objClass: ObjClass<*>, hasConnections: Boolean) {
  section("internal class Builder(result: ${objClass.javaDataName}?): ${ModifiableWorkspaceEntityBase}<${objClass.javaFullName}, ${objClass.javaDataName}>(result), ${objClass.compatibleJavaBuilderName}") {
    +"internal constructor(): this(${objClass.javaDataName}())"

    section("override fun checkInitialization()") {
      val properties = getAllProperties(objClass, withSymbolicId = false, withOptional = false, withDefault = false)
      for (property in properties) {
        builderPropertyIsInitializedCode(property)
      }
      symbolicIdIsInitializedCode(objClass)
    }

    if (hasConnections) {
      section("override fun ${WorkspaceEntityBaseMembers.connectionIdListFun}(): List<${ConnectionId}>") {
        +"return connections"
      }
    }

    val collectionFields = collectionProperties(objClass)
    if (collectionFields.isNotEmpty()) {
      section("override fun afterModification()") {
        +"super.afterModification()"
        collectionFields.forEach { field ->
          line("val collection_${field.javaName} = getEntityData().${field.javaName}")
          if (field.valueType is ValueType.List<*>) {
            `if`("collection_${field.javaName} is ${MutableWorkspaceList}<*>") {
              line("collection_${field.javaName}.cleanModificationUpdateAction()")
            }
          }
          if (field.valueType is ValueType.Set<*>) {
            `if`("collection_${field.javaName} is ${MutableWorkspaceSet}<*>") {
              line("collection_${field.javaName}.cleanModificationUpdateAction()")
            }
          }
        }
      }
    }

    // "Relabeling code, move information from dataSource to this builder"
    section("override fun relabel(dataSource: ${WorkspaceEntity}, parents: Set<${WorkspaceEntity}>?)") {
      line("dataSource as ${objClass.javaFullName}")
      val properties = getAllProperties(objClass, withSymbolicId = false, withRefs = false)
      for (property in properties) {
        val valueTypeRaw = property.valueType
        val (valueType, safeCall) = if (valueTypeRaw is ValueType.Optional<*>) {
          valueTypeRaw.type to "?"
        }
        else {
          valueTypeRaw to ""
        }
        when (valueType) {
          is ValueType.List<*> -> line("if (this.${property.name} != dataSource.${property.name}) this.${property.name} = dataSource.${property.name}${safeCall}.toMutableList()")
          is ValueType.Set<*> -> line("if (this.${property.name} != dataSource.${property.name}) this.${property.name} = dataSource.${property.name}${safeCall}.toMutableSet()")
          is ValueType.Map<*, *> -> line("if (this.${property.name} != dataSource.${property.name}) this.${property.name} = dataSource.${property.name}${safeCall}.toMutableMap()")
          else -> line("if (this.${property.name} != dataSource.${property.name}) this.${property.name} = dataSource.${property.name}")
        }
      }

      line("updateChildToParentReferences(parents)")
    }

    val vfuProperties = getVfuProperties(objClass)
    if (vfuProperties.isNotEmpty()) {
      section("override fun collectVirtualFileUrls(): Set<${VirtualFileUrl.simpleName}>") {
        if (vfuProperties.size == 1 && vfuProperties.values.first().size == 1) {
          val vfu = vfuProperties.values.first().single()
          when {
            vfu.isCollection && vfu.nullable -> +"return this.${vfu.access}.filterNotNull().toSet()"
            vfu.isCollection -> +"return this.${vfu.access}.toSet()"
            vfu.nullable -> +"return setOfNotNull(this.${vfu.access})"
            else -> +"return setOf(this.${vfu.access})"
          }
        } else {
          +"val result = HashSet<${VirtualFileUrl.simpleName}>()"
          for (vfu in vfuProperties.values.flatten()) {
            when {
              vfu.isCollection && vfu.nullable -> +"result.addAll(this.${vfu.access}.filterNotNull())"
              vfu.isCollection -> +"result.addAll(this.${vfu.access})"
              vfu.nullable -> +"this.${vfu.access}?.let { result.add(it) }"
              else -> +"result.add(this.${vfu.access})"
            }
          }
          +"return result"
        }
      }
    }
    if (objClass.name == LibraryEntity.simpleName) {
      section("override fun index()") {
        +"super.index()"
        if (objClass.name == LibraryEntity.simpleName) {
          +"val jarDirectories = roots.filter { it.inclusionOptions != LibraryRoot.InclusionOptions.ROOT_ITSELF }.mapTo(HashSet()) { it.url }"
          +"indexJarDirectories(this, jarDirectories)"
        }
      }
    }

    val referencesInSymbolicId = referencesInSymbolicId(objClass)

    val propertiesToGenerate = getAllProperties(objClass, withSymbolicId = false, withEntitySource = false)
    for (property in propertiesToGenerate) {
      generateBuilderPropertyCode(objClass, property, vfuProperties)
    }

    +"override fun getEntityClass(): Class<${objClass.javaFullName}> = ${objClass.javaFullName}::class.java"

    customBuilderToString(objClass)

    if (!referencesInSymbolicId.isNullOrEmpty()) {
      section("override fun $calculateSymbolicIdFun()") {
        for (reference in referencesInSymbolicId) {
          val referenceAsBase = "_${reference.name}AsBase"
          +"val $referenceAsBase = ${reference.name} as ${ModifiableWorkspaceEntityBase}<*,*>"
          +"$referenceAsBase.$calculateSymbolicIdFun()"
          val syntheticName = referenceNameToSyntheticSymbolicIdFieldName(reference.name)
          +"getEntityData(true).${syntheticName} = ${reference.name}.symbolicId"
        }
      }
    }
  }
}

private fun CodeContext.customBuilderToString(objClass: ObjClass<*>) {
  val toStringProperty = getToStringProperty(objClass) ?: return
  +"override fun toString()=${toStringProperty.expression}"
}


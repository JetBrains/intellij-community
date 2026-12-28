package com.intellij.workspaceModel.codegen.impl.writer

import com.intellij.workspaceModel.codegen.deft.meta.CompiledObjModule
import com.intellij.workspaceModel.codegen.deft.meta.ExtProperty
import com.intellij.workspaceModel.codegen.deft.meta.ObjClass
import com.intellij.workspaceModel.codegen.deft.meta.ObjModule
import com.intellij.workspaceModel.codegen.deft.meta.ObjProperty
import com.intellij.workspaceModel.codegen.deft.meta.ValueType
import com.intellij.workspaceModel.codegen.impl.dsl.GeneratorContext
import com.intellij.workspaceModel.codegen.impl.writer.entityImplementation.isEntityWithSymbolicId
import com.intellij.workspaceModel.codegen.impl.writer.extensions.allSuperClasses
import com.intellij.workspaceModel.codegen.impl.writer.extensions.isComputable
import com.intellij.workspaceModel.codegen.impl.writer.extensions.unwrapReferenceType
import com.intellij.workspaceModel.codegen.impl.writer.extensions.isReferenceType
import com.intellij.workspaceModel.codegen.impl.writer.extensions.refsFields

internal fun GeneratorContext.checkSuperTypes(objClass: ObjClass<*>) {
  objClass.superTypes.filterIsInstance<ObjClass<*>>().forEach { superClass ->
    if (!superClass.openness.extendable) {
      reportClassError("Class '${superClass.name}' cannot be extended", objClass)
    }
    else if (!superClass.openness.openHierarchy && superClass.module != objClass.module) {
      reportClassError("Class '${superClass.name}' cannot be extended from other modules", objClass)
    }
  }
}

internal fun GeneratorContext.checkSymbolicId(objClass: ObjClass<*>) {
  if (!objClass.isEntityWithSymbolicId) return
  if (objClass.openness == ObjClass.Openness.abstract) return
  // not objClass.symbolicIdProperty, because that will find the property from the super
  val property = objClass.fields.firstOrNull { it.name == symbolicIdPropertyName }
  if (property == null) {
    reportClassError("Class extends '${WorkspaceEntityWithSymbolicId.simpleName}' but " +
                     "doesn't override 'WorkspaceEntityWithSymbolicId.getSymbolicId' property", objClass)
    return
  }
  val expression = (property.valueKind as? ObjProperty.ValueKind.Computable)?.expression
  if (expression == null) {
    reportPropertyError("Could not read symbolicId expression", property)
  } else if (expression.trimStart().first() == '{') {
    reportPropertyError("Property symbolicId should be defined via expression body 'get() = YourSymbolicIdImpl(...)' but was: " +
                        expression, property)
  }
}

internal fun GeneratorContext.checkProperty(objProperty: ObjProperty<*, *>) {
  checkInheritance(objProperty)
  checkImmutable(objProperty)
  checkPropertyType(objProperty)
}

private fun GeneratorContext.checkImmutable(objProperty: ObjProperty<*, *>) {
  if (objProperty.mutable) {
    reportPropertyError("An immutable interface can't contain mutable properties", objProperty)
  }
}

private fun GeneratorContext.checkPropertyType(objProperty: ObjProperty<*, *>) {
  val errorMessage = when (val type = objProperty.valueType) {
    is ValueType.ObjRef<*> -> {
      if (type.child) "Child references should always be nullable"
      else null
    }

    else -> checkType(type)
  }
  if (errorMessage != null) {
    reportPropertyError(errorMessage, objProperty)
  }
}

private fun checkType(type: ValueType<*>): String? = when (type) {
  is ValueType.Optional -> when (type.type) {
    is ValueType.List<*> -> "Optional lists aren't supported"
    is ValueType.Set<*> -> "Optional sets aren't supported"
    else -> checkType(type.type)
  }

  is ValueType.Set<*> -> {
    if (type.elementType.isReferenceType()) {
      "Set of references isn't supported"
    }
    else checkType(type.elementType)
  }

  is ValueType.Map<*, *> -> {
    checkType(type.keyType) ?: checkType(type.valueType)
  }

  else -> null
}

private fun GeneratorContext.checkInheritance(objProperty: ObjProperty<*, *>) {
  objProperty.receiver.allSuperClasses.mapNotNull { it.fieldsByName[objProperty.name] }.forEach { overriddenField ->
    if (!overriddenField.open) {
      reportPropertyError("Property '${overriddenField.receiver.name}::${overriddenField.name}' cannot be overridden", objProperty)
    }
  }
}

internal fun GeneratorContext.checkExtensionFields(module: CompiledObjModule) {
  module.extensions.forEach { extProperty ->
    if (!extProperty.valueType.isReferenceType()) {
      reportPropertyError("Extension property is supposed to be a reference to another entity only.", extProperty)
    }
    else if (!extProperty.isComputable) {
      val valueType = extProperty.valueType
      if (valueType is ValueType.ObjRef<*> && !valueType.child) {
        reportPropertyError("Parent references in extension properties should be nullable", extProperty)
      }
      else {
        checkReference(extProperty, module)
      }
    }
  }
}

private fun ObjClass<*>.isSameOrSubClassOf(other: ObjClass<*>): Boolean =
  this == other || other in this.allSuperClasses

private fun ObjClass<*>.isInSameHierarchy(other: ObjClass<*>): Boolean =
  this.isSameOrSubClassOf(other) || other.isSameOrSubClassOf(this)

private fun allReferenceProperties(
  objClass: ObjClass<*>,
  extraModules: Collection<ObjModule> = emptyList(),
): List<ObjProperty<*, *>> {
  val ownReferences = getAllReferenceProperties(objClass)
  val hierarchy = buildSet {
    add(objClass)
    addAll(objClass.allSuperClasses)
  }
  val modules = buildSet {
    hierarchy.forEach { add(it.module) }
    addAll(extraModules)
  }
  val extensionReferences = modules.flatMap { it.extensions }.filter {
    !it.isComputable && it.valueType.isReferenceType() && it.receiver in hierarchy
  }
  return ownReferences + extensionReferences
}

private fun GeneratorContext.checkConflictingReferences(
  referenceField: ObjProperty<*, *>,
  receiverClass: ObjClass<*>,
  module: CompiledObjModule?,
): Boolean {
  val referenceRef = unwrapReferenceType(referenceField.valueType) ?: return false
  val referenceTarget = referenceRef.target
  val extraModules = buildSet {
    if (module != null) add(module)
    if (referenceField is ExtProperty<*, *>) add(referenceField.module)
    add(referenceTarget.module)
    referenceTarget.allSuperClasses.forEach { add(it.module) }
  }
  val allRefs = allReferenceProperties(receiverClass, extraModules)
  val conflicting = allRefs.filter { other ->
    if (other == referenceField) return@filter false
    val otherRef = unwrapReferenceType(other.valueType) ?: return@filter false
    if (!referenceTarget.isInSameHierarchy(otherRef.target)) return@filter false
    val isOppositeEndOfSameConnection =
      referenceField.receiver == otherRef.target &&
      other.receiver == referenceTarget &&
      referenceRef.child != otherRef.child
    !isOppositeEndOfSameConnection
  }
  if (conflicting.isNotEmpty()) {
    val firstConflict = conflicting.first()
    reportPropertyError(
      """
        |More than one reference to ${referenceTarget.name} (or its hierarchy) declared on ${receiverClass.name}:
        |${firstConflict.receiver.name}#${firstConflict.name}
        |${referenceField.receiver.name}#${referenceField.name}
      """.trimMargin(),
      referenceField,
    )
    return true
  }
  return false
}

// TODO
fun GeneratorContext.checkReference(referenceField: ObjProperty<*, *>, module: CompiledObjModule? = null) {
  fun fail(message: String) = reportPropertyError(message, referenceField)

  val receiver = referenceField.receiver
  val referenceTarget = unwrapReferenceType(referenceField.valueType)!!.target
  if (checkConflictingReferences(referenceField, receiver, module)) {
    return
  }

  val extensionModules = buildSet {
    add(referenceTarget.module)
    add(receiver.module)
    if (module != null) add(module)
    if (referenceField is ExtProperty<*, *>) add(referenceField.module)
  }
  val allExtensions = extensionModules.flatMap { it.extensions }
    .filter { !it.isComputable && it.valueType.isReferenceType() }

  val otherReference =
    referenceTarget.refsFields.filter { unwrapReferenceType(it.valueType)!!.target == receiver && it != referenceField } +
    allExtensions.filter { unwrapReferenceType(it.valueType)!!.target == receiver && it.receiver == referenceTarget && it != referenceField }
  if (otherReference.isEmpty()) {
    fail("""
      |Reference should be declared at both entities. It exist at ${receiver.name}#${referenceField.name}, but is absent at ${referenceTarget.name}.
      | Probably missing `val ${referenceTarget.name}.missingReference: ${receiver.name} by WorkspaceEntity.extension()`
    """.trimMargin())
    return
  }
  if (otherReference.size > 1) {
    fail("""
        |More then one reference to ${receiver.name} declared: 
        |${otherReference[0].receiver.name}#${otherReference[0].name}
        |${otherReference[1].receiver.name}#${otherReference[1].name}
        |""".trimMargin())
    return
  }
  val referencedField = otherReference[0]
  if (unwrapReferenceType(referenceField.valueType)!!.child == unwrapReferenceType(referencedField.valueType)!!.child) {
    val (childStr, fix) = if (unwrapReferenceType(referenceField.valueType)!!.child) {
      "child" to "Probably @Parent annotation is missing from one of the properties."
    }
    else {
      "parent" to "Probably both properties are annotated with @Parent, while only one should be."
    }
    fail("Both fields ${receiver.name}#${referenceField.name} and ${referenceTarget.name}#${referencedField.name} are marked as $childStr. $fix")
  }
}

fun GeneratorContext.checkReferences(objClass: ObjClass<*>, module: CompiledObjModule? = null) {
  for (referenceField in getAllReferenceProperties(objClass)) {
    this.checkReference(referenceField, module)
  }
}

internal fun GeneratorContext.checkReferenceCycles(objClass: ObjClass<*>, module: CompiledObjModule? = null) {
  val cycle = findReferenceCycle(objClass, module, followChildren = true)
    ?: findReferenceCycle(objClass, module, followChildren = false)?.asReversed()
  if (cycle != null) {
    reportClassError("Cycle in entity references detected: ${cycle.joinToString(" -> ") { it.name }}", objClass)
  }
}

private data class CycleSearchState(val objClass: ObjClass<*>, val hasNonSelfRef: Boolean)

private data class CycleEdgeTarget(val objClass: ObjClass<*>, val isSelfRefStep: Boolean)

private fun findReferenceCycle(
  start: ObjClass<*>,
  module: CompiledObjModule?,
  followChildren: Boolean,
): List<ObjClass<*>>? {
  val extraModules = if (module != null) listOf(module) else emptyList()
  val knownTypes = LinkedHashSet<ObjClass<*>>()
  val scannedModules = HashSet<ObjModule>()
  val visited = HashSet<CycleSearchState>()
  val prev = HashMap<CycleSearchState, CycleSearchState>()
  val queue = ArrayDeque<CycleSearchState>()

  fun scanModule(objModule: ObjModule) {
    if (!scannedModules.add(objModule)) return
    knownTypes.addAll(objModule.types)
    for (dep in objModule.dependencies) {
      scanModule(dep)
    }
  }

  scanModule(start.module)
  if (module != null) scanModule(module)

  fun nextTargets(current: ObjClass<*>): List<CycleEdgeTarget> {
    scanModule(current.module)
    val result = ArrayList<CycleEdgeTarget>()
    for (prop in allReferenceProperties(current, extraModules)) {
      val ref = unwrapReferenceType(prop.valueType) ?: continue
      if (ref.child != followChildren) continue
      val target = ref.target
      scanModule(target.module)
      val isSelfRefEdge = target.isInSameHierarchy(current)
      if (target != current) {
        result.add(CycleEdgeTarget(target, isSelfRefStep = isSelfRefEdge))
      }
      for (candidate in knownTypes) {
        if (target in candidate.allSuperClasses && candidate != current) {
          val isSelfRefStep = isSelfRefEdge || candidate.isInSameHierarchy(current)
          result.add(CycleEdgeTarget(candidate, isSelfRefStep = isSelfRefStep))
        }
      }
    }
    return result
  }

  val startState = CycleSearchState(start, hasNonSelfRef = false)
  visited.add(startState)
  queue.addLast(startState)

  while (queue.isNotEmpty()) {
    val currentState = queue.removeFirst()
    for (edge in nextTargets(currentState.objClass)) {
      val nextHasNonSelfRef = currentState.hasNonSelfRef || !edge.isSelfRefStep
      if (edge.objClass == start) {
        if (nextHasNonSelfRef) {
          val path = ArrayList<ObjClass<*>>()
          path.add(start)
          var state: CycleSearchState? = currentState
          while (state != null && state != startState) {
            path.add(state.objClass)
            state = prev[state]
          }
          path.add(start)
          path.reverse()
          return path
        }
        continue
      }
      val nextState = CycleSearchState(edge.objClass, nextHasNonSelfRef)
      if (visited.add(nextState)) {
        prev[nextState] = currentState
        queue.addLast(nextState)
      }
    }
  }

  return null
}
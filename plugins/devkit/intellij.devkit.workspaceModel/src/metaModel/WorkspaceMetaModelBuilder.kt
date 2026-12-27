// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.workspaceModel.metaModel

import com.intellij.devkit.workspaceModel.metaModel.impl.CompiledObjModuleImpl
import com.intellij.devkit.workspaceModel.metaModel.impl.ExtPropertyImpl
import com.intellij.devkit.workspaceModel.metaModel.impl.ObjClassImpl
import com.intellij.devkit.workspaceModel.metaModel.impl.OwnPropertyImpl
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.workspaceModel.codegen.deft.meta.CompiledObjModule
import com.intellij.workspaceModel.codegen.deft.meta.ExtProperty
import com.intellij.workspaceModel.codegen.deft.meta.Obj
import com.intellij.workspaceModel.codegen.deft.meta.ObjClass
import com.intellij.workspaceModel.codegen.deft.meta.ObjProperty
import com.intellij.workspaceModel.codegen.deft.meta.OwnProperty
import com.intellij.workspaceModel.codegen.deft.meta.ValueType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.scopes.packageScope
import org.jetbrains.kotlin.analysis.api.scopes.staticMemberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.containingModule
import org.jetbrains.kotlin.analysis.api.symbols.findPackage
import org.jetbrains.kotlin.analysis.api.symbols.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.sealedClassInheritors
import org.jetbrains.kotlin.analysis.api.symbols.sourcePsiSafe
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.idea.stubindex.KotlinExactPackagesIndex
import org.jetbrains.kotlin.name.StandardClassIds
import java.util.concurrent.ConcurrentHashMap

internal class WorkspaceMetaModelBuilder(
  private val processAbstractTypes: Boolean,
  private val project: Project,
  private val targetModule: KaModule,
) {
  private val objModuleByName = ConcurrentHashMap<String, CompiledObjModuleAndK2Module>()
  private val javaPsiFacade = JavaPsiFacade.getInstance(project)
  private val allProjectScope = GlobalSearchScope.allScope(project)

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  fun getObjModule(
    packageName: String,
    kaModule: KaModule,
  ): CompiledObjModule = analyze(kaModule) {
    val ktFile = KotlinExactPackagesIndex.get(packageName, project, kaModule.contentScope).firstOrNull()
                 ?: throw MetaModelBuilderException("Cannot find any files with package $packageName in module ${kaModule}", null)
    val packageSymbol = findPackage(ktFile.packageFqName)
                        ?: throw MetaModelBuilderException("Could not find package $packageName in module ${kaModule}", null)
    getObjModule(packageName, packageSymbol, kaModule)
  }

  context(session: KaSession)
  private fun getObjModule(
    packageName: String,
    packageSymbol: KaPackageSymbol,
    kaModule: KaModule,
  ): CompiledObjModule {
    val cached = objModuleByName[packageName]
    if (cached != null && cached.kotlinModule == kaModule) return cached.compiledObjModule
    val objModuleStub = createObjModuleStub(packageName, packageSymbol, kaModule)
    val compiledObjModule = registerObjModuleContent(packageSymbol, objModuleStub, kaModule)
    objModuleByName[packageName] = compiledObjModule and kaModule
    return compiledObjModule
  }

  context(session: KaSession)
  private fun registerObjModuleContent(
    packageSymbol: KaPackageSymbol,
    objModuleStub: ObjModuleStub,
    kaModule: KaModule,
  ): CompiledObjModule {
    val extensionProperties = packageSymbol.packageScope.callables
      .filterIsInstance<KaPropertySymbol>()
      .filter { it.isExtension }
      .filter { it.containingModule == kaModule }
      .mapNotNull { propertySymbol ->
        propertySymbol.receiverType?.expandedSymbol
          ?.takeIf { receiverClassSymbol -> isEntityInterface(receiverClassSymbol) && !isEntityBuilderInterface(receiverClassSymbol) }
          ?.takeIf { isEntityReference(propertySymbol.returnType) }
          ?.let { propertySymbol to it }
      }
    return objModuleStub.registerContent(useSiteSession, extensionProperties.toList())
  }

  context(session: KaSession)
  private fun createObjModuleStub(
    packageName: String,
    packageSymbol: KaPackageSymbol,
    kaModule: KaModule,
  ): ObjModuleStub {
    val module = CompiledObjModuleImpl(packageName)

    val entityTypes = packageSymbol.packageScope.declarations
      .filterIsInstance<KaClassSymbol>()
      .filter { isEntityInterface(it) }
      .filter { it.containingModule == kaModule }
      .sortedBy { it.name }
      .map { it to createObjTypeStub(it, module) }
      .toList()

    val moduleAbstractTypes = moduleAbstractTypes()
    return ObjModuleStub(module, entityTypes, moduleAbstractTypes, kaModule)
  }

  context(session: KaSession)
  private fun getObjClass(entityInterface: KaClassSymbol): ObjClass<*> {
    val packageSymbol = getPackageSymbol(entityInterface)
    if (packageSymbol == null) {
      throw MetaModelBuilderException("Cannot find package for ${entityInterface.name ?: entityInterface}", entityInterface.sourcePsiSafe())
    }
    val objModule = getObjModule(entityInterface.packageName, packageSymbol, entityInterface.containingModule)
    val objClass = entityInterface.name?.identifier?.let { entityInterfaceName -> objModule.types.find { it.name == entityInterfaceName } }
    if (objClass == null) {
      throw MetaModelBuilderException("Cannot find class ${entityInterface.name ?: entityInterface} in module ${objModule.name}",
                                      entityInterface.sourcePsiSafe())
    }
    return objClass
  }

  private inner class ObjModuleStub(
    val compiledObjModule: CompiledObjModuleImpl,
    // TODO: storing KaClassSymbol is unsafe, ObjModuleStub should inherit from KaLifetimeOwner
    val entityTypes: List<Pair<KaClassSymbol, ObjClassImpl<Obj>>>,
    val moduleAbstractTypes: List<KaClassSymbol>,
    val kaModule: KaModule,
  ) /* : KaLifetimeOwner */ {
    @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
    fun registerContent(kaSession: KaSession, extProperties: List<Pair<KaPropertySymbol, KaClassSymbol>>): CompiledObjModule =
      with(kaSession) {
        var extPropertyId = 0
        for ((classSymbol, objType) in entityTypes) {
          val extendedAbstract = mutableSetOf<String>()
          val superProperties = mutableListOf<KaPropertySymbol>()

          val superSymbols = classSymbol.superTypes.map { it.expandedSymbol }.filterIsInstance<KaClassSymbol>()
          for (superSymbol in superSymbols) {
            if (isEntityInterface(superSymbol)) {
              val superClass = findObjClass(superSymbol)
              objType.addSuperType(superClass)
              extendedAbstract.add(superClass.name)
            }
            else {
              val properties = classSymbol.memberScope.callables
                .filterIsInstance<KaPropertySymbol>().toList()
                .filter { it.containingModule == kaModule }
              superProperties.addAll(properties)
            }
            if (isEntitySource(superSymbol)) {
              throw MetaModelBuilderException("${classSymbol.javaClassFqn} should not extend WorkspaceEntity and EntitySource at the same time",
                                              classSymbol.sourcePsiSafe())
            }
          }
          if (extendedAbstract.size > 1) {
            throw MetaModelBuilderException("${classSymbol.javaClassFqn} should not extend multiple @Abstract entities: " +
                                            extendedAbstract.joinToString(", "), classSymbol.sourcePsiSafe())
          }

          val declaredProperties = classSymbol.declaredMemberScope.callables
            .filterIsInstance<KaPropertySymbol>().toList()
            .filter { it.containingModule == kaModule }
            // Compiled Kotlin metadata does not keep declaration order, so sort external properties by name.
            .let { properties -> if (kaModule == targetModule) properties else properties.sortedBy { it.name } }
          val allProperties = (declaredProperties + superProperties).distinctBy { it.name }

          for ((propertyId, propertySymbol) in allProperties.withIndex()) {
            val kind = computeKind(propertySymbol)
            if (kind !is ObjProperty.ValueKind.Computable ||
                // We can't simply skip all `Computable` because some of them are SymbolicIds
                // propertySymbol.overriddenDescriptors.isNotEmpty()
                propertySymbol.allOverriddenSymbols.any() || isCustomToString(propertySymbol)
            ) {
              try {
                val ownProperty = createOwnProperty(propertySymbol, propertyId, objType)
                objType.addField(ownProperty)
              }
              catch (e: InternalMetaModelBuilderException) {
                entityMetaError("Unsupported property type '${e.message}'", propertySymbol.sourcePsiSafe() ?: classSymbol.sourcePsiSafe())
              }
            }
          }

          compiledObjModule.addType(objType)
        }

        registerModuleAbstractTypes()

        for ((extProperty, receiverClass) in extProperties) {
          try {
            val extPropertyMeta = createExtProperty(extProperty, receiverClass, extPropertyId++)
            compiledObjModule.addExtension(extPropertyMeta)
          }
          catch (e: InternalMetaModelBuilderException) {
            entityMetaError("Unsupported property type '${e.message}'", extProperty.sourcePsiSafe())
          }
        }

        compiledObjModule
      }

    context(session: KaSession)
    private fun registerModuleAbstractTypes() {
      for (abstractTypeClassSymbol in moduleAbstractTypes) {
        val javaClassFqn = abstractTypeClassSymbol.javaClassFqn
        val superTypes = abstractTypeClassSymbol.superTypesJavaFqns
        val blobType = ValueType.Blob<Any>(javaClassFqn, superTypes)

        val inheritors = mutableListOf<ValueType.JvmClass<*>>()
        val inheritorsKtClasses = inheritors(abstractTypeClassSymbol, allProjectScope, kaModule.contentScope)
        for (inheritor in inheritorsKtClasses) {
          analyze(inheritor) {
            val inheritorSymbol = inheritor.namedClassSymbol ?: continue
            if (inheritorSymbol.packageName == compiledObjModule.name && inheritorSymbol.name.identifier != "NonPersistentEntitySource" && inheritorSymbol.containingModule == this@ObjModuleStub.kaModule) {
              try {
                val inheritorValueType = classSymbolToValueType(inheritorSymbol, hashMapOf(javaClassFqn to blobType), true)
                inheritors.add(inheritorValueType)
              }
              catch (e: InternalMetaModelBuilderException) {
                entityMetaError("Unsupported type '${e.message}'", inheritorSymbol.sourcePsiSafe())
              }
            }
          }
        }

        if (inheritors.isNotEmpty()) {
          compiledObjModule.addAbstractType(ValueType.AbstractClass<Any>(javaClassFqn, superTypes, inheritors))
        }
      }
    }

    context(session: KaSession)
    private fun createOwnProperty(
      property: KaPropertySymbol,
      propertyId: Int,
      receiver: ObjClassImpl<Obj>,
    ): OwnProperty<Obj, *> {
      val hasParentAnnotation = isParent(property)
      val valueType = convertType(property.returnType, hashMapOf(), hasParentAnnotation)
      val propertyAnnotations = getAnnotations(property)
      return OwnPropertyImpl(receiver,
                             property.name.identifier,
                             valueType,
                             computeKind(property),
                             property.isAnnotatedBy(WorkspaceModelDefaults.OPEN_ANNOTATION.classId),
                             !property.isVal,
                             false,
                             false,
                             propertyId,
                             propertyAnnotations,
                             property.sourcePsiSafe())
    }

    context(session: KaSession)
    private fun createExtProperty(
      extProperty: KaPropertySymbol,
      receiverClass: KaClassSymbol,
      extPropertyId: Int,
    ): ExtProperty<*, *> {
      val hasParentAnnotation = isParent(extProperty)
      val valueType = convertType(extProperty.returnType, hashMapOf(), hasParentAnnotation)
      val propertyAnnotations = extProperty.getter?.let { getAnnotations(it) } ?: emptyList()

      return ExtPropertyImpl(findObjClass(receiverClass),
                             extProperty.name.identifier,
                             valueType,
                             computeKind(extProperty),
                             extProperty.isAnnotatedBy(WorkspaceModelDefaults.OPEN_ANNOTATION.classId),
                             !extProperty.isVal,
                             false,
                             compiledObjModule,
                             extPropertyId,
                             propertyAnnotations,
                             extProperty.sourcePsiSafe())
    }

    context(session: KaSession)
    private fun convertType(
      type: KaType,
      knownTypes: MutableMap<String, ValueType.Blob<*>>,
      hasParentAnnotation: Boolean,
    ): ValueType<*> {
      if (type !is KaClassType) throw MetaModelBuilderException("$type is not a class in module ${compiledObjModule.name}",
                                                                type.expandedSymbol?.sourcePsiSafe())
      if (type.isMarkedNullable) {
        val nonNullableType = type.withNullability(false)
        return ValueType.Optional(convertType(nonNullableType, knownTypes, hasParentAnnotation))
      }

      val symbol = type.expandedSymbol
      if (symbol is KaClassSymbol) {
        val kotlinDefaultValueType = ObjTypeConverter[type.symbol.classId]
        if (kotlinDefaultValueType != null) return kotlinDefaultValueType

        if (type.isSubtypeOf(StandardClassIds.Collection)) {
          val typeArguments = type.typeArguments.mapNotNull { it.type }
          val genericType = convertType(typeArguments.first(), knownTypes, hasParentAnnotation)
          when {
            type.isSubtypeOf(StandardClassIds.List) -> return ValueType.List(genericType)
            type.isSubtypeOf(StandardClassIds.Set) -> return ValueType.Set(genericType)
            else -> return unsupportedType(type.toString())
          }
        }

        if (type.isSubtypeOf(StandardClassIds.Map)) {
          val (keyType, valueType) = type.typeArguments.mapNotNull { it.type }
          val convertedKeyType = convertType(keyType, knownTypes, hasParentAnnotation)
          val convertedValueType = convertType(valueType, knownTypes, hasParentAnnotation)
          return ValueType.Map(convertedKeyType, convertedValueType)
        }

        if (symbol.classKind == KaClassKind.INTERFACE && type.isSubtypeOf(WorkspaceModelDefaults.WORKSPACE_ENTITY.classId)) {
          return ValueType.ObjRef(!hasParentAnnotation, findObjClass(symbol))
        }

        return classSymbolToValueType(symbol, knownTypes, processAbstractTypes)
      }

      return unsupportedType(type.toString())
    }

    context(session: KaSession)
    private fun findObjClass(classSymbol: KaClassSymbol): ObjClass<*> {
      if (classSymbol.packageOrDie.asString() == compiledObjModule.name) {
        return entityTypes.find { it.first.classId == classSymbol.classId }?.second
               ?: throw MetaModelBuilderException("Cannot find ${classSymbol.name} in ${compiledObjModule.name}",
                                                  classSymbol.sourcePsiSafe())
      }
      return getObjClass(classSymbol)
    }

    context(session: KaSession)
    private fun classSymbolToValueType(
      classSymbol: KaClassSymbol,
      knownTypes: MutableMap<String, ValueType.Blob<*>>,
      processAbstractTypes: Boolean,
    ): ValueType.JvmClass<*> {
      val javaClassFqn = classSymbol.javaClassFqn
      val superTypesJavaFqns = superTypesJavaFqns(classSymbol, javaPsiFacade, allProjectScope)

      val blobType = ValueType.Blob<Any>(javaClassFqn, superTypesJavaFqns)
      if (knownTypes.containsKey(javaClassFqn) || isBlob(classSymbol)) {
        return blobType
      }

      knownTypes[javaClassFqn] = blobType

      return when {
        classSymbol.classKind == KaClassKind.OBJECT -> ValueType.Object<Any>(javaClassFqn, superTypesJavaFqns,
                                                                             createProperties(classSymbol, knownTypes).toList())
        classSymbol.classKind == KaClassKind.ENUM_CLASS -> {
          val enumEntries =
            classSymbol.staticMemberScope.callables.filterIsInstance<KaEnumEntrySymbol>().map { it.name.asString() }.sorted()
          ValueType.Enum<Any>(javaClassFqn, superTypesJavaFqns, enumEntries.toList(),
                              createProperties(classSymbol, knownTypes).withoutEnumFields().toList())
        }
        classSymbol.modality == KaSymbolModality.SEALED && classSymbol is KaNamedClassSymbol -> {
          val subclasses = classSymbol.sealedClassInheritors
            .map { convertType(it.defaultType, knownTypes, false) as ValueType.JvmClass<*> }
          ValueType.AbstractClass<Any>(javaClassFqn, superTypesJavaFqns, subclasses)
        }
        classSymbol.classKind == KaClassKind.INTERFACE || classSymbol.modality != KaSymbolModality.FINAL -> {
          if (!processAbstractTypes) {
            throw MetaModelBuilderException("$javaClassFqn is abstract type. Abstract types are not supported in generator",
                                            classSymbol.sourcePsiSafe())
          }
          val inheritors = inheritors(classSymbol, allProjectScope)
            .mapNotNull { ktClassOrObject ->
              analyze(ktClassOrObject) {
                val inheritorSymbol = ktClassOrObject.namedClassSymbol
                if (inheritorSymbol != null && (!isEntitySource(inheritorSymbol) || inheritorSymbol.packageName == compiledObjModule.name)) {
                  classSymbolToValueType(inheritorSymbol, knownTypes, processAbstractTypes)
                }
                else null
              }
            }
          ValueType.AbstractClass<Any>(javaClassFqn, superTypesJavaFqns, inheritors)
        }
        else -> ValueType.FinalClass<Any>(javaClassFqn, superTypesJavaFqns, createProperties(classSymbol, knownTypes).toList())
      }
    }

    context(session: KaSession)
    private fun createProperties(classSymbol: KaClassSymbol, knownTypes: MutableMap<String, ValueType.Blob<*>>) =
      classSymbol.memberScope.callables
        .filterIsInstance<KaPropertySymbol>()
        .sortedBy { symbol -> symbol.name }
        .map { propertySymbol ->
          propertySymbol.location
          ValueType.ClassProperty(propertySymbol.name.identifier, convertType(propertySymbol.returnType, knownTypes, false))
        }
  }

  private fun Sequence<ValueType.ClassProperty<*>>.withoutEnumFields() = filterNot { it.name == "name" || it.name == "ordinal" }
}

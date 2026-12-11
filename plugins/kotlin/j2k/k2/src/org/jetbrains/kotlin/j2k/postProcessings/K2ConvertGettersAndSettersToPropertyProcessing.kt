// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DuplicatedCode")

package org.jetbrains.kotlin.j2k.postProcessings

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.OverridingMethodsSearch
import com.intellij.psi.search.searches.ReferencesSearch.search
import com.intellij.psi.util.parentOfType
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue.ArrayValue
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue.EnumEntryValue
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.scopes.declaredMemberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.directlyOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget.PROPERTY_GETTER
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget.PROPERTY_SETTER
import org.jetbrains.kotlin.idea.base.analysis.api.utils.findSamSymbolOrNull
import org.jetbrains.kotlin.idea.base.psi.addAnnotation
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclarationBefore
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.base.psi.setPropertyInitializer
import org.jetbrains.kotlin.idea.base.util.decapitalizeAsciiOnly
import org.jetbrains.kotlin.idea.base.util.or
import org.jetbrains.kotlin.idea.base.util.projectScope
import org.jetbrains.kotlin.idea.codeinsight.utils.isRedundantGetter
import org.jetbrains.kotlin.idea.codeinsight.utils.isRedundantSetter
import org.jetbrains.kotlin.idea.codeinsight.utils.removeRedundantGetter
import org.jetbrains.kotlin.idea.codeinsight.utils.removeRedundantSetter
import org.jetbrains.kotlin.idea.codeinsight.utils.setVisibility
import org.jetbrains.kotlin.idea.refactoring.isAbstract
import org.jetbrains.kotlin.idea.refactoring.isInterfaceClass
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.references.readWriteAccess
import org.jetbrains.kotlin.idea.util.CommentSaver
import org.jetbrains.kotlin.idea.util.renderToStringIfPresent
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.j2k.ConverterContext
import org.jetbrains.kotlin.j2k.PostProcessing
import org.jetbrains.kotlin.j2k.PostProcessingApplier
import org.jetbrains.kotlin.j2k.PostProcessingTarget
import org.jetbrains.kotlin.j2k.asExplicitLabel
import org.jetbrains.kotlin.j2k.asGetterName
import org.jetbrains.kotlin.j2k.asSetterName
import org.jetbrains.kotlin.j2k.descendantsOfType
import org.jetbrains.kotlin.j2k.elements
import org.jetbrains.kotlin.j2k.escaped
import org.jetbrains.kotlin.j2k.externalCodeProcessing.JKFakeFieldData
import org.jetbrains.kotlin.j2k.externalCodeProcessing.JKFieldData
import org.jetbrains.kotlin.j2k.externalCodeProcessing.JKPhysicalMethodData
import org.jetbrains.kotlin.j2k.externalCodeProcessing.NewExternalCodeProcessing
import org.jetbrains.kotlin.j2k.fqNameWithoutCompanions
import org.jetbrains.kotlin.j2k.resolve
import org.jetbrains.kotlin.j2k.unpackedReferenceToProperty
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.lexer.KtTokens.ABSTRACT_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.CONST_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.EQ
import org.jetbrains.kotlin.lexer.KtTokens.FIELD_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.FINAL_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.INTERNAL_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.OPEN_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.OVERRIDE_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.PRIVATE_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.PROTECTED_KEYWORD
import org.jetbrains.kotlin.lexer.KtTokens.PUBLIC_KEYWORD
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.psiUtil.PsiChildRange
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.forEachDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.isPrivate
import org.jetbrains.kotlin.psi.psiUtil.visibilityModifierTypeOrDefault
import org.jetbrains.kotlin.resolution.KtResolvableCall

/**
 * This processing tries to convert functions that look like getters and setters
 * into a single property, taking into account various complicated rules
 * of what makes a legal Kotlin property (for example, regarding inheritance)
 */
internal class K2ConvertGettersAndSettersToPropertyProcessing : PostProcessing {
    private data class ApplicationInfo(
        val converter: ClassConverter,
        val klass: KtClassOrObject,
        val propertiesWithAccessors: List<PropertyWithAccessors>
    )

    private class Applier(private val info: ApplicationInfo) : PostProcessingApplier {
        override fun apply() {
            val (converter, klass, propertiesWithAccessors) = info
            // TODO change everything to PSI element pointers
            converter.convertClass(klass, propertiesWithAccessors)
        }
    }

    private class UsagesApplier(
        private val converter: ClassConverter,
        private val propertiesWithAccessors: List<PropertyWithAccessors>
    ) : PostProcessingApplier {
        override fun apply() {
            converter.rewriteUsages(propertiesWithAccessors)
        }
    }

    override fun computeAppliers(target: PostProcessingTarget, converterContext: ConverterContext): List<PostProcessingApplier> {
        val ktElements = target.elements().filterIsInstance<KtElement>().ifEmpty { return emptyList() }
        val psiFactory = KtPsiFactory(converterContext.project)

        val externalProcessingUpdater = ExternalProcessingUpdater(converterContext.externalCodeProcessor)
        val propertiesDataByClass = PropertiesDataCollector.collectPropertiesData(ktElements).ifEmpty { return emptyList() }

        val index = buildUsageIndex(propertiesDataByClass.flatMap { it.value }, ktElements)

        val filter = PropertiesDataFilter(ktElements, index, psiFactory)
        val classesWithAccessors = mutableMapOf<KtClassOrObject, List<PropertyWithAccessors>>()

        for ([klass, propertiesData] in propertiesDataByClass) {
            analyze(klass) {
                val propertiesWithAccessors = filter.filter(klass, propertiesData)
                classesWithAccessors += klass to propertiesWithAccessors
                externalProcessingUpdater.update(klass, propertiesWithAccessors)
            }
        }

        val converter = ClassConverter(psiFactory, index, collectOuterReceivers(index))
        return listOf(UsagesApplier(converter, classesWithAccessors.values.flatten())) +
                classesWithAccessors.map { (klass, propertiesWithAccessors) ->
                    Applier(ApplicationInfo(converter, klass, propertiesWithAccessors))
                }
    }
}


private typealias UsageIndex = Map<KtElement, List<SmartPsiElementPointer<KtElement>>>

private fun buildUsageIndex(
    propertiesData: List<PropertyData>,
    scopeElements: List<PsiElement>
): UsageIndex {

    val fullScope = LocalSearchScope(scopeElements.toTypedArray())
    return propertiesData.flatMap { data ->
        listOfNotNull(
            data.realProperty?.property,
            data.realGetter?.function,
            data.realGetter?.target,
            data.realSetter?.function,
            data.realSetter?.target
        )
    }.distinct().associateWith { element ->
        search(element, fullScope, true).findAll().mapNotNull { (it.element as? KtElement)?.createSmartPointer() }
    }
}

/**
 * Finds the unqualified usages in an inner class or an object expression that take an outer class instance as the receiver.
 * There, `this` is the instance of the nearest class, so the rewrite of such a usage writes `this` with the label of the receiver class.
 * A usage that does not resolve gets the label of the declaring class when that class contains the usage.
 */
private fun collectOuterReceivers(index: UsageIndex): Map<SmartPsiElementPointer<KtElement>, String> = buildMap {
    for ((declaration, pointers) in index) {
        val declaringClass = declaration.getStrictParentOfType<KtClassOrObject>()
        for (pointer in pointers) {
            val usage = pointer.element ?: continue
            val usageClass = usage.getStrictParentOfType<KtClassOrObject>()?.takeIf { it != declaringClass } ?: continue
            val receiverClassName = analyze(usage) {
                val receiver = (usage as? KtResolvableCall)?.resolveSuccessfulCall()?.simple?.dispatchReceiver as? KaImplicitReceiverValue
                when (val receiverClass = receiver?.symbol) {
                    null -> declaringClass?.takeIf { it.isAncestor(usage) }?.name
                    usageClass.symbol -> null
                    else -> (receiverClass as? KaNamedClassSymbol)?.name?.asString()
                }
            } ?: continue
            put(pointer, "this@${receiverClassName.escaped()}")
        }
    }
}

private fun UsageIndex.usagesOf(element: KtElement): List<KtElement> = this[element]?.mapNotNull { it.element } ?: emptyList()

private fun UsageIndex.usagesWithin(element: KtElement, scope: PsiElement): List<KtElement> =
    usagesOf(element).filter { scope.isAncestor(it) }


private val GETTER_APPLICABLE_ANNOTATION_TARGETS = setOf("FUNCTION", "PROPERTY_GETTER", "METHOD")
private val PROPERTY_APPLICABLE_ANNOTATION_TARGETS = setOf("PROPERTY")
private val JAVA_TARGET_CLASS_ID = ClassId.fromString("java/lang/annotation/Target")

context(_: KaSession)
private fun KaAnnotation.isApplicableToGetterButNotProperty(): Boolean {
    val annotationClass = constructorSymbol?.containingDeclaration as? KaNamedClassSymbol ?: return false
    val targets = annotationClass.annotations
        .filter { it.classId == StandardNames.FqNames.targetClassId || it.classId == JAVA_TARGET_CLASS_ID }
        .flatMap { (it.arguments.firstOrNull()?.expression as? ArrayValue)?.values.orEmpty() }
        .mapNotNull { (it as? EnumEntryValue)?.callableId?.callableName?.asString() }
        .toSet()
        .ifEmpty { return false }

    return targets.any { it in GETTER_APPLICABLE_ANNOTATION_TARGETS } && targets.none { it in PROPERTY_APPLICABLE_ANNOTATION_TARGETS }
}

/**
 * Extracts groups of (getter, setter, property) for a class
 * that are potentially eligible to be converted to a single property
 */
private object PropertiesDataCollector {
    private val propertyNameToSuperType: MutableMap<Pair<KtClassOrObject, String>, KaType> = mutableMapOf()

    fun collectPropertiesData(ktElements: List<KtElement>): Map<KtClassOrObject, List<PropertyData>> {
        val result = ktElements
            .descendantsOfType<KtClassOrObject>()
            // KtEnumEntrySymbol is not a KtClassOrObjectSymbol, so we skip enum entries here
            // TODO handle enum overrides (KTIJ-29782)
            .filterNot { it is KtEnumEntry }
            .groupBy(KtClassOrObject::getContainingKtFile)
            .flatMap { (file, classes) ->
                analyze(file) {
                    classes.sortedByInheritance()
                }
            }.associateWith { collectPropertiesData(it) }

        propertyNameToSuperType.clear() // flush KaTypes
        return result
    }

    context(_: KaSession)
    private fun List<KtClassOrObject>.sortedByInheritance(): List<KtClassOrObject> {
        val sorted = mutableListOf<KtClassOrObject>()
        val visited = Array(size) { false }

        val symbols = mapNotNull { it.symbol as? KaClassSymbol }
        val symbolToIndex = symbols.withIndex().associate { it.value to it.index }
        val outers = symbols.map { symbol ->
            symbol.superClassAndSuperInterfaces().mapNotNull { symbolToIndex[it] }
        }

        fun dfs(current: Int) {
            visited[current] = true
            for (outer in outers[current]) {
                if (!visited[outer]) {
                    dfs(outer)
                }
            }
            sorted.add(get(current))
        }

        for (index in symbols.indices) {
            if (!visited[index]) {
                dfs(index)
            }
        }

        return sorted
    }

    private fun collectPropertiesData(klass: KtClassOrObject): List<PropertyData> {
        val propertyInfos: List<PropertyInfo> = klass.declarations.mapNotNull { it.asPropertyInfo() }
        val propertyInfoGroups: Collection<List<PropertyInfo>> =
            propertyInfos.groupBy { it.name.removePrefix("is").decapitalizeAsciiOnly() }.values

        val propertyDataList = propertyInfoGroups.mapNotNull { group ->
            analyze(klass) {
                collectPropertyData(klass, group)
            }
        }

        return propertyDataList
    }

    context(_: KaSession)
    private fun collectPropertyData(klass: KtClassOrObject, propertyInfoGroup: List<PropertyInfo>): PropertyData? {
        val property = propertyInfoGroup.firstNotNullOfOrNull { it as? RealProperty }
        val getter = propertyInfoGroup.firstNotNullOfOrNull { it as? RealGetter }
        val setter = propertyInfoGroup.firstNotNullOfOrNull { it as? RealSetter }?.takeIf { setterCandidate ->
            if (getter == null) return@takeIf true
            val getterType = getter.function.symbol.returnType
            val setterType = setterCandidate.function.symbol.valueParameters.first().returnType

            // The inferred nullability of accessors may be different due to semi-random reasons,
            // so we check types compatibility ignoring nullability. Anyway, the final property type will be nullable if necessary.
            getterType.isSubtypeOf(setterType.withNullability(true))
        }

        val accessor = getter ?: setter ?: return null
        val name = accessor.name
        val functionSymbol = accessor.function.symbol as? KaNamedFunctionSymbol ?: return null

        // Fun interfaces cannot have abstract properties
        if (klass.isSamSymbol(functionSymbol)) return null

        val superDeclarationOwner = functionSymbol.getSuperDeclarationOwner()
        val type = propertyNameToSuperType[superDeclarationOwner to name]
            ?: calculatePropertyType(getter?.function, setter?.function)
            ?: return null
        propertyNameToSuperType[klass to name] = type

        val renderedType =
            KaRenderer.withShortNames.renderToStringIfPresent(type.takeIf { it !is KaErrorType })
                ?: getter?.function?.typeReference?.text
                ?: setter?.function?.valueParameters?.firstOrNull()?.typeReference?.text

        return PropertyData(property, getter, setter, renderedType)
    }

    private fun KtDeclaration.asPropertyInfo(): PropertyInfo? {
        return when (this) {
            is KtProperty -> RealProperty(this, name ?: return null)
            is KtNamedFunction -> asGetter() ?: asSetter()
            else -> null
        }
    }

    private fun KtNamedFunction.asGetter(): Getter? {
        val name = name?.asGetterName() ?: return null
        if (valueParameters.isNotEmpty()) return null
        if (typeParameters.isNotEmpty()) return null

        val returnExpression = bodyExpression?.statements()?.singleOrNull() as? KtReturnExpression
        val property = returnExpression?.returnedExpression?.unpackedReferenceToProperty()
        return analyze(this) {
            val getterType = type()
            val singleTimeUsedTarget = property?.takeIf {
                it.containingClass() == containingClass() && getterType != null && it.type()?.semanticallyEquals(getterType) == true
            }

            RealGetter(this@asGetter, singleTimeUsedTarget, name, singleTimeUsedTarget != null)
        }
    }

    private fun KtNamedFunction.asSetter(): Setter? {
        val name = name?.asSetterName() ?: return null
        val parameter = valueParameters.singleOrNull() ?: return null
        if (typeParameters.isNotEmpty()) return null

        return analyze(this) {
            if (symbol.returnType.classId != KaStandardTypeClassIds.UNIT) return null

            val binaryExpression = bodyExpression?.statements()?.singleOrNull() as? KtBinaryExpression
            val property = binaryExpression?.let { expression ->
                if (expression.operationToken != EQ) return@let null
                val right = expression.right as? KtNameReferenceExpression ?: return@let null
                if (right.resolve() != parameter) return@let null
                expression.left?.unpackedReferenceToProperty()
            }

            val singleTimeUsedTarget = property?.takeIf {
                val parameterType = parameter.type() ?: return@takeIf false
                it.containingClass() == containingClass() && it.type()?.semanticallyEquals(parameterType) == true
            }

            RealSetter(this@asSetter, singleTimeUsedTarget, name, singleTimeUsedTarget != null)
        }
    }

    private fun KtExpression.statements(): List<KtExpression> =
        if (this is KtBlockExpression) statements else listOf(this)

    context(_: KaSession)
    private fun KtClassOrObject.isSamSymbol(functionSymbol: KaNamedFunctionSymbol): Boolean {
        if (functionSymbol.modality != KaSymbolModality.ABSTRACT) return false
        val classSymbol = classSymbol as? KaNamedClassSymbol ?: return false
        return classSymbol.isFun && classSymbol.findSamSymbolOrNull() != null
    }

    context(_: KaSession)
    private fun KaFunctionSymbol.getSuperDeclarationOwner(): KtClassOrObject? {
        val overriddenDeclaration = directlyOverriddenSymbols.firstOrNull()?.psi as? KtDeclaration
        return overriddenDeclaration?.containingClassOrObject
    }

    context(_: KaSession)
    private fun calculatePropertyType(getter: KtNamedFunction?, setter: KtNamedFunction?): KaType? {
        val getterType = getter?.symbol?.returnType
        val setterType = setter?.symbol?.valueParameters?.singleOrNull()?.returnType
        return when {
            getterType != null && getterType.isMarkedNullable -> getterType
            setterType != null && setterType.isMarkedNullable -> setterType
            else -> getterType ?: setterType
        }
    }
}

/**
 * Filters the accessors that are eligible for conversion to property
 */
private class PropertiesDataFilter(
    private val elements: List<KtElement>,
    private val index: UsageIndex,
    private val psiFactory: KtPsiFactory
) {
    context(_: KaSession)
    fun filter(klass: KtClassOrObject, propertiesData: List<PropertyData>): List<PropertyWithAccessors> {
        val classSymbol = klass.classSymbol ?: return emptyList()
        val superSymbols = classSymbol.superClassAndSuperInterfaces()

        // TODO
        //  There is a problem when we first convert a getter to property of a super interface
        //  and then we need to extract the new property from the super interface scope to convert the subclass.
        //  It looks like we need some reanalysis that is not happening with Analysis API
        //  (i.e., we are getting the previous getter instead of a property, and so cannot properly convert the subclass).
        //  Tests:
        //   - org.jetbrains.kotlin.j2k.NewJavaToKotlinConverterMultiFileTestGenerated.testDetectPropertiesMultipleFiles
        //   - org.jetbrains.kotlin.j2k.NewJavaToKotlinConverterMultiFileTestGenerated.testInterfaceWithGetterInOtherFile
        val superVariableSymbols = superSymbols.flatMap { superSymbol ->
            superSymbol.declaredMemberScope.callables().filterIsInstance<KaVariableSymbol>()
        }
        val superVariableNameToSymbol = superVariableSymbols.associateBy { it.name.toString() }

        return propertiesData.mapNotNull { getPropertyWithAccessors(it, klass, classSymbol, superVariableNameToSymbol) }
    }

    context(_: KaSession)
    private fun getPropertyWithAccessors(
        propertyData: PropertyData,
        klass: KtClassOrObject,
        classSymbol: KaClassSymbol,
        superVariableNameToSymbol: Map<String, KaVariableSymbol>
    ): PropertyWithAccessors? {
        val (realProperty, rawGetter, rawSetter, renderedType) = propertyData
        val realGetter = rawGetter?.withTargetResolved(realProperty)
        val realSetter = rawSetter?.withTargetResolved(realProperty)

        val name = realGetter?.name ?: realSetter?.name ?: return null
        if (renderedType == null) return null

        fun getterIsCompatibleWithSetter(): Boolean {
            if (realGetter == null || realSetter == null) return true
            if (klass.isInterfaceClass() && realGetter.function.hasOverrides() != realSetter.function.hasOverrides()) return false
            return true
        }

        fun getterUsesDifferentProperty(): Boolean =
            realProperty != null && realGetter?.target != null && realGetter.target != realProperty.property

        fun accessorsOverrideFunctions(): Boolean =
            realGetter?.function?.hasSuperFunction() == true || realSetter?.function?.hasSuperFunction() == true

        fun propertyIsAccessedBypassingNonPureAccessors(): Boolean {
            if (realProperty == null) return false
            if ((realGetter == null || realGetter.isPure) && (realSetter == null || realSetter.isPure)) return false

            if (!realProperty.property.isPrivate()) return true
            return realProperty.property.hasUsagesOutsideOf(
                inElement = klass.containingKtFile,
                outsideElements = listOfNotNull(realGetter?.function, realSetter?.function)
            )
        }

        fun propertyIsAccessedOnAnotherInstance(): Boolean {
            if (realProperty == null) return false

            if (realGetter != null) {
                val getFieldOfOtherInstanceInGetter = index.usagesOf(realProperty.property).any { element ->
                    if (element !is KtNameReferenceExpression) return@any false
                    val parent = element.parent
                    parent is KtQualifiedExpression
                            && !parent.receiverExpression.isReferenceToThis()
                            && realGetter.function.isAncestor(element)
                }
                if (getFieldOfOtherInstanceInGetter) return true
            }
            if (realSetter != null) {
                val assignFieldOfOtherInstance = index.usagesOf(realProperty.property).any { element ->
                    if (element !is KtNameReferenceExpression) return@any false
                    if (!element.readWriteAccess(useResolveForReadWrite = true).isWrite) return@any false
                    val parent = element.parent
                    parent is KtQualifiedExpression && !parent.receiverExpression.isReferenceToThis()
                }
                if (assignFieldOfOtherInstance) return true
            }

            return false
        }

        // If a real accessor is annotated with an annotation with the "FUNCTION" target only,
        // we can't change it into a property accessor.
        // Also, don't touch JUnit test methods.
        fun accessorsAreAnnotatedWithFunctionOnlyAnnotations(): Boolean {
            fun KaNamedClassSymbol.getExistingAnnotationTargets(): Set<String> {
                val targetAnnotation = annotations.firstOrNull { it.classId == StandardNames.FqNames.targetClassId } ?: return emptySet()
                val targets = (targetAnnotation.arguments.firstOrNull()?.expression as? ArrayValue)?.values ?: return emptySet()
                return targets.mapNotNull { (it as? EnumEntryValue)?.callableId?.callableName?.asString() }.toSet()
            }

            fun KaAnnotation.isInapplicable(requiredTarget: String): Boolean {
                val annotationSymbol = constructorSymbol?.containingDeclaration as? KaNamedClassSymbol ?: return false
                if (junitTestAnnotations.contains(annotationSymbol.classId)) return true
                val existingTargets = annotationSymbol.getExistingAnnotationTargets()
                return existingTargets.contains("FUNCTION") && !existingTargets.contains(requiredTarget)
            }

            val symbolToTargetPairs = listOf(
                realGetter?.function?.symbol to "PROPERTY_GETTER",
                realSetter?.function?.symbol to "PROPERTY_SETTER",
            )

            for ((functionSymbol, requiredTarget) in symbolToTargetPairs) {
                val accessorAnnotations = functionSymbol?.annotations ?: continue
                val hasInapplicableAnnotation = accessorAnnotations.any { it.isInapplicable(requiredTarget) }
                if (hasInapplicableAnnotation) return true
            }

            return false
        }

        fun createFakeGetter(name: String): FakeGetter? {
            return when {
                // TODO write a test for this branch, may be related to KTIJ-8621, KTIJ-8673
                realProperty?.property?.overridesVarProperty() == true ->
                    FakeGetter(name, body = null, modifiersText = "")

                superVariableNameToSymbol[name]?.let { variable ->
                    !variable.isVal && variable.containingSymbol != classSymbol
                } == true -> FakeGetter(name, body = psiFactory.createExpression("super.$name"), modifiersText = "")

                else -> null
            }
        }

        fun createMergedProperty(name: String, renderedType: String): MergedProperty? =
            if (realGetter?.target != null
                && realGetter.target.name != realGetter.name
                && (realSetter == null || realSetter.target != null)
            ) MergedProperty(name, renderedType, isVar = realSetter != null, realGetter.target) else null

        fun createFakeSetter(name: String, mergedProperty: MergedProperty?): FakeSetter? = when {
            realProperty?.property?.isVar == true ->
                FakeSetter(name, body = null, modifiersText = "")

            // Var property cannot be overridden by val
            realProperty?.property?.overridesVarProperty() == true || superVariableNameToSymbol[name]?.isVal == false ->
                FakeSetter(
                    name,
                    body = psiFactory.createBlock("super.$name = $name"),
                    modifiersText = ""
                )

            // Need setter with restricted visibility
            realGetter != null
                    && (realProperty != null
                    && realProperty.property.visibilityModifierTypeOrDefault() != realGetter.function.visibilityModifierTypeOrDefault()
                    && realProperty.property.isVar
                    || mergedProperty != null
                    && mergedProperty.mergeTo.visibilityModifierTypeOrDefault() != realGetter.function.visibilityModifierTypeOrDefault()
                    && mergedProperty.mergeTo.isVar
                    ) ->
                FakeSetter(name, body = null, modifiersText = null)

            else -> null
        }

        if (!getterIsCompatibleWithSetter() ||
            getterUsesDifferentProperty() ||
            accessorsOverrideFunctions() ||
            propertyIsAccessedBypassingNonPureAccessors() ||
            propertyIsAccessedOnAnotherInstance() ||
            accessorsAreAnnotatedWithFunctionOnlyAnnotations()
        ) return null

        // Avoid shadowing outer properties with the same name
        if (realProperty == null && isNameShadowed(name, classSymbol.containingSymbol)) return null

        val getter = realGetter ?: createFakeGetter(name) ?: return null
        val mergedProperty = createMergedProperty(name, renderedType)
        val setter = realSetter ?: createFakeSetter(name, mergedProperty)

        val isVar = setter != null
        val property = mergedProperty?.copy(isVar = isVar)
            ?: realProperty?.copy(isVar = isVar)
            ?: FakeProperty(name, renderedType, isVar)

        val fieldAnnotationsToRetargetToGetter =
            if (realProperty != null && realGetter != null && getter.target == null && setter?.target == null) {
                val propertySymbol = realProperty.property.symbol as? KaPropertySymbol
                val candidateAnnotations =
                    propertySymbol?.annotations.orEmpty() + propertySymbol?.backingFieldSymbol?.annotations.orEmpty()
                candidateAnnotations.mapNotNull { annotation ->
                    val entry = annotation.psi as? KtAnnotationEntry ?: return@mapNotNull null
                    val currentTarget = entry.useSiteTarget?.getAnnotationUseSiteTarget()
                    if (currentTarget != null && currentTarget != AnnotationUseSiteTarget.FIELD) return@mapNotNull null
                    if (annotation.isApplicableToGetterButNotProperty()) entry.createSmartPointer() else null
                }.distinct()
            } else {
                emptyList()
            }

        return PropertyWithAccessors(property, getter, setter, fieldAnnotationsToRetargetToGetter)
    }

    context(_: KaSession)
    private fun KtProperty.overridesVarProperty(): Boolean =
        symbol.directlyOverriddenSymbols.any { (it as? KaVariableSymbol)?.isVal == false }

    private fun KtNamedFunction.hasOverrides(): Boolean {
        val lightMethod = toLightMethods().singleOrNull() ?: return false
        if (OverridingMethodsSearch.search(lightMethod).findFirst() != null) return true
        if (elements.size == 1) return false
        return elements.any { element ->
            OverridingMethodsSearch.search(lightMethod, LocalSearchScope(element), true).findFirst() != null
        }
    }

    context(_: KaSession)
    private fun KtNamedFunction.hasSuperFunction(): Boolean =
        symbol.directlyOverriddenSymbols.toList().isNotEmpty()

    context(_: KaSession)
    private fun isNameShadowed(name: String, parent: KaSymbol?): Boolean {
        if (parent !is KaClassSymbol) return false
        val parentHasSameNamedVariable = parent.declaredMemberScope
            .callables(Name.identifier(name))
            .filterIsInstance<KaVariableSymbol>()
            .any()

        return parentHasSameNamedVariable || isNameShadowed(name, parent.containingSymbol)
    }

    private fun KtElement.hasUsagesOutsideOf(inElement: KtElement, outsideElements: List<KtElement>): Boolean =
        index.usagesWithin(this, inElement).any { usage ->
            outsideElements.none { it.isAncestor(usage) }
        }

    private inline fun <reified A : RealAccessor> A.withTargetResolved(property: RealProperty?): A = when {
        property == null -> this
        target != null -> this
        index.usagesWithin(property.property, function).isNotEmpty() -> updateTarget(property.property) as A
        else -> this
    }
}

private val junitTestAnnotations: Set<ClassId> = setOf(
    ClassId.fromString("org/junit/Test"),
    ClassId.fromString("org/junit/jupiter/api/Test")
)

private val redundantSetterModifiers: Set<KtModifierKeywordToken> = setOf(
    OVERRIDE_KEYWORD, FINAL_KEYWORD, OPEN_KEYWORD
)

private val redundantGetterModifiers: Set<KtModifierKeywordToken> = redundantSetterModifiers + setOf(
    PUBLIC_KEYWORD, INTERNAL_KEYWORD, PROTECTED_KEYWORD, PRIVATE_KEYWORD
)

private class ExternalProcessingUpdater(private val processing: NewExternalCodeProcessing) {
    context(_: KaSession)
    fun update(klass: KtClassOrObject, propertiesWithAccessors: List<PropertyWithAccessors>) {
        for (propertyWithAccessors in propertiesWithAccessors) {
            updateExternalProcessingInfo(klass, propertyWithAccessors)
        }
    }

    context(_: KaSession)
    private fun updateExternalProcessingInfo(klass: KtClassOrObject, propertyWithAccessors: PropertyWithAccessors) {
        val (property, getter, setter) = propertyWithAccessors

        // convenience variables
        val realGetter = getter as? RealGetter
        val realSetter = setter as? RealSetter

        fun KtNamedFunction.setPropertyForExternalProcessing(fieldData: JKFieldData) {
            val physicalMethodData = (processing.getMember(element = this) as? JKPhysicalMethodData) ?: return
            physicalMethodData.usedAsAccessorOfProperty = fieldData
        }

        val jkFieldData = when (property) {
            is RealProperty -> processing.getMember(property.property)
            is MergedProperty -> processing.getMember(property.mergeTo)
            is FakeProperty -> JKFakeFieldData(
                isStatic = klass is KtObjectDeclaration,
                kotlinElementPointer = null,
                fqName = klass.fqNameWithoutCompanions.child(Name.identifier(property.name)),
                name = property.name
            ).also { processing.addMember(it) }
        } as? JKFieldData

        if (jkFieldData != null) {
            jkFieldData.name = property.name
            realGetter?.function?.setPropertyForExternalProcessing(jkFieldData)
            realSetter?.function?.setPropertyForExternalProcessing(jkFieldData)
        }
    }
}

/**
 * Converts accessors to properties in a single class
 */
private class ClassConverter(
    private val psiFactory: KtPsiFactory,
    private val index: UsageIndex,
    private val outerReceivers: Map<SmartPsiElementPointer<KtElement>, String>,
) {
    fun convertClass(klass: KtClassOrObject, propertiesWithAccessors: List<PropertyWithAccessors>) {
        for (propertyWithAccessors in propertiesWithAccessors) {
            convert(klass, propertyWithAccessors)
        }
    }

    /**
     * Rewrites the usages of the accessors and of the merged properties of all classes before [convertClass] copies the accessor bodies.
     * The pointers of [index] do not follow a copied body.
     * The innermost usage goes first, because a rewrite creates new PSI around its usage.
     */
    fun rewriteUsages(propertiesWithAccessors: List<PropertyWithAccessors>) {
        for ((_, _, setter) in propertiesWithAccessors) {
            if (setter is RealSetter) setter.function.valueParameters.single().rename(setter.parameterName)
        }
        val rewrites = propertiesWithAccessors.flatMap(::usageRewrites).sortedByDescending { it.offset }
        for (rewrite in rewrites) {
            rewrite.usage.element?.let(rewrite.action)
        }
    }

    private class UsageRewrite(val usage: SmartPsiElementPointer<KtElement>, val offset: Int, val action: (KtElement) -> Unit)

    private fun usageRewrites(propertyWithAccessors: PropertyWithAccessors): List<UsageRewrite> {
        val (property, getter, setter) = propertyWithAccessors
        val rewrites = mutableListOf<UsageRewrite>()
        fun addRewrites(target: KtElement, action: (usage: KtElement, receiver: String) -> Unit) {
            for (pointer in index[target].orEmpty()) {
                val usage = pointer.element ?: continue
                val receiver = outerReceivers[pointer] ?: "this"
                rewrites += UsageRewrite(pointer, usage.textRange.startOffset) { action(it, receiver) }
            }
        }

        val ktProperty = when (property) {
            is RealProperty -> property.property
            is MergedProperty -> property.mergeTo
            is FakeProperty -> null
        }
        if (ktProperty != null) {
            val accessorBodies = listOfNotNull(getter.body, setter?.body)
            addRewrites(ktProperty) { usage, receiver ->
                when {
                    accessorBodies.any { it.isAncestor(usage) } -> usage.replaceWithFieldKeyword()
                    property is MergedProperty -> usage.replaceWithPropertyAccess(property.name, receiver)
                }
            }
        }
        if (getter is RealGetter) {
            addRewrites(getter.function) { usage, receiver -> usage.replaceGetterCall(getter.name, receiver) }
        }
        if (setter is RealSetter) {
            addRewrites(setter.function) { usage, receiver -> usage.replaceSetterCall(property.name, receiver) }
        }
        return rewrites
    }

    private fun KtElement.replaceWithFieldKeyword() {
        val parent = parent
        val referenceExpression =
            if (parent is KtQualifiedExpression && parent.receiverExpression.isReferenceToThis()) parent else this
        referenceExpression.replace(psiFactory.createExpression(FIELD_KEYWORD.value))
    }

    private fun KtElement.replaceWithPropertyAccess(name: String, receiver: String) {
        val replacer =
            if (parent is KtQualifiedExpression) psiFactory.createExpression(name)
            else psiFactory.createExpression("$receiver.$name")
        replace(replacer)
    }

    private fun KtElement.replaceGetterCall(propertyName: String, receiver: String) {
        val callExpression = getStrictParentOfType<KtCallExpression>() ?: return
        val qualifier = callExpression.getQualifiedExpressionForSelector()
        if (qualifier != null) {
            qualifier.replace(psiFactory.createExpression("${qualifier.receiverExpression.text}.$propertyName"))
        } else {
            callExpression.replace(psiFactory.createExpression("$receiver.$propertyName"))
        }
    }

    private fun KtElement.replaceSetterCall(propertyName: String, receiver: String) {
        val callExpression = getStrictParentOfType<KtCallExpression>() ?: return
        val qualifier = callExpression.getQualifiedExpressionForSelector()
        val newValue = callExpression.valueArguments.single()
        if (qualifier != null) {
            qualifier.replace(psiFactory.createExpression("${qualifier.receiverExpression.text}.$propertyName = ${newValue.text}"))
        } else {
            callExpression.replace(psiFactory.createExpression("$receiver.$propertyName = ${newValue.text}"))
        }
    }

    private fun convert(klass: KtClassOrObject, propertyWithAccessors: PropertyWithAccessors) {
        val (property, getter, setter) = propertyWithAccessors

        // convenience variables
        val realGetter = getter as? RealGetter
        val realSetter = setter as? RealSetter

        fun getKtProperty(): KtProperty = when (property) {
            is RealProperty -> {
                if (property.property.isVar != property.isVar) {
                    val newKeyword = if (property.isVar) psiFactory.createVarKeyword() else psiFactory.createValKeyword()
                    property.property.valOrVarKeyword.replace(newKeyword)
                }
                property.property
            }

            is FakeProperty -> {
                val newProperty = psiFactory.createProperty(property.name, property.type, property.isVar)
                val anchor = realGetter?.function ?: realSetter?.function
                klass.addMemberDeclarationBefore(newProperty, anchor)
            }

            is MergedProperty -> property.mergeTo
        }

        val ktProperty = getKtProperty()
        val ktGetter = addGetter(getter, ktProperty)
        val ktSetter = setter?.let { addSetter(it, ktProperty) }
        val isOpen = realGetter?.function?.hasModifier(OPEN_KEYWORD) == true || realSetter?.function?.hasModifier(OPEN_KEYWORD) == true

        val getterVisibility = realGetter?.function?.visibilityModifierTypeOrDefault()
        if (getterVisibility != null) {
            ktProperty.setVisibility(getterVisibility)
        }

        fun removeRealAccessors() {
            if (realGetter != null && realGetter.function.isAbstract() && !klass.isInterfaceClass()) {
                ktProperty.addModifierKeyword(ABSTRACT_KEYWORD)
                ktGetter.removeModifierKeyword(ABSTRACT_KEYWORD)
            }

            // Restore the setter's comments first so the getter's end up closer to the property: each
            // restoreKeepingIndent() call inserts its comments immediately before ktProperty, so
            // whichever accessor is processed last ends up right next to the property in the output.
            if (realSetter != null) {
                if (ktSetter?.isRedundant() == true) {
                    realSetter.function.deleteExplicitLabelComments()
                    val commentSaver = CommentSaver(realSetter.function)
                    commentSaver.restoreKeepingIndent(PsiChildRange.singleElement(ktProperty))
                }

                realSetter.function.delete()
            }

            if (realGetter != null) {
                if (ktGetter.isRedundant()) {
                    realGetter.function.deleteExplicitLabelComments()
                    val commentSaver = CommentSaver(realGetter.function)
                    commentSaver.restoreKeepingIndent(PsiChildRange.singleElement(ktProperty))
                }

                realGetter.function.delete()
            }
        }

        removeRealAccessors()

        // If getter & setter do not have backing fields we should remove initializer
        // As we already know that property is not directly used in the code
        // A setter without a body uses the backing field
        if (getter.target == null && (setter == null || setter.target == null && setter.body != null)) {
            ktProperty.setPropertyInitializer(null)
            retargetAnnotationsToGetter(propertyWithAccessors.fieldAnnotationsToRetargetToGetter)
        }

        if (property is MergedProperty) {
            ktProperty.setName(property.name)
        }
        if (isOpen) {
            ktProperty.addModifierKeyword(OPEN_KEYWORD)
        }

        moveAccessorAnnotationsToProperty(ktProperty)
        removeRedundantPropertyAccessors(ktProperty)
        convertGetterToSingleExpressionBody(ktProperty.getter)
        if (ktProperty.getter != null || ktProperty.setter != null) {
            ktProperty.removeModifierKeyword(CONST_KEYWORD)
        }
    }

    private fun removeRedundantPropertyAccessors(property: KtProperty) {
        val getter = property.getter
        val setter = property.setter
        if (getter?.isRedundant() == true) removeRedundantGetter(getter)
        if (setter?.isRedundant() == true) removeRedundantSetter(setter)
    }

    private fun addGetter(getter: Getter, ktProperty: KtProperty): KtPropertyAccessor {
        val ktGetter = psiFactory.createGetter(getter.body, getter.modifiersText)
        for (modifier in redundantGetterModifiers) {
            ktGetter.removeModifierKeyword(modifier)
        }

        if (getter is RealGetter) {
            saveSurroundingComments(getter, ktGetter)
        }

        ktProperty.add(psiFactory.createNewLine(1))
        return ktProperty.add(ktGetter) as KtPropertyAccessor
    }

    private fun KtPsiFactory.createGetter(body: KtExpression?, modifiers: String?): KtPropertyAccessor {
        val propertyText = "val x\n ${modifiers.orEmpty()} get" +
                when (body) {
                    is KtBlockExpression -> "() { return 1 }"
                    null -> ""
                    else -> "() = 1"
                } + "\n"
        val property = createProperty(propertyText)
        val getter = property.getter!!
        val bodyExpression = getter.bodyExpression

        bodyExpression?.replace(body!!)
        return getter
    }

    private fun saveSurroundingComments(accessor: RealAccessor, ktAccessor: KtPropertyAccessor) {
        if (accessor.function.firstChild is PsiComment) {
            ktAccessor.addBefore(psiFactory.createWhiteSpace(), ktAccessor.firstChild)
            ktAccessor.addBefore(accessor.function.firstChild, ktAccessor.firstChild)
        }
        if (accessor.function.lastChild is PsiComment) {
            ktAccessor.add(psiFactory.createWhiteSpace())
            ktAccessor.add(accessor.function.lastChild)
        }
    }

    private fun addSetter(setter: Setter, ktProperty: KtProperty): KtPropertyAccessor {
        val modifiers = setter.modifiersText?.takeIf { it.isNotEmpty() }
            ?: (setter as? RealSetter)?.function?.visibilityModifierTypeOrDefault()?.value
            ?: ktProperty.visibilityModifierTypeOrDefault().value

        val ktSetter = psiFactory.createSetter(setter.body, setter.parameterName, modifiers)
        for (modifier in redundantSetterModifiers) {
            ktSetter.removeModifierKeyword(modifier)
        }

        val classVisibility = ktProperty.parentOfType<KtClassOrObject>()?.visibilityModifierTypeOrDefault()
        if (classVisibility == INTERNAL_KEYWORD || classVisibility == PUBLIC_KEYWORD) {
            ktSetter.removeModifierKeyword(PUBLIC_KEYWORD)
        }

        if (setter is RealSetter) {
            saveSurroundingComments(setter, ktSetter)
        } else {
            val propertyVisibility = ktProperty.visibilityModifierTypeOrDefault()
            ktSetter.setVisibility(propertyVisibility)
        }

        return ktProperty.add(ktSetter) as KtPropertyAccessor
    }

    private fun KtPsiFactory.createSetter(body: KtExpression?, fieldName: String?, modifiers: String?): KtPropertyAccessor {
        val modifiersText = modifiers.orEmpty()
        val propertyText = when (body) {
            null -> "var x = 1\n  get() = 1\n $modifiersText set"
            is KtBlockExpression -> "var x get() = 1\n $modifiersText  set($fieldName) {\n field = $fieldName\n }"
            else -> "var x get() = 1\n $modifiersText set($fieldName) = TODO()"
        }
        val property = createProperty(propertyText)
        val setter = property.setter!!
        if (body != null) {
            setter.bodyExpression?.replace(body)
        }

        return setter
    }

    // A parameter with a special name (`field`) should be renamed
    private fun KtParameter.rename(newName: String) {
        if (name == newName) return

        val renamer = RenamePsiElementProcessor.forElement(this)
        val searchScope = project.projectScope() or useScope
        val findReferences = renamer.findReferences(this, searchScope, false)
        val usageInfos =
            findReferences.mapNotNull { reference ->
                val element = reference.element
                val isBackingField = element is KtNameReferenceExpression &&
                        element.text == FIELD_KEYWORD.value
                        && element.mainReference.resolve() == this
                        && isAncestor(element)
                if (isBackingField) return@mapNotNull null
                renamer.createUsageInfo(this, reference, reference.element)
            }.toTypedArray()
        renamer.renameElement(this, newName, usageInfos, null)
    }

    private fun KtPropertyAccessor.isRedundant(): Boolean =
        // We need to ignore comments because there may be explicit label comments that we must preserve
        if (isGetter) isRedundantGetter(respectComments = false) else isRedundantSetter(respectComments = false)

    // Don't try to save the now useless explicit label comments,
    // they may hurt formatting later
    private fun KtNamedFunction.deleteExplicitLabelComments() {
        forEachDescendantOfType<PsiComment> { comment ->
            if (comment.text.asExplicitLabel() != null) comment.delete()
        }
    }

    private fun retargetAnnotationsToGetter(annotationPointers: List<SmartPsiElementPointer<KtAnnotationEntry>>) {
        for (pointer in annotationPointers) {
            val entry = pointer.element ?: continue
            val ktPsiFactory = KtPsiFactory(entry.project)
            val annotationText = buildString {
                append('@').append(PROPERTY_GETTER.renderName).append(':')
                entry.typeReference?.text?.let(::append)
                entry.valueArgumentList?.text?.let(::append)
            }
            entry.replace(ktPsiFactory.createAnnotationEntry(annotationText))
        }
    }

    private fun moveAccessorAnnotationsToProperty(property: KtProperty) {
        val ktPsiFactory = KtPsiFactory(property.project)

        fun KtAnnotationEntry.addUseSiteTarget(useSiteTarget: AnnotationUseSiteTarget) {
            replace(ktPsiFactory.createAnnotationEntry("@${useSiteTarget.renderName}:${text.drop(1)}"))
        }

        for (accessor in property.accessors.sortedBy { it.isGetter }) {
            for (accessorEntry in accessor.annotationEntries) {
                val propertyEntry = property.addAnnotation(accessorEntry)
                val target = if (accessor.isGetter) PROPERTY_GETTER else PROPERTY_SETTER
                propertyEntry.addUseSiteTarget(target)
            }
            accessor.annotationEntries.forEach { it.delete() }
        }
    }

    private fun convertGetterToSingleExpressionBody(getter: KtPropertyAccessor?) {
        fun KtPropertyAccessor.singleBodyStatementExpression(): KtExpression? =
            bodyBlockExpression?.statements
                ?.singleOrNull()
                ?.let { it as? KtReturnExpression }
                ?.takeIf { it.labeledExpression == null }
                ?.returnedExpression

        if (getter == null) return
        val body = getter.bodyExpression ?: return
        val returnedExpression = getter.singleBodyStatementExpression() ?: return

        val commentSaver = CommentSaver(body)
        getter.addBefore(KtPsiFactory(getter.project).createEQ(), body)
        val newBody = body.replaced(returnedExpression)
        commentSaver.restoreKeepingIndent(PsiChildRange.singleElement(newBody))
    }
}

context(_: KaSession)
private fun KaClassSymbol.superClassAndSuperInterfaces(): List<KaClassSymbol> {
    return superTypes.filter { it.classId != KaStandardTypeClassIds.ANY }.mapNotNull { it.expandedSymbol }
}

private fun KtExpression.isReferenceToThis(): Boolean {
    val reference = when (this) {
        is KtThisExpression -> instanceReference
        is KtReferenceExpression -> this
        is KtQualifiedExpression -> selectorExpression as? KtReferenceExpression
        else -> null
    }
    return reference?.resolve() == this.getStrictParentOfType<KtClassOrObject>()
}

private data class PropertyWithAccessors(
    val property: Property,
    val getter: Getter,
    val setter: Setter?,
    val fieldAnnotationsToRetargetToGetter: List<SmartPsiElementPointer<KtAnnotationEntry>> = emptyList()
)

private data class PropertyData(
    val realProperty: RealProperty?,
    val realGetter: RealGetter?,
    val realSetter: RealSetter?,
    val renderedType: String?
)

private interface PropertyInfo {
    val name: String
}

private interface Accessor : PropertyInfo {
    val target: KtProperty?
    val body: KtExpression?
    val modifiersText: String?
    val isPure: Boolean
}

private sealed class Property : PropertyInfo {
    abstract val isVar: Boolean
}

private data class RealProperty(
    val property: KtProperty,
    override val name: String,
    override val isVar: Boolean = property.isVar
) : Property()

private data class FakeProperty(override val name: String, val type: String, override val isVar: Boolean) : Property()

private data class MergedProperty(
    override val name: String,
    val type: String, // TODO unused!
    override val isVar: Boolean,
    val mergeTo: KtProperty
) : Property()

private sealed class Getter : Accessor

private sealed class Setter : Accessor {
    abstract val parameterName: String
}

private interface FakeAccessor : Accessor {
    override val target: KtProperty?
        get() = null
    override val isPure: Boolean
        get() = true
}

private interface RealAccessor : Accessor {
    val function: KtNamedFunction
    override val body: KtExpression?
        get() = function.bodyExpression
    override val modifiersText: String
        get() = function.modifierList?.text.orEmpty()

    fun updateTarget(newTarget: KtProperty): RealAccessor
}

private data class RealGetter(
    override val function: KtNamedFunction,
    override val target: KtProperty?,
    override val name: String,
    override val isPure: Boolean
) : Getter(), RealAccessor {
    override fun updateTarget(newTarget: KtProperty): RealGetter =
        copy(target = newTarget)
}

private data class FakeGetter(
    override val name: String,
    override val body: KtExpression?,
    override val modifiersText: String
) : Getter(), FakeAccessor

private data class RealSetter(
    override val function: KtNamedFunction,
    override val target: KtProperty?,
    override val name: String,
    override val isPure: Boolean
) : Setter(), RealAccessor {
    override val parameterName: String
        get() = (function.valueParameters.first().name ?: name).fixSetterParameterName()

    override fun updateTarget(newTarget: KtProperty): RealSetter =
        copy(target = newTarget)
}

private data class FakeSetter(
    override val name: String,
    override val body: KtExpression?,
    override val modifiersText: String?
) : Setter(), FakeAccessor {
    override val parameterName: String
        get() = name.fixSetterParameterName()
}

private fun String.fixSetterParameterName(): String =
    if (this == FIELD_KEYWORD.value) "value" else this

context(_: KaSession)
private fun KtDeclaration.type(): KaType? =
    (symbol as? KaCallableSymbol)?.returnType
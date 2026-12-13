// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting

import com.intellij.codeInsight.daemon.impl.analysis.JavaHighlightUtil
import com.intellij.codeInsight.daemon.impl.quickfix.RenameElementFix
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.QuickFixFactory
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.deadCode.UnusedDeclarationInspectionBase
import com.intellij.codeInspection.ex.EntryPointsManager
import com.intellij.codeInspection.ex.EntryPointsManagerBase
import com.intellij.codeInspection.ex.QuickFixWrapper
import com.intellij.find.FindManager
import com.intellij.find.impl.FindManagerBase
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiImportStaticReferenceElement
import com.intellij.psi.PsiImportStaticStatement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.SyntheticElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import com.siyeh.ig.psiutils.SerializationUtils
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiClass
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiField
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiMethods
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiParameters
import org.jetbrains.kotlin.analysis.api.resolution.constructor
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbols
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.canBeAnalysed
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.symbols.importableFqName
import org.jetbrains.kotlin.analysis.api.symbols.intersectionOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.nameOrAnonymous
import org.jetbrains.kotlin.analysis.api.symbols.pointers.restoreSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.config.AnalysisFlags
import org.jetbrains.kotlin.config.ExplicitApiMode
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinMainFunctionDetector
import org.jetbrains.kotlin.idea.base.codeInsight.isEnumValuesSoftDeprecateEnabled
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.projectStructure.scope.KotlinSourceFilterScope
import org.jetbrains.kotlin.idea.base.psi.isConstructorDeclaredProperty
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.base.psi.mustHaveNonEmptyPrimaryConstructor
import org.jetbrains.kotlin.idea.base.searching.usages.KotlinFindUsagesHandlerFactory
import org.jetbrains.kotlin.idea.base.searching.usages.handlers.KotlinFindClassUsagesHandler
import org.jetbrains.kotlin.idea.base.util.projectScope
import org.jetbrains.kotlin.idea.codeinsight.utils.ENUM_STATIC_METHOD_NAMES_WITH_ENTRIES
import org.jetbrains.kotlin.idea.codeinsight.utils.ENUM_STATIC_METHOD_NAMES_WITH_ENTRIES_IN_JAVA
import org.jetbrains.kotlin.idea.codeinsight.utils.canBeReferenceToBuiltInEnumFunction
import org.jetbrains.kotlin.idea.codeinsight.utils.isFinalizeMethod
import org.jetbrains.kotlin.idea.codeinsight.utils.isInheritable
import org.jetbrains.kotlin.idea.codeinsight.utils.isReferenceToBuiltInEnumFunction
import org.jetbrains.kotlin.idea.codeinsight.utils.isSynthesizedFunction
import org.jetbrains.kotlin.idea.codeinsights.impl.base.isCheapEnoughToSearchUsages
import org.jetbrains.kotlin.idea.codeinsights.impl.base.quickFix.RemoveUnusedVariableFix
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinReferencesSearchParameters
import org.jetbrains.kotlin.idea.searching.inheritors.findAllInheritors
import org.jetbrains.kotlin.idea.searching.inheritors.hasAnyInheritors
import org.jetbrains.kotlin.idea.searching.inheritors.hasAnyOverridings
import org.jetbrains.kotlin.idea.util.findAnnotation
import org.jetbrains.kotlin.idea.util.resolveSuccessfulExpressionSymbol
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.JvmStandardClassIds
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtContextParameterList
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtScript
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeParameter
import org.jetbrains.kotlin.psi.KtTypeParameterListOwner
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getChildOfType
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedElementSelector
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.hasActualModifier
import org.jetbrains.kotlin.psi.psiUtil.hasExpectModifier
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.isPrivateNestedClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf
import org.jetbrains.kotlin.psi.simpleNameExpressionRecursiveVisitor
import org.jetbrains.kotlin.resolution.KtResolvable
import org.jetbrains.kotlin.resolution.KtResolvableCall
import org.jetbrains.kotlin.resolve.DataClassResolver
import org.jetbrains.kotlin.util.getPsiMethods

object K2UnusedSymbolUtil {
    private val KOTLIN_ADDITIONAL_ANNOTATIONS: List<String> = listOf("kotlin.test.*", "kotlin.js.JsExport")
    private val DEPRECATION_LEVEL_HIDDEN: FqName = StandardNames.FqNames.deprecationLevel.child(Name.identifier("HIDDEN"))
    private val DEPRECATION_LEVEL_PARAMETER_NAME: Name = Name.identifier("level")

    // Simple PSI-based checks
    fun isApplicableByPsi(declaration: KtNamedDeclaration): Boolean {
        if (declaration.isScriptTopLevelPublicDeclaration()) return false
        // never mark companion object as unused (there are too many reasons it can be needed for)
        if (declaration is KtObjectDeclaration && declaration.isCompanion()) return false
        if (declaration is KtParameter) {
            // nameless parameters like `(Type) -> Unit` make no sense to highlight
            // functional type params like `fun foo(u: (usedParam: Type) -> Unit)` shouldn't be highlighted because they could be implicitly used by lambda arguments
            if (declaration.parent is KtContextParameterList) {
                // the syntax of legacy context receivers, as in `context(Type) fun foo()`, declares a context parameter without a name
                if (declaration.nameIdentifier == null) return false
                val owner = (declaration.parent as KtContextParameterList).ownerDeclaration
                if (owner !is KtNamedFunction && owner !is KtProperty) return false
            }
            if (declaration.isFunctionTypeParameter) return false
            val ownerDeclaration = declaration.ownerDeclaration
            if (ownerDeclaration?.hasModifier(KtTokens.EXTERNAL_KEYWORD) == true) return false
            var containingClass = ownerDeclaration?.containingClassOrObject
            if (ownerDeclaration is KtConstructor<*>) {
                // constructor parameters of data class are considered used because they are implicitly used in equals() (???)
                if (containingClass != null) {
                    if (containingClass.isData()) return false
                    // constructor parameters-fields of value class are considered used because they are implicitly used in equals() (???)
                    if (containingClass is KtClass) {
                        if (containingClass.isValue() && declaration.hasValOrVar()) return false
                        // constructor parameters-fields of inline class are considered used because they are implicitly used in equals() (???)
                        if (containingClass.isInline() && declaration.hasValOrVar()) return false
                    }
                    if (isExpectedOrActual(containingClass)) return false
                }
            } else if (ownerDeclaration is KtCallableDeclaration) {
                if (ownerDeclaration.name == null) {
                    return false
                }
                if (ownerDeclaration.hasModifier(KtTokens.OPERATOR_KEYWORD)) {
                    // operator parameters are hardcoded to be used since they can't be removed at will, because operator convention would break
                    return false
                }
                if (isEffectivelyAbstractCallable(ownerDeclaration) || isExpectedOrActual(ownerDeclaration)) {
                    return false
                }

                if (containingClass != null && isExpectedOrActual(containingClass)) {
                    return false
                }
            }

            while (containingClass != null) {
                if (containingClass.hasModifier(KtTokens.EXTERNAL_KEYWORD)) {
                    return false
                }
                containingClass = containingClass.containingClassOrObject
            }
        }
        val owner: KtNamedDeclaration
        if (declaration is KtTypeParameter) {
            var parent = declaration.parent
            if (parent != null && parent !is KtTypeParameterListOwner) parent = parent.parent
            owner = parent as? KtTypeParameterListOwner ?: declaration
        } else {
            owner = declaration
        }
        return !owner.hasModifier(KtTokens.OVERRIDE_KEYWORD)
    }

    private fun isExpectedOrActual(owner: KtModifierListOwner): Boolean {
        val modifierList = owner.modifierList
        return modifierList != null && (
                modifierList.hasModifier(KtTokens.EXPECT_KEYWORD) || modifierList.hasModifier(KtTokens.ACTUAL_KEYWORD))
    }

    private fun isEffectivelyAbstractCallable(ownerDeclaration: KtCallableDeclaration): Boolean {
        val modifierList = ownerDeclaration.modifierList
        if (modifierList != null && (modifierList.hasModifier(KtTokens.ABSTRACT_KEYWORD)
                    || modifierList.hasModifier(KtTokens.EXPECT_KEYWORD)
                    || modifierList.hasModifier(KtTokens.OVERRIDE_KEYWORD)
                    || modifierList.hasModifier(KtTokens.OPEN_KEYWORD))
        ) { // maybe one of the overriders does use this parameter
            return true
        }
        return ownerDeclaration.containingClass()?.isInterface() == true
    }

    private fun KtNamedDeclaration.isScriptTopLevelPublicDeclaration(): Boolean
        = parent.parent is KtScript && !hasModifier(KtTokens.PRIVATE_KEYWORD)
            // Kotlin Notebook injections do check references
            && containingFile.virtualFile !is VirtualFileWindow

    context(_: KaSession)
    fun isHiddenFromResolution(declaration: KtNamedDeclaration): Boolean {
        val anno = declaration.findAnnotation(
            StandardClassIds.Annotations.Deprecated,
            useSiteTarget = null,
            withResolve = false,
        ) ?: return false
        val call = anno.resolveSuccessfulCall() ?: return false
        val levelArgument = call.valueArgumentMapping.entries.find { it.value.symbol.name == DEPRECATION_LEVEL_PARAMETER_NAME } ?: return false
        val levelArgumentSymbol = levelArgument.key.resolveSuccessfulExpressionSymbol() as? KaCallableSymbol ?: return false
        return levelArgumentSymbol.importableFqName == DEPRECATION_LEVEL_HIDDEN
    }

    fun isLocalDeclaration(declaration: KtNamedDeclaration): Boolean {
        if (declaration is KtProperty && declaration.isLocal) return true
        return declaration is KtParameter && !(declaration.parent.parent is KtPrimaryConstructor && declaration.hasValOrVar())
    }

    context(_: KaSession)
    fun getPsiToReportProblem(declaration: KtNamedDeclaration, isJavaEntryPointInspection: UnusedDeclarationInspectionBase): PsiElement? {
        val symbol = declaration.symbol
        if (declaration.languageVersionSettings.getFlag(
                AnalysisFlags.explicitApiMode
            ) != ExplicitApiMode.DISABLED && symbol.visibility.isPublicApiVisibility
        ) {
            return null
        }
        if (symbol is KaNamedFunctionSymbol && symbol.isOperator && declaration.name?.let { DataClassResolver.isComponentLike(it) } != true) {
            return null
        }

        val isCheapEnough = lazy(LazyThreadSafetyMode.NONE) {
            isCheapEnoughToSearchUsages(declaration)
        }
        if (isEntryPoint(declaration, isCheapEnough, isJavaEntryPointInspection)) return null
        if (declaration.isFinalizeMethod()) return null
        if (declaration is KtProperty && declaration.isSerializationImplicitlyUsedField()) return null
        if (declaration is KtNamedFunction && declaration.isSerializationImplicitlyUsedMethod()) return null
        // properties can be referred by `component1`/`component2`, which is too expensive to search, don't mark them as unused
        val declarationContainingClass = declaration.containingClass()
        if (declaration.isConstructorDeclaredProperty() &&
            declarationContainingClass?.mustHaveNonEmptyPrimaryConstructor() == true
        ) return null
        // experimental annotations
        if (symbol is KaClassSymbol && symbol.classKind == KaClassKind.ANNOTATION_CLASS) {
            val fqName = symbol.nameOrAnonymous.asString()
            val languageVersionSettings = declaration.languageVersionSettings
            if (fqName in languageVersionSettings.getFlag(AnalysisFlags.optIn)) return null
        }

        // Main checks: finding reference usages && text usages
        if (hasNonTrivialUsages(declaration, declarationContainingClass, isCheapEnough, symbol)) return null
        if (declaration is KtClassOrObject && classOrObjectHasTextUsages(declaration)) return null

        return declaration.nameIdentifier ?: (declaration as? KtConstructor<*>)?.getConstructorKeyword()
    }

    context(_: KaSession)
    private fun KtDeclaration.hasKotlinAdditionalAnnotation(): Boolean =
        this is KtNamedDeclaration && checkAnnotatedUsingPatterns(this, KOTLIN_ADDITIONAL_ANNOTATIONS)

    context(_: KaSession)
    private fun KtProperty.isSerializationImplicitlyUsedField(): Boolean {
        if (getNonStrictParentOfType<KtObjectDeclaration>() == null) {
            return false
        }

        val javaBackingField = (symbol as? KaPropertySymbol)?.backingFieldSymbol?.asPsiField() ?: return false
        return  SerializationUtils.isSerializationImplicitlyUsedField(javaBackingField)
    }

    context(_: KaSession)
    private fun KtNamedFunction.isSerializationImplicitlyUsedMethod(): Boolean =
        symbol.asPsiMethods().any { JavaHighlightUtil.isSerializationRelatedMethod(it, it.containingClass) }


    private fun isAnnotationParameter(parameter: KtParameter): Boolean {
        val constructor = parameter.ownerFunction as? KtConstructor<*> ?: return false
        return constructor.containingClassOrObject?.isAnnotation() ?: false
    }

    // variation of IDEA's AnnotationUtil.checkAnnotatedUsingPatterns()
    context(_: KaSession)
    fun checkAnnotatedUsingPatterns(declaration: KtNamedDeclaration, annotationPatterns: Collection<String>): Boolean {
        if (declaration.annotationEntries.isEmpty()) return false
        val annotationsPresent = declaration.annotationEntries.mapNotNull {
            val constructorSymbol = it.resolveSuccessfulSymbol() ?: return@mapNotNull null
            constructorSymbol.containingClassId?.asSingleFqName()?.asString()
        }
        if (annotationsPresent.isEmpty()) return false

        for (pattern in annotationPatterns) {
            val hasAnnotation = if (pattern.endsWith(".*")) {
                annotationsPresent.any { it.startsWith(pattern.dropLast(1)) }
            } else {
                pattern in annotationsPresent
            }
            if (hasAnnotation) return true
        }

        return false
    }

    context(_: KaSession)
    private fun checkDeclaration(declaration: KtNamedDeclaration, importedDeclaration: KtNamedDeclaration): Boolean =
        declaration !in importedDeclaration.parentsWithSelf && !hasNonTrivialUsages(
            importedDeclaration,
            declarationContainingClass = importedDeclaration.containingClass()
        )

    context(_: KaSession)
    private fun hasNonTrivialUsages(
        declaration: KtNamedDeclaration,
        declarationContainingClass: KtClass?,
        symbol: KaDeclarationSymbol? = null
    ): Boolean {
        val isCheapEnough = lazy(LazyThreadSafetyMode.NONE) { isCheapEnoughToSearchUsages(declaration) }
        return hasNonTrivialUsages(declaration, declarationContainingClass, isCheapEnough, symbol)
    }

    context(_: KaSession)
    private fun hasNonTrivialUsages(
        declaration: KtNamedDeclaration,
        declarationContainingClass: KtClass?,
        isCheapEnough: Lazy<PsiSearchHelper.SearchCostResult>,
        symbol: KaDeclarationSymbol? = null
    ): Boolean {
        val project = declaration.project
        val psiSearchHelper = PsiSearchHelper.getInstance(project)

        val useScope = psiSearchHelper.getUseScope(declaration)
        val restrictedScope = if (useScope is GlobalSearchScope) {
            val zeroOccurrences = when (isCheapEnough.value) {
                PsiSearchHelper.SearchCostResult.ZERO_OCCURRENCES -> true
                PsiSearchHelper.SearchCostResult.FEW_OCCURRENCES -> false
                PsiSearchHelper.SearchCostResult.TOO_MANY_OCCURRENCES -> return true // searching usages is too expensive; behave like it is used
            }

            if (zeroOccurrences && !declaration.hasActualModifier()) {
                if (declaration is KtObjectDeclaration && declaration.isCompanion()) {
                    // go on: the companion object can be used only in containing class
                } else {
                    return false
                }
            }
            if (declaration.hasActualModifier()) {
                KotlinSourceFilterScope.projectSourcesAndResources(project.projectScope(), project)
            } else {
                KotlinSourceFilterScope.projectSourcesAndResources(useScope, project)
            }
        } else useScope

        if (declaration is KtTypeParameter) {
            if (declarationContainingClass != null) {
                val isOpenClass = declarationContainingClass.isInterface()
                        || declarationContainingClass.hasModifier(KtTokens.ABSTRACT_KEYWORD)
                        || declarationContainingClass.hasModifier(KtTokens.SEALED_KEYWORD)
                        || declarationContainingClass.hasModifier(KtTokens.OPEN_KEYWORD)
                if (isOpenClass && hasOverrides(declarationContainingClass)) return true

                val containingClassSearchScope = GlobalSearchScope.projectScope(project)
                val isRequiredToCallFunction =
                    referenceExists(declarationContainingClass, containingClassSearchScope) { ref ->
                        val userType = ref.element.parent as? KtUserType ?: return@referenceExists false
                        val typeArguments = userType.typeArguments
                        if (typeArguments.isEmpty()) return@referenceExists false

                        val parameter = userType.getStrictParentOfType<KtParameter>() ?: return@referenceExists false
                        val callableDeclaration = parameter.getStrictParentOfType<KtCallableDeclaration>()?.let {
                            it as? KtNamedFunction ?: it.containingClass()
                        } ?: return@referenceExists false
                        val typeParameters = callableDeclaration.typeParameters.map { it.name }
                        if (typeParameters.isEmpty()) return@referenceExists false
                        if (typeArguments.none { it.text in typeParameters }) return@referenceExists false

                        referenceExists(callableDeclaration, containingClassSearchScope) {
                            val callElement = it.element.parent as? KtCallElement
                            callElement != null && callElement.typeArgumentList == null
                        }
                    }
                if (isRequiredToCallFunction) return true
            }
        }

        return (declaration is KtObjectDeclaration && declaration.isCompanion() &&
                declaration.body?.declarations?.isNotEmpty() == true) ||
                hasOverrides(declaration) ||
                hasReferences(project, declaration, declarationContainingClass, symbol, restrictedScope) ||
                hasFakeOverrides(declaration, restrictedScope) ||
                hasPlatformImplementations(declaration)
    }

    private val KtNamedDeclaration.isObjectOrEnum: Boolean get() = this is KtObjectDeclaration || this is KtClass && isEnum()

    context(_: KaSession)
    private fun checkReference(refElement: PsiElement, declaration: KtNamedDeclaration, originalDeclaration: KtNamedDeclaration?): Boolean {
        if (declaration.isAncestor(refElement)) return true // usages inside element's declaration are not counted

        if (refElement.parent is KtValueArgumentName) return true // usage of parameter in the form of named argument is not counted

        val import = refElement.getParentOfType<KtImportDirective>(false) ?: return false
        val aliasName = import.aliasName
        if (aliasName != null && aliasName != declaration.name) {
            return false
        }
        // check if we import member(s) from object / nested object / enum and search for their usages
        if (declaration !is KtClassOrObject && originalDeclaration !is KtClassOrObject) return true
        if (import.isAllUnder) {
            val importedFrom = import.importedReference?.getQualifiedElementSelector()?.mainReference?.resolve()
                    as? KtClassOrObject ?: return true
            return importedFrom.declarations.none {
                it is KtNamedDeclaration && hasNonTrivialUsages(it, declarationContainingClass = it.containingClass())
            }
        }
        val importedFqName = import.importedFqName
        val declarationFqName = declaration.fqName
        if (importedFqName == declarationFqName) return true
        if (declarationFqName != null && importedFqName?.startsWith(declarationFqName) == true) {
            // imported a member of declaration
            return false
        }
        val importedDeclaration =
            import.importedReference?.getQualifiedElementSelector()?.mainReference?.resolve() as? KtNamedDeclaration
                ?: return true

        if (declaration.isObjectOrEnum || importedDeclaration.containingClassOrObject is KtObjectDeclaration) {
            return checkDeclaration(declaration, importedDeclaration)
        }

        if (originalDeclaration?.isObjectOrEnum == true) {
            return checkDeclaration(originalDeclaration, importedDeclaration)
        }

        return true
    }

    context(_: KaSession)
    private fun hasReferences(
        project: Project,
        declaration: KtNamedDeclaration,
        declarationContainingClass: KtClass?,
        symbol: KaDeclarationSymbol?,
        useScope: SearchScope
    ): Boolean {
        val originalDeclaration = (symbol as? KaTypeAliasSymbol)?.expandedType?.expandedSymbol?.psi as? KtNamedDeclaration
        if (symbol !is KaNamedFunctionSymbol || !symbol.annotations.contains(JvmStandardClassIds.Annotations.JvmName)) {
            val symbolPointer = symbol?.createPointer()
            if (declaration is KtSecondaryConstructor &&
                declarationContainingClass != null &&
                // when too many occurrences of this class, consider it used
                (isCheapEnoughToSearchUsages(declarationContainingClass) == PsiSearchHelper.SearchCostResult.TOO_MANY_OCCURRENCES
                        || referenceExists(declarationContainingClass, useScope) {
                            val refElement = it.element
                            refElement is KtElement && analyze(refElement) {
                                refElement.getStrictParentOfType<KtTypeAlias>() != null // ignore unusedness of type aliased classes - they are too hard to trace
                                        || refElement.getStrictParentOfType<KtCallExpression>()
                                    ?.tryResolveCall()?.single?.function?.symbol == symbolPointer?.restoreSymbol()
                            }
                        })
            ) {
                return true
            }
            if (declaration is KtCallableDeclaration && declaration.canBeHandledByLightMethods(symbol)) {
                val lightMethods = (symbol as? KaCallableSymbol)?.getPsiMethods() ?: emptyList()
                if (lightMethods.isNotEmpty()) {
                    val lightMethodsUsed = lightMethods.any { method ->
                        isTooManyOccurrencesToCheck(method, declaration, project) || !MethodReferencesSearch.search(method)
                            .forEach(Processor {
                                val checkReference = checkReference(it.element, declaration, originalDeclaration)
                                checkReference
                            })
                    }
                    if (lightMethodsUsed) return true
                    if (!declaration.hasActualModifier()) return false
                }
            }

            if (declaration is KtEnumEntry) {
                val enumClass = declarationContainingClass?.takeIf { it.isEnum() }
                if (hasBuiltInEnumFunctionReference(enumClass, useScope)) return true
            }
        }

        val handler = (FindManager.getInstance(project) as FindManagerBase).findUsagesManager.getFindUsagesHandler(declaration, true)
        if (handler != null) {
            val options = handler.findUsagesOptions
            // effectively disable search for text occurrences for classes which are processed earlier but faster
            options.isSearchForTextOccurrences = false
            val result = handler.processElementUsages(declaration, Processor {
                val refElement = it.element
                refElement == null || checkReference(refElement, declaration, originalDeclaration)
            }, options)
            if (!result) {
                return true
            }
        }
        return checkPrivateDeclaration(declaration, symbol, originalDeclaration)
    }

    private fun isTooManyOccurrencesToCheck(
        method: PsiMethod,
        declaration: KtCallableDeclaration,
        project: Project
    ): Boolean {
        val searchScope = method.useScope
        val name = method.name
        return !declaration.name.equals(name) && searchScope is GlobalSearchScope &&
                PsiSearchHelper.getInstance(project).isCheapEnoughToSearch(name, searchScope, null) == PsiSearchHelper.SearchCostResult.TOO_MANY_OCCURRENCES
    }

    /**
     * Return true if [declaration] is a private nested class or object referenced by an import directive and the target symbol of
     * the import directive is used by other references.
     *
     * Note that we need this function to handle the case [declaration] is not directly referenced by any expressions other than an import
     * directive, but the import directive target is used. For example,
     *
     *   import C.CC.value
     *   class C {
     *     fun value() = value
     *     private object CC<caret> {
     *         const val value = 3
     *     }
     *   }
     *
     * In the above code, CC is not referenced by any expressions other than `import C.CC.value`,
     * but `C.CC.value` is used by `fun value() = value`, so we cannot delete `import C.CC.value`, and we have to keep CC.
     */
    context(_: KaSession)
    private fun checkPrivateDeclaration(
        declaration: KtNamedDeclaration,
        symbol: KaDeclarationSymbol?,
        originalDeclaration: KtNamedDeclaration?
    ): Boolean {
        if (symbol == null || !declaration.isPrivateNestedClassOrObject) return false

        val setOfImportedDeclarations = hashSetOf<KtSimpleNameExpression>()
        declaration.containingKtFile.importList?.acceptChildren(simpleNameExpressionRecursiveVisitor {
            setOfImportedDeclarations += it
        })

        return setOfImportedDeclarations
            .filter { symbol in it.resolveSuccessfulSymbols() }
            .any { !checkReference(it, declaration, originalDeclaration) }
    }

    // search for references to an element in the scope, satisfying predicate, lazily
    private fun referenceExists(psiElement: PsiElement, scope: SearchScope, predicate: (PsiReference) -> Boolean): Boolean {
        return !ReferencesSearch.search(KotlinReferencesSearchParameters(psiElement, scope))
            .forEach(Processor { !predicate.invoke(it) })
    }

    context(_: KaSession)
    private fun hasBuiltInEnumFunctionReference(enumClass: KtClass?, useScope: SearchScope): Boolean {
        if (enumClass == null) return false
        val isFoundEnumFunctionReferenceViaSearch = referenceExists(enumClass, useScope) {
            val ktElement = it.element as? KtElement ?: return@referenceExists false
            analyze(ktElement) {
                hasBuiltInEnumFunctionReference(it, enumClass)
            }
        }

        return isFoundEnumFunctionReferenceViaSearch || hasEnumFunctionReferenceInEnumClass(enumClass)
    }

    context(_: KaSession)
    private fun KtSimpleNameExpression.isReferenceToBuiltInEnumEntries(): Boolean =
        isEnumValuesSoftDeprecateEnabled() && this.getReferencedNameAsName() == StandardNames.ENUM_ENTRIES && isSynthesizedFunction()

    /**
     * Checks calls inside the enum class without receiver expression. Example: `values()`, `::values`
     */
    context(_: KaSession)
    private fun hasEnumFunctionReferenceInEnumClass(enumClass: KtClass): Boolean {
        val isFoundCallableReference = enumClass.anyDescendantOfType<KtCallableReferenceExpression> {
            it.receiverExpression == null && it.containingClass() == enumClass && it.isReferenceToBuiltInEnumFunction()
        }
        if (isFoundCallableReference) return true

        val isFoundSimpleNameExpression = enumClass.anyDescendantOfType<KtSimpleNameExpression> {
            it.parent !is KtCallableReferenceExpression && it.containingClass() == enumClass
                    && it.getQualifiedExpressionForSelector() == null && it.isReferenceToBuiltInEnumEntries()
        }
        if (isFoundSimpleNameExpression) return true

        return enumClass.anyDescendantOfType<KtCallExpression> {
            it.getQualifiedExpressionForSelector() == null && it.containingClass() == enumClass && it.isReferenceToBuiltInEnumFunction()
        }
    }

    /**
     * Checks calls in enum class with explicit receiver expression. Example: EnumClass.values(), EnumClass::values.
     * Also includes search by imports and kotlin.enumValues, kotlin.enumValueOf functions
     */
    context(_: KaSession)
    private fun hasBuiltInEnumFunctionReference(reference: PsiReference, enumClass: KtClass): Boolean {
        val parent = reference.element.parent
        if (parent is KtQualifiedExpression) {
            if (parent
                    .normalizeEnumQualifiedExpression(enumClass)
                    ?.canBeReferenceToBuiltInEnumFunction() == true
            ) return true

            if (parent
                    .normalizeEnumCallableReferenceExpression(enumClass)
                    ?.canBeReferenceToBuiltInEnumFunction() == true
            ) return true
        }
        if ((parent as? KtCallableReferenceExpression)?.canBeReferenceToBuiltInEnumFunction() == true) return true
        if (((parent as? KtTypeElement)?.parent as? KtTypeReference)?.isReferenceToBuiltInEnumFunction() == true) return true
        if ((parent as? PsiImportStaticReferenceElement)?.isReferenceToBuiltInEnumFunction() == true) return true
        if ((parent as? PsiReferenceExpression)?.isReferenceToBuiltInEnumFunction(enumClass) == true) return true
        if ((parent as? KtElement)?.normalizeImportDirective()?.isUsedStarImportOfEnumStaticFunctions() == true) return true
        return (parent as? PsiImportStaticStatement)?.isUsedStarImportOfEnumStaticFunctions() == true
    }

    private fun KtElement.normalizeImportDirective(): KtImportDirective? {
        if (this is KtImportDirective) return this
        return this.parent as? KtImportDirective
    }

    private fun KtQualifiedExpression.normalizeEnumQualifiedExpression(enumClass: KtClass): KtQualifiedExpression? {
        if (receiverExpression.text == enumClass.name) return this
        if (this.selectorExpression?.text == enumClass.name) return this.parent as? KtQualifiedExpression
        return null
    }

    private fun KtQualifiedExpression.normalizeEnumCallableReferenceExpression(enumClass: KtClass): KtCallableReferenceExpression? {
        if (this.selectorExpression?.text == enumClass.name) return this.parent as? KtCallableReferenceExpression
        return null
    }

    private fun PsiImportStaticStatement.isUsedStarImportOfEnumStaticFunctions(): Boolean {
        val importedEnumQualifiedName = importReference?.qualifiedName ?: return false
        if ((resolveTargetClass() as? KtLightClass)?.isEnum != true) return false

        fun PsiReference.isQualifiedNameInEnumStaticMethods(): Boolean {
            val referenceExpression = resolve() as? PsiMember ?: return false
            return referenceExpression.containingClass?.kotlinFqName == FqName(importedEnumQualifiedName)
                    && referenceExpression.name in ENUM_STATIC_METHOD_NAMES_WITH_ENTRIES_IN_JAVA.map { it.asString() }
        }

        return containingFile.anyDescendantOfType(PsiReferenceExpression::isQualifiedNameInEnumStaticMethods)
    }

    context(_: KaSession)
    private fun KtImportDirective.resolveReferenceToSymbol(): KaSymbol? = when (importedReference) {
        is KtReferenceExpression -> importedReference as KtReferenceExpression
        else -> importedReference?.getChildOfType<KtReferenceExpression>()
    }?.resolveSuccessfulSymbol()

    context(_: KaSession)
    private fun KtImportDirective.isUsedStarImportOfEnumStaticFunctions(): Boolean {
        if (importPath?.isAllUnder != true) return false
        val importedEnumFqName = this.importedFqName ?: return false
        val importedClass = resolveReferenceToSymbol() as? KaClassSymbol ?: return false
        if (importedClass.classKind != KaClassKind.ENUM_CLASS) return false

        val enumStaticMethods = ENUM_STATIC_METHOD_NAMES_WITH_ENTRIES.map { FqName("$importedEnumFqName.$it") }

        fun KtExpression.isNameInEnumStaticMethods(): Boolean {
            if (getQualifiedExpressionForSelector() != null) return false
            if (((this as? KtNameReferenceExpression)?.parent as? KtCallableReferenceExpression)?.receiverExpression != null) return false
            val symbol = (this as? KtResolvableCall)?.resolveSuccessfulCall()?.simple?.symbol
                ?: (this as? KtResolvable)?.resolveSuccessfulSymbol() as? KaCallableSymbol
                ?: return false
            return symbol.callableId?.asSingleFqName() in enumStaticMethods
        }

        return containingFile.anyDescendantOfType<KtExpression> {
            (it as? KtCallExpression)?.isNameInEnumStaticMethods() == true
                    || (it as? KtCallableReferenceExpression)?.callableReference?.isNameInEnumStaticMethods() == true
                    || (it as? KtReferenceExpression)?.isNameInEnumStaticMethods() == true
        }
    }

    /**
     * Check static java imports according to the following pattern: 'org.test.Enum.(values/valueOf)'
     */
    private fun PsiImportStaticReferenceElement.isReferenceToBuiltInEnumFunction(): Boolean {
        val importedEnumQualifiedName = classReference.qualifiedName
        val enumStaticMethods = ENUM_STATIC_METHOD_NAMES_WITH_ENTRIES_IN_JAVA.map { FqName("$importedEnumQualifiedName.$it") }
        return FqName(qualifiedName) in enumStaticMethods
    }

    private fun PsiReferenceExpression.isReferenceToBuiltInEnumFunction(enumClass: KtClass): Boolean {
        val reference = resolve() as? KtLightMethod ?: return false
        return reference.containingClass.name == enumClass.name && reference is SyntheticElement && reference.name in ENUM_STATIC_METHOD_NAMES_WITH_ENTRIES_IN_JAVA.map { it.asString() }
    }

    context(_: KaSession)
    private fun KtCallableDeclaration.canBeHandledByLightMethods(symbol: KaDeclarationSymbol?): Boolean {
        return when {
            symbol is KaConstructorSymbol -> {
                val classSymbol = symbol.containingDeclaration as? KaNamedClassSymbol ?: return false
                !classSymbol.isInline && classSymbol.visibility != KaSymbolVisibility.PRIVATE
            }
            hasModifier(KtTokens.INTERNAL_KEYWORD) -> false
            symbol !is KaNamedFunctionSymbol -> true
            else -> !symbol.hasInlineClassParameters()
        }
    }

    context(_: KaSession)
    private fun KaNamedFunctionSymbol.hasInlineClassParameters(): Boolean {
        val receiverParameterClassSymbol = receiverType?.expandedSymbol as? KaNamedClassSymbol
        return receiverParameterClassSymbol?.isInline == true || valueParameters.any {
            val namedClassOrObjectSymbol = it.returnType.expandedSymbol as? KaNamedClassSymbol ?: return@any false
            namedClassOrObjectSymbol.isInline
        }
    }

    private fun hasOverrides(declaration: KtNamedDeclaration): Boolean {
        // don't search for functional expressions to check if function is used
        val overrides = when (declaration) {
            is KtCallableDeclaration -> declaration.hasAnyOverridings()
            is KtClass -> declaration.hasAnyInheritors()
            else -> false
        }

        return overrides
    }

    private fun hasFakeOverrides(declaration: KtNamedDeclaration, useScope: SearchScope): Boolean {
        val ownerClass = declaration.containingClassOrObject as? KtClass ?: return false
        if (!ownerClass.isInheritable()) return false
        val callableName = analyze(declaration) {
            val symbol = declaration.symbol
            if (symbol !is KaCallableSymbol) return false
            val modality = symbol.modality
            if (modality == KaSymbolModality.ABSTRACT) return false
            symbol.callableId?.callableName
        } ?: return false

        return ownerClass.findAllInheritors(useScope).any { element: PsiElement ->
            analyze(declaration) {
                val callableSymbol = declaration.symbol as KaCallableSymbol
                when (element) {
                    is KtClassOrObject -> {
                        if (!element.canBeAnalysed()) return@any false

                        val overridingCallableSymbol = element.classSymbol
                            ?.memberScope
                            ?.callables(callableName)
                            ?.singleOrNull {
                                it.fakeOverrideOriginal == callableSymbol
                            }
                            ?: return@any false

                        overridingCallableSymbol != callableSymbol && overridingCallableSymbol.intersectionOverriddenSymbols.any { it != callableSymbol }
                    }

                    is PsiClass -> {
                        callableSymbol.getPsiMethods().any { lightMethod ->
                            val sameMethods = element.findMethodsBySignature(lightMethod, true)
                            sameMethods.all { it.containingClass != element } &&
                                    sameMethods.any { it.containingClass != lightMethod.containingClass }
                        }
                    }

                    else ->
                        false
                }
            }
        }
    }

    private fun hasPlatformImplementations(declaration: KtNamedDeclaration): Boolean {
        return declaration.hasExpectModifier()

        // TODO: K2 counterpart of `hasActualsFor` is missing. Update this function after implementing it.
    }

    private fun classOrObjectHasTextUsages(classOrObject: KtClassOrObject): Boolean {
        var hasTextUsages = false

        // Finding text usages
        if (classOrObject.useScope is GlobalSearchScope) {
            val findClassUsagesHandler = KotlinFindClassUsagesHandler(classOrObject, KotlinFindUsagesHandlerFactory(classOrObject.project))
            findClassUsagesHandler.processUsagesInText(
                classOrObject,
                { hasTextUsages = true; false },
                GlobalSearchScope.projectScope(classOrObject.project)
            )
        }

        return hasTextUsages
    }

    context(_: KaSession)
    fun createQuickFixes(declaration: KtNamedDeclaration): List<IntentionAction> {
        if (declaration is KtParameter) {
            if (declaration.isLoopParameter) {
                return when {
                    declaration.name == "_" -> {
                        emptyList()
                    }
                    declaration.languageVersionSettings.supportsFeature(LanguageFeature.UnnamedLocalVariables) -> {
                        listOf(RenameElementFix(declaration, "_"))
                    }
                    else -> {
                        emptyList()
                    }
                }
            }
            if (declaration.isCatchParameter) {
                return listOf(RenameElementFix(declaration, "_"))
            }
            val ownerFunction = declaration.ownerFunction
            if (ownerFunction is KtPropertyAccessor && ownerFunction.isSetter) {
                return emptyList()
            }
            if (ownerFunction is KtFunctionLiteral) {

                val lambda = ownerFunction.parent as? KtLambdaExpression
                val lambdaParent = lambda?.parent

                val action = if (ownerFunction.valueParameters.size != 1 ||
                    (lambdaParent as? KtQualifiedExpression)?.receiverExpression == lambda ||
                    lambdaParent is KtWhenEntry || lambdaParent is KtContainerNodeForControlStructureBody ||
                    lambdaParent is KtProperty && lambdaParent.typeReference == null
                ) {
                    RenameElementFix(declaration, "_")
                } else {
                    val fix = RemoveUnusedVariableFix(
                        element = declaration,
                        isSimpleCase = true,
                        couldBeAnExplicitlyIgnoredValue = false,
                        isNameBasedDestructuringEntry = false
                    )
                    val descriptor = InspectionManager.getInstance(ownerFunction.project)
                        .createProblemDescriptor(declaration, "", fix, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, true)
                    QuickFixWrapper.wrap(descriptor, fix)
                }
                return listOf(action)
            }
        }

        val fixes = mutableListOf<IntentionAction>()
        
        fixes += createSafeDeleteFix(declaration).asIntention()

        for (annotationEntry in declaration.annotationEntries) {
            val annotationClassId = annotationEntry.tryResolveCall()?.single?.constructor?.symbol?.containingClassId ?: continue
            val fqName = annotationClassId.asSingleFqName().asString()

            // checks taken from com.intellij.codeInspection.util.SpecialAnnotationsUtilBase.createAddToSpecialAnnotationFixes
            if (
                fqName.startsWith("kotlin.") || 
                fqName.startsWith("java.") || 
                fqName.startsWith("javax.") || 
                fqName.startsWith("org.jetbrains.annotations.")
            ) continue

            fixes += QuickFixFactory.getInstance().createAddToDependencyInjectionAnnotationsFix(declaration.project, fqName)
        }

        return fixes
    }

    context(_: KaSession)
    private fun isEntryPoint(
        declaration: KtNamedDeclaration,
        isCheapEnough: Lazy<PsiSearchHelper.SearchCostResult>,
        isJavaEntryPoint: UnusedDeclarationInspectionBase
    ): Boolean {
        if (declaration.hasKotlinAdditionalAnnotation()) return true
        val lightElement: PsiElement = when (declaration) {
            is KtEnumEntry -> declaration.symbol.asPsiField()
            is KtClass -> {
                if (declaration.declarations.any { it.hasKotlinAdditionalAnnotation() }) return true
                declaration.classSymbol?.asPsiClass()
            }
            is KtObjectDeclaration -> declaration.classSymbol?.asPsiClass()
            is KtNamedFunction -> {
                // Some of the main-function-cases are covered by 'javaInspection.isEntryPoint(lightElement)' call
                // but not all of them: light method for parameterless main still points to parameterless name
                // that is not an actual entry point from Java language point of view
                // TODO: If we would add options for this inspection, then this call should be conditional.
                if (KotlinMainFunctionDetector.getInstance().isMain(declaration)) return true
                declaration.symbol.asPsiMethods().firstOrNull()
            }
            is KtSecondaryConstructor -> declaration.symbol.asPsiMethods().firstOrNull()
            is KtParameter -> {
                val symbol = declaration.symbol as? KaValueParameterSymbol
                val ownerFunction = declaration.ownerFunction
                if (ownerFunction is KtNamedFunction) {
                    if (KotlinMainFunctionDetector.getInstance().isMain(ownerFunction)) {
                        // @JvmStatic main() must have parameters
                        return ownerFunction.findAnnotation(JvmStandardClassIds.Annotations.JvmStatic) != null
                    }

                    val psiParameters = symbol?.asPsiParameters()
                    if (psiParameters?.any { isJavaEntryPoint.isEntryPoint(it) } == true) {
                        return true
                    }
                }
                if (!declaration.hasValOrVar()) return false
                // we may handle only annotation parameters so far
                if (isAnnotationParameter(declaration)) {
                    val generatedProperty = symbol?.primaryConstructorProperty
                    val lightAnnotationMethods =
                        generatedProperty?.getPsiMethods().orEmpty()
                    for (javaParameterPsi in lightAnnotationMethods) {
                        if (isJavaEntryPoint.isEntryPoint(javaParameterPsi)) {
                            return true
                        }
                    }
                }
                // can't rely on a light element, check annotation ourselves
                val entryPointsManager = EntryPointsManager.getInstance(declaration.project) as EntryPointsManagerBase
                return checkAnnotatedUsingPatterns(
                    declaration,
                    entryPointsManager.additionalAnnotations + entryPointsManager.ADDITIONAL_ANNOTATIONS
                )
            }
            is KtProperty -> {
                val propertySymbol = declaration.symbol as? KaPropertySymbol
                val javaFieldPsi = propertySymbol?.backingFieldSymbol?.asPsiField()
                if (javaFieldPsi != null && isJavaEntryPoint.isEntryPoint(javaFieldPsi)) {
                    return true
                }

                // `@get:` or `@set:` behaves like an accessor method with annotation
                val getterOrSetterSiteTargetAnnotationPresent = declaration.annotationEntries.any {
                    val target = it.useSiteTarget?.getAnnotationUseSiteTarget()
                    target == AnnotationUseSiteTarget.PROPERTY_GETTER || target == AnnotationUseSiteTarget.PROPERTY_SETTER
                }
                if (getterOrSetterSiteTargetAnnotationPresent) {
                    val psiMethods = propertySymbol?.getPsiMethods().orEmpty()
                    if (psiMethods.any { isJavaEntryPoint.isEntryPoint(it) }) {
                        return true
                    }
                }

                // can't rely on a light element, check annotation ourselves
                val entryPointsManager = EntryPointsManager.getInstance(declaration.project) as EntryPointsManagerBase
                return checkAnnotatedUsingPatterns(
                    declaration,
                    entryPointsManager.additionalAnnotations + entryPointsManager.ADDITIONAL_ANNOTATIONS
                )
            }
            else -> return false
        } ?: return false

        if (isCheapEnough.value == PsiSearchHelper.SearchCostResult.TOO_MANY_OCCURRENCES) return false

        return isJavaEntryPoint.isEntryPoint(lightElement)
    }
}

private val KaSymbolVisibility.isPublicApiVisibility: Boolean
    get() = when (this) {
        KaSymbolVisibility.PUBLIC, KaSymbolVisibility.PROTECTED, KaSymbolVisibility.PACKAGE_PROTECTED -> true
        else -> false
    }

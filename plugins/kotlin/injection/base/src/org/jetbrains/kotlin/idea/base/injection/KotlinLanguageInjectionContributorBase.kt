// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.injection

import com.intellij.codeInsight.AnnotationUtil
import com.intellij.lang.injection.general.LanguageInjectionContributor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtilRt
import com.intellij.patterns.PatternCondition
import com.intellij.patterns.PatternConditionPlus
import com.intellij.patterns.PsiClassNamePatternCondition
import com.intellij.patterns.PsiNamePatternCondition
import com.intellij.patterns.ValuePatternCondition
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiReference
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.containers.ContainerUtil
import org.intellij.plugins.intelliLang.Configuration
import org.intellij.plugins.intelliLang.inject.LanguageInjectionSupport
import org.intellij.plugins.intelliLang.inject.TemporaryPlacesRegistry
import org.intellij.plugins.intelliLang.inject.config.BaseInjection
import org.intellij.plugins.intelliLang.inject.config.Injection
import org.intellij.plugins.intelliLang.inject.config.InjectionPlace
import org.intellij.plugins.intelliLang.inject.java.InjectionCache
import org.intellij.plugins.intelliLang.inject.java.JavaLanguageInjectionSupport
import org.intellij.plugins.intelliLang.util.AnnotationUtilEx
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.asJava.LightClassUtil
import org.jetbrains.kotlin.asJava.toPsiParameters
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.idea.base.projectStructure.RootKindFilter
import org.jetbrains.kotlin.idea.base.projectStructure.matches
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.caches.ProbablyInjectedCallableNames
import org.jetbrains.kotlin.idea.core.util.runInReadActionWithWriteActionPriority
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtSingleValueToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtConstructorCalleeExpression
import org.jetbrains.kotlin.psi.KtContainerNode
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.UserDataProperty
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.resolve.calls.util.getCalleeExpressionIfAny
import org.jetbrains.kotlin.types.expressions.OperatorConventions
import org.jetbrains.kotlin.util.match
import com.intellij.lang.injection.general.Injection as GeneralInjection

@ApiStatus.Internal
abstract class KotlinLanguageInjectionContributorBase : LanguageInjectionContributor {
    // Abstract variables and functions are front-end dependent (K1 or K2).
    abstract val kotlinSupport: KotlinLanguageInjectionSupportBase?

    abstract fun KtCallExpression.trimIndentHandler(): IndentHandler?

    abstract fun resolveReference(reference: PsiReference): PsiElement?

    abstract fun injectionInfoByAnnotation(callableDeclaration: KtCallableDeclaration): InjectionInfo?

    abstract fun injectionInfoByParameterAnnotation(functionReference: KtReference, argumentName: Name?, argumentIndex: Int): InjectionInfo?

    abstract fun injectionInfoByExtensionReceiverParameter(callableDeclaration: KtCallableDeclaration): InjectionInfo?

    private val absentKotlinInjection: BaseInjection = BaseInjection("ABSENT_KOTLIN_BASE_INJECTION")

    private data class KotlinCachedInjection(val modificationCount: Long, val baseInjection: BaseInjection)

    private var KtElement.cachedInjectionWithModification: KotlinCachedInjection? by UserDataProperty(
        Key.create("CACHED_INJECTION_WITH_MODIFICATION")
    )

    private fun getBaseInjection(ktHost: KtElement, support: LanguageInjectionSupport): Injection {
        val containingFile = ktHost.containingFile
        if (!RootKindFilter.projectAndLibrarySources.matches(containingFile.originalFile)) return absentKotlinInjection

        val needImmediateAnswer = with(ApplicationManager.getApplication()) { isDispatchThread }
        val kotlinCachedInjection = ktHost.cachedInjectionWithModification

        if (needImmediateAnswer) {
            // Can't afford long counting or typing will be laggy. Force cache reuse even if it's outdated.
            kotlinCachedInjection?.baseInjection?.let { return it }
        }

        val project = ktHost.project
        val modificationCount = PsiManager.getInstance(project).modificationTracker.modificationCount

        return when {
            kotlinCachedInjection != null && (modificationCount == kotlinCachedInjection.modificationCount) ->
                // Cache is up-to-date
                kotlinCachedInjection.baseInjection
            else -> {
                val configuration = Configuration.getProjectInstance(project)

                fun computeAndCache(): BaseInjection {
                    val computedInjection = computeBaseInjection(ktHost, containingFile, configuration, support) ?: absentKotlinInjection
                    ktHost.cachedInjectionWithModification = KotlinCachedInjection(modificationCount, computedInjection)
                    return computedInjection
                }

                if (ApplicationManager.getApplication().run { !isDispatchThread && isReadAccessAllowed }
                    && ProgressManager.getInstance().progressIndicator == null) {
                    // The action cannot be canceled by caller and by internal checkCanceled() calls.
                    // Force creating new indicator that is canceled on write action start, otherwise there might be lags in typing.
                    runInReadActionWithWriteActionPriority(::computeAndCache) ?: kotlinCachedInjection?.baseInjection
                    ?: absentKotlinInjection
                } else {
                    computeAndCache()
                }
            }
        }
    }

    override fun getInjection(context: PsiElement): GeneralInjection? {
        if (context !is KtElement) return null
        if (!isSupportedElement(context)) return null
        val support = kotlinSupport ?: return null
        @OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)
        return allowAnalysisOnEdt {
            allowAnalysisFromWriteAction {
                getBaseInjection(context, support).takeIf { it != absentKotlinInjection }
            }
        }
    }

    private fun computeBaseInjection(
        ktHost: KtElement,
        containingFile: PsiFile,
        configuration: Configuration,
        support: LanguageInjectionSupport
    ): BaseInjection? {
        val host = when(ktHost) {
            is KtStringTemplateEntry -> ktHost.parent as? KtElement
            else -> ktHost
        } ?: return null

        val languageInjectionHost = when (host) {
            is PsiLanguageInjectionHost -> host
            is KtBinaryExpression -> flattenBinaryExpression(host).firstNotNullOfOrNull { it as? PsiLanguageInjectionHost }
            else -> null
        } ?: return null

        val unwrapped = unwrapTrims(host) // put before TempInjections for side effects, because TempInjection could also be trim-indented

        val tempInjectedLanguage = TemporaryPlacesRegistry.getInstance(host.project).getLanguageFor(languageInjectionHost, containingFile)
        if (tempInjectedLanguage != null) {
            return BaseInjection(support.id).apply {
                injectedLanguageId = tempInjectedLanguage.id
                prefix = tempInjectedLanguage.prefix
                suffix = tempInjectedLanguage.suffix
            }
        }
        return findInjectionInfo(unwrapped, containingFile, configuration)?.toBaseInjection(support)
    }

    private fun unwrapTrims(ktHost: KtElement): KtElement {
        if (!Registry.`is`("kotlin.injection.handle.trimindent", true)) return ktHost
        val dotQualifiedExpression = PsiTreeUtil.skipParentsOfType(ktHost, KtParenthesizedExpression::class.java)
            as? KtDotQualifiedExpression ?: return ktHost
        val callExpression = dotQualifiedExpression.selectorExpression as? KtCallExpression ?: return ktHost
        val indentHandler = callExpression.trimIndentHandler() ?: return ktHost
        ktHost.indentHandler = indentHandler
        return dotQualifiedExpression
    }

    private fun findInjectionInfo(place: KtElement, containingFile: PsiFile, configuration: Configuration, originalHost: Boolean = true): InjectionInfo? {
        if (isAnalyzeOff(configuration)) return null

        return injectWithExplicitCodeInstruction(place)
            ?: injectWithCall(place, configuration)
            ?: injectReturnValue(place)
            ?: injectInAnnotationCall(place, configuration)
            ?: injectWithReceiver(place, configuration)
            ?: injectWithVariableUsage(place, containingFile, configuration, originalHost)
            ?: injectWithMutation(place, configuration)
            ?: injectWithInfixCallOrOperator(place, configuration)
    }

    private val stringMutationOperators: List<KtSingleValueToken> = listOf(KtTokens.EQ, KtTokens.PLUSEQ)

    private fun injectWithMutation(host: KtElement, configuration: Configuration): InjectionInfo? {
        val parent = (host.parent as? KtBinaryExpression)?.takeIf { it.operationTokenOrNull in stringMutationOperators } ?: return null
        if (parent.right != host) return null

        if (isAnalyzeOff(configuration)) return null

        val property = when (val left = parent.left) {
            is KtQualifiedExpression -> left.selectorExpression
            else -> left
        } ?: return null

        val support = kotlinSupport ?: return null
        for (reference in property.references) {
            ProgressManager.checkCanceled()
            val resolvedTo = reference.resolve()
            if (resolvedTo is KtProperty) {
                val annotation = with(support) { resolvedTo.findAnnotation(FqName(AnnotationUtil.LANGUAGE)) ?: return null }
                return kotlinSupport?.toInjectionInfo(annotation)
            }
        }

        return null
    }

    private fun injectReturnValue(place: KtElement): InjectionInfo? {
        val parent = place.parent

        tailrec fun findReturnExpression(expression: PsiElement?): KtReturnExpression? = when (expression) {
            is KtReturnExpression -> expression
            is KtBinaryExpression -> findReturnExpression(expression.takeIf { it.operationTokenOrNull == KtTokens.ELVIS }?.parent)
            is KtContainerNodeForControlStructureBody, is KtIfExpression -> findReturnExpression(expression.parent)
            else -> null
        }

        val returnExp = findReturnExpression(parent) ?: return null

        if (returnExp.labeledExpression != null) return null

        val callableDeclaration = PsiTreeUtil.getParentOfType(returnExp, KtDeclaration::class.java) as? KtCallableDeclaration ?: return null
        if (callableDeclaration.annotationEntries.isEmpty()) return null

        return injectionInfoByAnnotation(callableDeclaration)
    }

    private fun injectWithExplicitCodeInstruction(host: KtElement): InjectionInfo? {
        val support = kotlinSupport ?: return null
        return InjectionInfo.fromBaseInjection(support.findCommentInjection(host)) ?: support.findAnnotationInjectionLanguageId(host)
    }

    private fun injectWithReceiver(host: KtElement, configuration: Configuration): InjectionInfo? {
        val qualifiedExpression = host.parent as? KtDotQualifiedExpression ?: return null
        if (qualifiedExpression.receiverExpression != host) return null

        val callee = qualifiedExpression.getCalleeExpressionIfAny() ?: return null

        for (reference in callee.references) {
            ProgressManager.checkCanceled()

            if (reference !is KtReference) continue

            val resolvedTo = reference.resolve() as? KtCallableDeclaration ?: continue
            val injectionInfo = resolvedTo.receiverTypeReference?.findInjection(configuration)
                ?: injectionInfoByExtensionReceiverParameter(resolvedTo)
            injectionInfo?.let { return it }
        }

        return null
    }

    private fun injectWithVariableUsage(host: KtElement, containingFile: PsiFile, configuration: Configuration, originalHost: Boolean): InjectionInfo? {
        // Given place is not original host of the injection so we stop to prevent stepping through indirect references
        if (!originalHost) return null

        val ktProperty = host.parent as? KtProperty ?: return null
        if (ktProperty.initializer != host) return null

        if (isAnalyzeOff(configuration)) return null

        val searchScope = LocalSearchScope(arrayOf(containingFile), "", true)
        val targetProperty = getTargetProperty(ktProperty, containingFile)
        return ReferencesSearch.search(targetProperty, searchScope).mapNotNull { psiReference ->
            val element = psiReference.element as? KtElement ?: return@mapNotNull null
            findInjectionInfo(element, containingFile, configuration, false)
        }.firstOrNull()
    }

    /**
     * Returns the property referred to in an injection context.
     * For K2, it can be an original property, or property from the file copy, depending on the dangling file's resolution mode.
     *
     * @see [org.jetbrains.kotlin.analysis.api.projectStructure.KaDanglingFileResolutionMode]
     */
    protected open fun getTargetProperty(ktProperty: KtProperty, containingFile: PsiFile): KtProperty = ktProperty

    private tailrec fun injectWithCall(host: KtElement, configuration: Configuration): InjectionInfo? {
        val deparenthesized = (host.deparenthesized() as? KtParenthesizedExpression)?.parent as? KtElement ?: host
        val argument = getArgument(deparenthesized) ?: return null
        val callExpression = PsiTreeUtil.getParentOfType(argument, KtCallElement::class.java) ?: return null

        if (getCallableShortName(callExpression) == "arrayOf") {
            return injectWithCall(callExpression, configuration)
        }

        if (isAnalyzeOff(configuration)) return null

        val project = host.project

        val callee = getNameReference(callExpression.calleeExpression) ?: return null

        if (!project.isProbablyInjected(callee)) {
            return null
        }

        for (reference in callee.references) {
            ProgressManager.checkCanceled()
            val resolveReference = resolveReference(reference)
            when (val resolvedTo = resolveReference) {
                is PsiClass -> {
                    val constructors = resolvedTo.constructors
                    for (constructor in constructors) {
                        injectionForJavaMethod(argument, constructor, configuration)
                            ?.let { return it }
                    }
                }

                is PsiMethod ->
                    injectionForJavaMethod(argument, resolvedTo, configuration)
                        ?.let { return it }

                is KtFunction ->
                    injectionForKotlinCall(argument, resolvedTo, reference, configuration)
                        ?.let { return it }
            }
        }

        return null
    }

    private fun injectWithInfixCallOrOperator(host: KtElement, configuration: Configuration): InjectionInfo? {
        // infix calls and operators are similar from the syntax point of view
        val deparenthesized = host.deparenthesized()
        val project = host.project
        val arrayAccessExpression = (deparenthesized.parent as? KtContainerNode)?.parent as? KtArrayAccessExpression
        val fixedHost = arrayAccessExpression ?: deparenthesized
        val binaryExpression = fixedHost.parent as? KtBinaryExpression
        val isArrayAssignment = binaryExpression != null && binaryExpression.left == arrayAccessExpression &&
                binaryExpression.operationTokenOrNull in KtTokens.ALL_ASSIGNMENTS
        if (arrayAccessExpression != null && !isArrayAssignment) {
            return injectWithArrayReadAccess(deparenthesized, project, arrayAccessExpression, configuration)
        }
        if (binaryExpression == null) return null
        val left = binaryExpression.left
        val right = binaryExpression.right
        if (fixedHost != left && fixedHost != right || binaryExpression.isStandardConcatenationExpression()) return null
        val operationExpression = binaryExpression.operationReference


        if (!project.isProbablyInjected(operationExpression)) {
            return null
        }
        // all kotlin operators have two parameters, so they could be expressed as `left` `operator` `right`
        // exceptions are get and set operators, those use syntax of array access:
        // e.g. `a[key1, key2...]` for getter, and `a[key, key2...] = value` for setter
        val isArrayAccessExpression = left is KtArrayAccessExpression

        for (reference in operationExpression.references) {
            ProgressManager.checkCanceled()

            val ktFunction = resolveReference(reference) as? KtFunction ?: continue
            when (fixedHost) {
              right -> {
                  val injectionForKotlinInfixCallParameter = injectionForKotlinInfixCallParameter(
                      ktFunction,
                      reference,
                      ktFunction.valueParameters.size - 1,
                      configuration
                  )
                  injectionForKotlinInfixCallParameter?.let { return it }
              }
              left -> {
                  if (isArrayAccessExpression) {
                      val injectionForKotlinInfixCallParameter = injectionForKotlinInfixCallParameter(
                          ktFunction,
                          reference,
                          left.indexExpressions.indexOf(deparenthesized),
                          configuration
                      )
                      injectionForKotlinInfixCallParameter?.let { return it }
                  } else {
                      val injectionInfo = ktFunction.receiverTypeReference?.findInjection(configuration)
                          ?: injectionInfoByExtensionReceiverParameter(ktFunction)
                      injectionInfo?.let { return it }
                  }
              }
            }
        }

        return null
    }

    private fun KtElement.deparenthesized(): KtElement {
        var element = this
        while (element.parent is KtParenthesizedExpression) {
            element = element.parent as? KtElement ?: break
        }

        return element
    }

    private fun injectWithArrayReadAccess(
        host: KtElement,
        project: Project,
        arrayAccessExpression: KtArrayAccessExpression,
        configuration: Configuration
    ): InjectionInfo? {
        if (!project.isProbablyInjected("get")) {
            return null
        }
        // get operator
        for (reference in arrayAccessExpression.references) {
            ProgressManager.checkCanceled()

            val ktFunction = resolveReference(reference) as? KtFunction ?: continue
            injectionForKotlinInfixCallParameter(
                ktFunction,
                reference,
                arrayAccessExpression.indexExpressions.indexOf(host),
                configuration
            )?.let { return it }
        }
        return null
    }

    private fun getNameReference(callee: KtExpression?): KtSimpleNameExpression? {
        if (callee is KtConstructorCalleeExpression)
            return callee.constructorReferenceExpression
        return callee as? KtSimpleNameExpression
    }

    private fun getArgument(host: KtElement): KtValueArgument? =
        PsiTreeUtil.getParentOfType(
            /* element = */ host,
            /* aClass = */ KtValueArgument::class.java,
            /* strict = */ false,
            /* ...stopAt = */ KtBlockExpression::class.java, KtArrayAccessExpression::class.java
        )

    private tailrec fun injectInAnnotationCall(host: KtElement, configuration: Configuration): InjectionInfo? {
        val argument = getArgument(host) ?: return null
        val annotationEntry = argument.parents.match(KtValueArgumentList::class, last = KtCallElement::class) ?: return null

        val callableShortName = getCallableShortName(annotationEntry) ?: return null
        if (callableShortName == "arrayOf") return injectInAnnotationCall(annotationEntry, configuration)

        val project = host.project
        val argumentName = argument.getArgumentName()?.asName?.identifier ?: "value"
        if (!project.isProbablyInjected(callableShortName) && !project.isProbablyInjected(argumentName)) return null

        val calleeExpression = annotationEntry.calleeExpression ?: return null
        val callee = getNameReference(calleeExpression)?.mainReference?.let { reference ->
            resolveReference(reference)
        }
        when (callee) {
            is PsiClass -> {
                val method = callee.findMethodsByName(argumentName, false).singleOrNull() ?: return null
                return injectionForJavaElement(method, configuration)
            }
            else -> return null
        }

    }

    private fun injectionForJavaMethod(argument: KtValueArgument, javaMethod: PsiMethod, configuration: Configuration): InjectionInfo? {
        val argumentIndex = (argument.parent as KtValueArgumentList).arguments.indexOf(argument)
        val psiParameter = javaMethod.parameterList.parameters.getOrNull(argumentIndex) ?: return null

        return injectionForJavaElement(psiParameter, configuration)
    }

    private fun injectionForJavaElement(element: PsiModifierListOwner, configuration: Configuration): InjectionInfo? {
        findInjection(
            element,
            configuration.getInjections(JavaLanguageInjectionSupport.JAVA_SUPPORT_ID)
        )?.let { return it }

        val annotations = AnnotationUtilEx.getAnnotationFrom(
            element,
            configuration.advancedConfiguration.languageAnnotationPair,
            true
        )

        return annotations.takeIf { it.isNotEmpty() }?.let {
            processAnnotationInjectionInner(annotations)
        }
    }

    private fun injectionForKotlinCall(
        argument: KtValueArgument,
        ktFunction: KtFunction,
        reference: PsiReference,
        configuration: Configuration
    ): InjectionInfo? {
        val argumentName = argument.getArgumentName()?.asName
        val argumentListIndex = (argument.parent as KtValueArgumentList).arguments.indexOf(argument)
        val valueParameters = ktFunction.valueParameters
        val argumentIndex = if (argumentName != null) {
            null
        } else {
            // Skip vararg check if name is present
            (argumentListIndex downTo 0).firstNotNullOfOrNull { index ->
                valueParameters.getOrNull(index)?.takeIf { it.isVarArg }?.let { index }
            }
        } ?: argumentListIndex

        // Prefer using argument name if present
         val ktParameter = if (argumentName != null) {
            valueParameters.firstOrNull { it.nameAsName == argumentName }
        } else {
            valueParameters.getOrNull(argumentIndex)
        } ?: return null
        return injectionForKotlinCall(ktParameter, reference, argumentName, argumentIndex, configuration)
    }

    private fun injectionForKotlinInfixCallParameter(ktFunction: KtFunction, reference: PsiReference, argumentIndex: Int, configuration: Configuration): InjectionInfo? {
        val ktParameter = ktFunction.valueParameters.getOrNull(argumentIndex) ?: return null
        return injectionForKotlinCall(ktParameter, reference, null, argumentIndex, configuration)
    }

    private fun injectionForKotlinCall(
        ktParameter: KtParameter,
        reference: PsiReference,
        argumentName: Name?,
        argumentIndex: Int,
        configuration: Configuration
    ): InjectionInfo? {
        ktParameter.findInjection(configuration)?.let { return it }
        val javaInjections = configuration.getInjections(JavaLanguageInjectionSupport.JAVA_SUPPORT_ID)
        if (javaInjections.isNotEmpty()) {
            val annotationMethod = LightClassUtil.getLightClassMethod(ktParameter)
            val javaElements = if ((ktParameter.ownerDeclaration as? KtPrimaryConstructor)?.getContainingClassOrObject()?.isAnnotation() == true) {
                listOfNotNull(annotationMethod)
            } else {
                ktParameter.toPsiParameters()
            }
            javaElements.firstNotNullOfOrNull { findInjection(it, javaInjections) }?.let { return it }
        }

        // Found psi element after resolve can be obtained from compiled declaration but annotations parameters are lost there.
        // Search for original descriptor for K1 or symbol for K2 from reference.
        val ktReference = reference as? KtReference ?: return null
        return injectionInfoByParameterAnnotation(ktReference, argumentName, argumentIndex)
    }

    private fun findInjection(element: PsiElement?, injections: List<BaseInjection>): InjectionInfo? {
        for (injection in injections) {
            if (injection.acceptsPsiElement(element)) {
                return InjectionInfo(injection.injectedLanguageId, injection.prefix, injection.suffix)
            }
        }

        return null
    }

    private fun KtElement.findInjection(configuration: Configuration): InjectionInfo? =
        findInjection(
            this, configuration.getInjections(KOTLIN_SUPPORT_ID)
        )?.let { return it }

    private fun isAnalyzeOff(configuration: Configuration): Boolean {
        return configuration.advancedConfiguration.dfaOption == Configuration.DfaOption.OFF
    }

    private fun processAnnotationInjectionInner(annotations: Array<PsiAnnotation>): InjectionInfo {
        val id = AnnotationUtilEx.calcAnnotationValue(annotations, "value")
        val prefix = AnnotationUtilEx.calcAnnotationValue(annotations, "prefix")
        val suffix = AnnotationUtilEx.calcAnnotationValue(annotations, "suffix")

        return InjectionInfo(id, prefix, suffix)
    }

    private fun calculateInjectableTargetCallableNames(project: Project): CachedValueProvider.Result<Set<String>> {
        return with(Configuration.getProjectInstance(project)) {
            val result: MutableSet<String> = mutableSetOf()
            val methodNames: MutableSet<String> = mutableSetOf()
            for (injection in getInjections(JavaLanguageInjectionSupport.JAVA_SUPPORT_ID)) {
                for (injectionPlace in injection.injectionPlaces) {
                    appendJavaPlaceTargetCallableNames(injectionPlace, result, methodNames)
                    appendKotlinPlaceTargetClassShortNames(injectionPlace, result)
                }
            }
            for (injection in getInjections(KOTLIN_SUPPORT_ID)) {
                for (injectionPlace in injection.injectionPlaces) {
                    appendJavaPlaceTargetCallableNames(injectionPlace, result, methodNames)
                    appendKotlinPlaceTargetClassShortNames(injectionPlace, result)
                }
            }
            CachedValueProvider.Result.create(result + methodNames, this)
        }
    }

    private fun getInjectableTargetCallableNames(project: Project): Set<String> =
        CachedValuesManager.getManager(project).getCachedValue(project) {
            calculateInjectableTargetCallableNames(project)
        }

    private fun fastCheckInjectionsExists(
        callableName: String, project: Project
    ): Boolean = callableName in getInjectableTargetCallableNames(project)

    private fun getCallableShortName(annotationEntry: KtCallElement): String? {
        val referencedName = getNameReference(annotationEntry.calleeExpression)?.getReferencedName() ?: return null
        return KotlinPsiHeuristics.unwrapImportAlias(annotationEntry.containingKtFile, referencedName).singleOrNull() ?: referencedName
    }

    private fun Project.isProbablyInjected(expression: KtSimpleNameExpression): Boolean =
        isProbablyInjected(expression.getReferencedName())

    private fun Project.isProbablyInjected(operationExpression: KtOperationReferenceExpression): Boolean {
        return operationExpression.operationSignTokenType?.let { tokenType ->
            val operationSymbol =
                OperatorConventions.getNameForOperationSymbol(tokenType)
                    ?.takeUnless { it.isSpecial }?.identifier
                    ?: return true
            isProbablyInjected(operationSymbol)
        } ?: true
    }

    private fun Project.isProbablyInjected(callableName: String): Boolean {
        if (!Registry.`is`("kotlin.highlighting.injection.use.probably.injected.callable.names", false)) {
            return true
        }
        if (fastCheckInjectionsExists(callableName,this)) return true
        val probablyInjectedInKotlinCallableName =
            ProbablyInjectedCallableNames.getInstance(this).isProbablyInjectedCallableName(callableName)
        if (probablyInjectedInKotlinCallableName) return true
        val annoIndex = InjectionCache.getInstance(this).annoIndex
        return callableName in annoIndex
    }

    private fun appendJavaPlaceTargetCallableNames(place: InjectionPlace, classNames: MutableCollection<String>, methodNames: MutableCollection<String>) {
        if (!place.isEnabled) return

        // intentionally imperative way is used to avoid intermediate objects on filter/flatMap etc to reduce GC pressure
        val patternConditions = place.elementPattern.condition.conditions
        for (condition in patternConditions) {
            val conditionPlus = condition as? PatternConditionPlus<*, *> ?: continue
            val methodName = condition.debugMethodName
            when(methodName) {
                "ofMethod" -> {
                    for (patternCondition in conditionPlus.valuePattern.condition.conditions) {
                        val namePatternCondition = patternCondition as? PsiNamePatternCondition<*> ?: continue
                        for (item in namePatternCondition.valuePattern.condition.conditions) {
                            val condition = item as? ValuePatternCondition<*> ?: continue
                            condition.values.forEach {
                                ContainerUtil.addIfNotNull(methodNames, it as? String)
                            }
                        }
                    }
                }
                "definedInClass" -> {
                    val psiClassNamePatternCondition =
                        conditionPlus.valuePattern.condition.conditions.firstNotNullOfOrNull { it as? PsiClassNamePatternCondition } ?: return
                    val valuePatternCondition =
                        psiClassNamePatternCondition.namePattern.condition.conditions.filterIsInstance<ValuePatternCondition<String>>().firstOrNull()
                            ?: return
                    valuePatternCondition.values.forEach { classNames.add(StringUtilRt.getShortName(it)) }
                }
            }
        }
    }

    private fun appendKotlinPlaceTargetClassShortNames(place: InjectionPlace, classNames: MutableCollection<String>) {
        fun collect(condition: PatternCondition<*>) {
            when (condition) {
                is PatternConditionPlus<*, *> -> condition.valuePattern.condition.conditions.forEach { collect(it) }
                is KotlinFunctionPatternBase.DefinedInClassCondition -> classNames.add(StringUtilRt.getShortName(condition.fqName))
            }
        }
        place.elementPattern.condition.conditions.forEach { collect(it) }
    }

}

internal fun isSupportedElement(context: KtElement): Boolean {
    val isValidHost = context is KtStringTemplateExpression && context.isValidHost
    val isPlus = context is KtBinaryExpression && context.operationTokenOrNull == KtTokens.PLUS
    val isInBinaryExpression = context.parent?.parent is KtBinaryExpression
    if (!isValidHost && !isPlus && !isInBinaryExpression) return false
    if (context.parent?.isStandardConcatenationExpression() != false) return false // we will handle the top concatenation only, will not handle KtFile-s
    if (isValidHost) return true
    if (context.isStandardConcatenationExpression()) return true
    return isInBinaryExpression
}

internal var KtElement.indentHandler: IndentHandler? by UserDataProperty(
    Key.create("KOTLIN_INDENT_HANDLER")
)

private fun flattenBinaryExpression(root: KtBinaryExpression): Sequence<KtExpression> = sequence {
    root.left?.let { lOperand ->
        if (lOperand.isStandardConcatenationExpression())
            yieldAll(flattenBinaryExpression(lOperand as KtBinaryExpression))
        else
            yield(lOperand)
    }
    root.right?.let { yield(it) }
}

private fun KtExpression?.isSimpleConcatenationSubexpression(): Boolean =
    // "foo"
    this is KtStringTemplateExpression ||
    // 42
            this is KtConstantExpression ||
            // ("foo" + "bar")
            (this as? KtBinaryExpression)?.isSimpleStandardConcatenationExpression() == true

private fun KtBinaryExpression.isSimpleStandardConcatenationExpression(): Boolean =
    this.operationTokenOrNull == KtTokens.PLUS &&
            left.isSimpleConcatenationSubexpression() && right.isSimpleConcatenationSubexpression()

@OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)
private fun PsiElement.isStandardConcatenationExpression(): Boolean {
    if (this !is KtBinaryExpression || this.operationTokenOrNull != KtTokens.PLUS) return false
    if (isSimpleStandardConcatenationExpression()) return true

    val referenceExpression = this.operationReference
    val packageFqName = allowAnalysisOnEdt {
        allowAnalysisFromWriteAction {
            analyze(referenceExpression) {
                val singleFunctionCallOrNull = referenceExpression.tryResolveCall()?.single?.function
                singleFunctionCallOrNull?.symbol?.callableId?.packageName
            }
        }
    } ?: return true
    val packageName = packageFqName.asString()
    val kotlinPackage = StandardNames.BUILT_INS_PACKAGE_NAME.asString()
    return packageName == kotlinPackage || packageName.startsWith(kotlinPackage)
}

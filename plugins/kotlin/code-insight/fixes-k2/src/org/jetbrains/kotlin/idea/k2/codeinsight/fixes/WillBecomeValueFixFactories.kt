// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.codeInspection.util.IntentionName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommandAction
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclaration
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findEqualsMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findHashCodeMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.findToStringMethodForClass
import org.jetbrains.kotlin.idea.codeinsight.utils.KotlinEqualsHashCodeToStringSymbolUtils.getPropertiesToUseInGeneratedMember
import org.jetbrains.kotlin.idea.codeinsights.impl.base.isOptInAllowed
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.GenerateEqualsAndHashCodeUtils
import org.jetbrains.kotlin.idea.k2.codeinsight.generate.KotlinToStringTemplatesManager
import org.jetbrains.kotlin.idea.k2.codeinsight.valueClasses.WillBecomeValueConversion
import org.jetbrains.kotlin.idea.quickfix.AddModifierFix
import org.jetbrains.kotlin.idea.quickfix.addOptInMarker
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.idea.search.ExpectActualUtils.collectAllExpectAndActualDeclaration
import org.jetbrains.kotlin.idea.util.addAnnotation
import org.jetbrains.kotlin.idea.util.findAnnotation
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.resolve.checkers.OptInNames
import org.jetbrains.kotlin.util.OperatorNameConventions.EQUALS
import org.jetbrains.kotlin.util.OperatorNameConventions.HASH_CODE
import org.jetbrains.kotlin.util.OperatorNameConventions.TO_STRING

/**
 * Quick fixes for a class annotated with `@WillBecomeValue`.
 */
internal object WillBecomeValueFixFactories {

    val identityBasedMemberFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.IdentityBasedMemberInWillBecomeValueClass ->
            val declaration = diagnostic.psi as? KtClassOrObject ?: return@ModCommandBased emptyList()
            createIdentityBasedMemberFixes(declaration, Name.identifier(diagnostic.memberName))
        }

    val cannotExtendIdentityClassesFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.WillBecomeValueClassCannotExtendIdentityClasses ->
            val entry = diagnostic.psi.getNonStrictParentOfType<KtSuperTypeListEntry>() ?: return@ModCommandBased emptyList()
            listOfNotNull(createMarkSuperclassesFix(entry), createConvertToValueClassFix(entry))
        }

    private val identityBasedMemberNames: List<Name> = listOf(EQUALS, HASH_CODE, TO_STRING)

    private val experimentalValueClassesApiClassId: ClassId =
        ClassId(StandardClassIds.BASE_KOTLIN_PACKAGE, Name.identifier("ExperimentalValueClassesApi"))

    private val optInClassId: ClassId = ClassId.topLevel(OptInNames.OPT_IN_FQ_NAME)

    private val jdkValueBasedClassId: ClassId = ClassId.fromString("jdk/internal/ValueBased")

    private val javaRecordClassId: ClassId = ClassId.fromString("java/lang/Record")

    /**
     * Marks the superclass and each of its superclasses up to the first allowed supertype.
     * The fix is not available when a class of this hierarchy cannot become a value class,
     * or when it is not in the project sources.
     */
    context(_: KaSession)
    private fun createMarkSuperclassesFix(entry: KtSuperTypeListEntry): MarkSuperclassesFix? {
        val superclass = (entry.typeReference?.type as? KaClassType)?.symbol as? KaNamedClassSymbol ?: return null
        val classesToMark = collectClassesToMark(superclass) ?: return null
        val firstClass = classesToMark.firstOrNull() ?: return null
        val annotationName = StandardClassIds.Annotations.WillBecomeValue.shortClassName.asString()
        val className = firstClass.nameAsSafeName.asString()
        val text = if (classesToMark.size == 1) {
            KotlinBundle.message("fix.add.annotation.text.declaration", annotationName, className)
        } else {
            KotlinBundle.message("fix.add.annotation.text.declaration.and.superclasses", annotationName, className)
        }
        val targets = collectExpectAndActualClasses(classesToMark)
            ?.map { declaration ->
                val addOptIn = analyze(declaration) { !declaration.isOptInAllowed(experimentalValueClassesApiClassId) }
                MarkSuperclassesFix.Target(declaration.createSmartPointer(), addOptIn)
            } ?: return null
        return MarkSuperclassesFix(entry, MarkSuperclassesFix.Context(targets, text))
    }

    /**
     * Gives [classes] with their `expect` and `actual` classes.
     * An `actual typealias` adds the class behind it and the superclasses of that class, because the platform compilation checks them.
     * Gives `null` when a class behind an `actual typealias` cannot get `@WillBecomeValue`.
     */
    private fun collectExpectAndActualClasses(classes: List<KtClass>): List<KtClass>? {
        val result = LinkedHashSet<KtClass>()
        for (declaration in classes) {
            for (counterpart in declaration.collectAllExpectAndActualDeclaration(withSelf = true)) {
                when (counterpart) {
                    is KtClass -> result += counterpart
                    is KtTypeAlias -> result += collectAliasedClassesToMark(counterpart) ?: return null
                }
            }
        }
        return result.toList()
    }

    private fun collectAliasedClassesToMark(typeAlias: KtTypeAlias): List<KtClass>? = analyze(typeAlias) {
        val aliasedClass = typeAlias.symbol.expandedType.expandedSymbol as? KaNamedClassSymbol ?: return@analyze null
        collectClassesToMark(aliasedClass)
    }

    /**
     * Converts the class and its superclasses to value classes, so the class extends no identity class.
     * When the class inherits `equals`, `hashCode` and `toString` from `Any`, the fix also generates them.
     * The fix is not available when a class of the hierarchy cannot become a value class.
     */
    context(_: KaSession)
    private fun createConvertToValueClassFix(entry: KtSuperTypeListEntry): ConvertToValueClassFix? {
        val declaration = entry.getStrictParentOfType<KtClass>() ?: return null
        if (!declaration.languageVersionSettings.supportsFeature(LanguageFeature.FullValueClasses)) return null
        val conversion = WillBecomeValueConversion.collect(declaration, convertIdentitySuperclasses = true) ?: return null
        val classSymbol = declaration.symbol as? KaNamedClassSymbol ?: return null
        val generateMembers = classSymbol.modality == KaSymbolModality.FINAL && identityBasedMemberNames.all { classSymbol.inheritsFromAny(it) }
        val functionTexts = if (generateMembers) generateAllMembers(declaration) ?: return null else emptyList()
        val text = if (generateMembers) {
            KotlinBundle.message("fix.generate.members.and.convert.to.value.class")
        } else {
            KotlinBundle.message("intention.convert.will.become.value.to.value.class.hierarchy")
        }
        val context = ConvertToValueClassFix.Context(
            declaration.createSmartPointer(),
            functionTexts,
            conversion.classes.map { it.createSmartPointer() },
            conversion.redundantOptInArguments.map { it.createSmartPointer() },
            text,
        )
        return ConvertToValueClassFix(entry, context)
    }

    /**
     * Gives `null` when the hierarchy has a class that cannot get `@WillBecomeValue`: an `open` class, or a class outside the project sources.
     */
    private fun collectClassesToMark(superclass: KaNamedClassSymbol): List<KtClass>? {
        val classesToMark = mutableListOf<KtClass>()
        var current: KaNamedClassSymbol? = superclass
        while (current != null && current.classId != StandardClassIds.Any && !current.isAllowedValueClassSupertype()) {
            if (current.classKind != KaClassKind.CLASS) return null
            if (current.modality != KaSymbolModality.ABSTRACT && current.modality != KaSymbolModality.SEALED) return null
            val declaration = current.psi as? KtClass ?: return null
            if (!declaration.canRefactorElement() || declaration in classesToMark) return null
            classesToMark += declaration
            current = current.superTypes.firstNotNullOfOrNull { superType ->
                ((superType as? KaClassType)?.symbol as? KaNamedClassSymbol)?.takeIf { it.classKind == KaClassKind.CLASS }
            }
        }
        return classesToMark
    }

    private fun KaNamedClassSymbol.isAllowedValueClassSupertype(): Boolean =
        isValue ||
                classId == javaRecordClassId ||
                StandardClassIds.Annotations.WillBecomeValue in annotations ||
                jdkValueBasedClassId in annotations

    /**
     * The compiler reports one diagnostic for each member that the class inherits from `Any`.
     * For an object, it reports only `toString`.
     * Each fix goes to one of these diagnostics only, so that the list of fixes has no copies.
     */
    context(_: KaSession)
    private fun createIdentityBasedMemberFixes(declaration: KtClassOrObject, memberName: Name): List<ModCommandAction> {
        if (!declaration.canRefactorElement()) return emptyList()
        val classSymbol = declaration.symbol as? KaNamedClassSymbol ?: return emptyList()
        val inheritedMembers = identityBasedMemberNames.filter { classSymbol.inheritsFromAny(it) }
        val reportedMembers = if (declaration is KtObjectDeclaration) inheritedMembers.filter { it == TO_STRING } else inheritedMembers
        if (memberName != reportedMembers.firstOrNull() && memberName != TO_STRING) return emptyList()
        if (memberName !in reportedMembers) return emptyList()
        return buildList {
            if (memberName == reportedMembers.first() && canAddDataModifier(declaration, inheritedMembers)) {
                add(AddModifierFix(declaration, KtTokens.DATA_KEYWORD))
            }
            if (memberName == reportedMembers.first() && declaration is KtClass && inheritedMembers == identityBasedMemberNames) {
                createGenerateAllMembersFix(declaration)?.let(::add)
            }
            if (memberName == TO_STRING) {
                createGenerateToStringFix(declaration)?.let(::add)
            } else if (declaration is KtClass) {
                createGenerateEqualsAndHashCodeFix(declaration, inheritedMembers)?.let(::add)
            }
        }
    }

    context(_: KaSession)
    private fun KaClassSymbol.inheritsFromAny(name: Name): Boolean {
        val member = when (name) {
            EQUALS -> findEqualsMethodForClass(this, searchInSuper = false)
            HASH_CODE -> findHashCodeMethodForClass(this, searchInSuper = false)
            else -> findToStringMethodForClass(this, searchInSuper = false)
        }
        return member?.fakeOverrideOriginal?.callableId == CallableId(StandardClassIds.Any, name)
    }

    /**
     * A data class needs a primary constructor with only property parameters.
     * A data object cannot declare `equals` or `hashCode`.
     */
    private fun canAddDataModifier(declaration: KtClassOrObject, inheritedMembers: List<Name>): Boolean {
        if (declaration.hasModifier(KtTokens.EXPECT_KEYWORD) || declaration.hasModifier(KtTokens.ACTUAL_KEYWORD)) return false
        return when (declaration) {
            is KtObjectDeclaration -> !declaration.isCompanion() && EQUALS in inheritedMembers && HASH_CODE in inheritedMembers
            is KtClass -> {
                val parameters = declaration.primaryConstructorParameters
                parameters.isNotEmpty() && parameters.all { it.hasValOrVar() && !it.isVarArg }
            }

            else -> false
        }
    }

    private fun createGenerateEqualsAndHashCodeFix(declaration: KtClass, inheritedMembers: List<Name>): GenerateMembersFix? {
        val generateEquals = EQUALS in inheritedMembers
        val generateHashCode = HASH_CODE in inheritedMembers
        val functions = buildList {
            if (generateEquals) addAll(GenerateEqualsAndHashCodeUtils.generateEquals(declaration))
            if (generateHashCode) add(GenerateEqualsAndHashCodeUtils.generateHashCode(declaration))
        }
        if (functions.isEmpty()) return null
        val text = when {
            generateEquals && generateHashCode -> KotlinBundle.message("generate.equals.and.hashcode.fix.text")
            generateEquals -> KotlinBundle.message("equals.text")
            else -> KotlinBundle.message("hash.code.text")
        }
        return GenerateMembersFix(declaration, functions, text)
    }

    /**
     * Generates `equals`, `hashCode` and `toString` in one step, when the class inherits all of them from `Any`.
     */
    context(_: KaSession)
    private fun createGenerateAllMembersFix(declaration: KtClass): GenerateMembersFix? {
        val functions = generateAllMembers(declaration) ?: return null
        val text = KotlinBundle.message("generate.equals.hashcode.and.tostring.fix.text")
        return GenerateMembersFix(declaration, functions, text, PriorityAction.Priority.HIGH)
    }

    context(_: KaSession)
    private fun generateAllMembers(declaration: KtClass): List<String>? {
        val toString = generateToString(declaration) ?: return null
        return GenerateEqualsAndHashCodeUtils.generateEquals(declaration) +
                GenerateEqualsAndHashCodeUtils.generateHashCode(declaration) +
                toString
    }

    context(_: KaSession)
    private fun createGenerateToStringFix(declaration: KtClassOrObject): GenerateMembersFix? {
        val function = generateToString(declaration) ?: return null
        return GenerateMembersFix(declaration, listOf(function), KotlinBundle.message("action.generate.tostring.name"))
    }

    context(_: KaSession)
    private fun generateToString(declaration: KtClassOrObject): String? {
        val template = KotlinToStringTemplatesManager.getInstance().defaultTemplate.template ?: return null
        val properties = getPropertiesToUseInGeneratedMember(declaration)
        return GenerateEqualsAndHashCodeUtils.generateToString(declaration, properties, template)?.text
    }

    /**
     * Adds `@WillBecomeValue` to each class of [Context.targets], and `@OptIn(ExperimentalValueClassesApi::class)` where it is necessary.
     */
    private class MarkSuperclassesFix(
        element: KtSuperTypeListEntry,
        elementContext: Context,
    ) : KotlinPsiUpdateModCommandAction.ElementBased<KtSuperTypeListEntry, MarkSuperclassesFix.Context>(element, elementContext) {

        class Target(
            val declaration: SmartPsiElementPointer<KtClass>,
            val addOptIn: Boolean,
        )

        class Context(
            val targets: List<Target>,
            val text: @IntentionName String,
        )

        private val text: @IntentionName String = elementContext.text

        override fun getFamilyName(): @IntentionFamilyName String = KotlinBundle.message("fix.add.annotation.family")

        override fun getActionPresentation(context: ActionContext, element: KtSuperTypeListEntry): Presentation =
            Presentation.of(text)

        /**
         * Two subclasses of one superclass give two fixes for the same superclass.
         */
        override fun addFixAllOption(context: ActionContext, element: KtSuperTypeListEntry): Boolean = false

        override fun invoke(
            actionContext: ActionContext,
            element: KtSuperTypeListEntry,
            elementContext: Context,
            updater: ModPsiUpdater,
        ) {
            // The updater gives a writable copy only before the first change
            val declarations = elementContext.targets.mapNotNull { target ->
                target.declaration.element?.let { updater.getWritable(it) to target.addOptIn }
            }
            for ((declaration, addOptIn) in declarations) {
                declaration.addAnnotation(StandardClassIds.Annotations.WillBecomeValue.asSingleFqName(), searchForExistingEntry = false)
                if (addOptIn) {
                    val existingOptIn = declaration.findAnnotation(optInClassId)
                    if (existingOptIn != null) {
                        existingOptIn.addOptInMarker(experimentalValueClassesApiClassId.asSingleFqName())
                    } else {
                        declaration.addAnnotation(
                            OptInNames.OPT_IN_FQ_NAME,
                            "${experimentalValueClassesApiClassId.asFqNameString()}::class",
                            searchForExistingEntry = false,
                        )
                    }
                }
            }
        }
    }

    /**
     * Generates [Context.functionTexts] in [Context.declaration], and converts [Context.classes] to value classes.
     */
    private class ConvertToValueClassFix(
        element: KtSuperTypeListEntry,
        elementContext: Context,
    ) : KotlinPsiUpdateModCommandAction.ElementBased<KtSuperTypeListEntry, ConvertToValueClassFix.Context>(element, elementContext) {

        class Context(
            val declaration: SmartPsiElementPointer<KtClass>,
            val functionTexts: List<String>,
            val classes: List<SmartPsiElementPointer<KtClass>>,
            val redundantOptInArguments: List<SmartPsiElementPointer<KtValueArgument>>,
            val text: @IntentionName String,
        )

        private val text: @IntentionName String = elementContext.text

        override fun getFamilyName(): @IntentionFamilyName String =
            KotlinBundle.message("intention.convert.will.become.value.to.value.class")

        override fun getActionPresentation(context: ActionContext, element: KtSuperTypeListEntry): Presentation =
            Presentation.of(text).withPriority(PriorityAction.Priority.LOW)

        /**
         * Two subclasses of one superclass give two fixes that convert the same superclass.
         */
        override fun addFixAllOption(context: ActionContext, element: KtSuperTypeListEntry): Boolean = false

        override fun invoke(
            actionContext: ActionContext,
            element: KtSuperTypeListEntry,
            elementContext: Context,
            updater: ModPsiUpdater,
        ) {
            // The updater gives a writable copy only before the first change
            val declaration = elementContext.declaration.element?.let(updater::getWritable) ?: return
            val classes = elementContext.classes.mapNotNull { pointer -> pointer.element?.let(updater::getWritable) }
            val optInArguments = elementContext.redundantOptInArguments.mapNotNull { pointer -> pointer.element?.let(updater::getWritable) }
            val psiFactory = KtPsiFactory.contextual(declaration)
            for (functionText in elementContext.functionTexts) {
                shortenReferences(declaration.addMemberDeclaration(psiFactory.createFunction(functionText)))
            }
            WillBecomeValueConversion.apply(classes, optInArguments)
        }
    }

    private class GenerateMembersFix(
        element: KtClassOrObject,
        private val functionTexts: List<String>,
        private val text: @IntentionName String,
        private val priority: PriorityAction.Priority = PriorityAction.Priority.NORMAL,
    ) : KotlinPsiUpdateModCommandAction.ElementContextless<KtClassOrObject>(element) {

        override fun getFamilyName(): @IntentionFamilyName String = text

        override fun getActionPresentation(context: ActionContext, element: KtClassOrObject): Presentation =
            Presentation.of(text).withPriority(priority)

        /**
         * The fixes of one class have different texts, so the text of Fix All names only a part of the change.
         */
        override fun addFixAllOption(context: ActionContext, element: KtClassOrObject): Boolean = false

        override fun invoke(context: ActionContext, element: KtClassOrObject, updater: ModPsiUpdater) {
            val psiFactory = KtPsiFactory.contextual(element)
            for (functionText in functionTexts) {
                shortenReferences(element.addMemberDeclaration(psiFactory.createFunction(functionText)))
            }
        }
    }
}

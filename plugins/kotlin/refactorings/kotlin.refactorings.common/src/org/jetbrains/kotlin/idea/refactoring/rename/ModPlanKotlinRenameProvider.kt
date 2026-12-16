// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.model.SymbolPointer
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.rename.ModPlanBridgeRenameProvider
import com.intellij.refactoring.modplan.rename.ModPlanRenameEditsUtil
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.ElementsForRename
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.Substitution
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.refactoring.rename.ResolvableCollisionUsageInfo
import com.intellij.usageView.UsageInfo
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.directlyOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.asJava.classes.KtLightClassForFacade
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.asJava.propertyNameByAccessor
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.unquoteKotlinIdentifier
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.search.KotlinSearchUsagesSupport
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtImportList
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import org.jetbrains.kotlin.resolve.DataClassResolver
import org.jetbrains.kotlin.resolve.ImportPath

/**
 * The rename of Kotlin declarations on the ModPlan engine. It finds what is renamed and the usages through the processors of Kotlin,
 * such as [RenameKotlinFunctionProcessor], and decides before the write what their `renameElement` decides while it writes: the names that the
 * usages of the accessors of a property get, the mangled names, the imports of several declarations, the `override` modifier. A Kotlin
 * element that no Kotlin processor renames, such as a label, gets the new name with its references.
 *
 * **Known differences from the legacy rename:**
 * - the facade class of a file is renamed with the file only, as its own legacy rename writes the files with its own helper; a usage
 *   that a [ForeignUsagesRenameProcessor] writes is not supported;
 * - a reference to an enum entry that a companion member of the new name takes is not bound to the entry.
 *
 * Each subclass is the provider of one processor of Kotlin. An element belongs to the provider of the processor that
 * `RenamePsiElementProcessor.forElement` gives. An element that the legacy rename gives to a processor of another plugin, such as the one of
 * the Compose resources, has no owner here.
 *
 * @param processor an instance of the legacy processor. The hooks of the bridge call it; a subclass also calls it where the legacy method
 * asks the user, with the answer of the ModPlan question instead.
 */
@ApiStatus.Internal
abstract class ModPlanKotlinRenameProvider<P : RenamePsiElementProcessor>(@JvmField protected val processor: P) :
    ModPlanBridgeRenameProvider(processor) {
    /**
     * @return true if `canProcessElement` of the legacy processor of this provider accepts [element]
     */
    internal open fun isAcceptedByProcessor(element: PsiElement): Boolean = processor.canProcessElement(element)

    /**
     * The legacy rename gives [subject] to the processor of this provider, see [ModPlanRenameEditsUtil.isGivenToProcessor]. The
     * processor of a provider is a class of its own, so a subject has one owner among these providers.
     */
    override fun isOwner(subject: SymbolPointer): Boolean {
        val element = subject.element() ?: return false
        return ModPlanRenameEditsUtil.isGivenToProcessor(element, processor)
    }

    /**
     * The usages in another language, which a [ForeignUsagesRenameProcessor] renames, need the legacy rename. With such a processor
     * registered, a subject of a Kotlin provider has no owner, and the run is refused as not supported.
     */
    override fun isLegacyOnly(subject: SymbolPointer): Boolean = ForeignUsagesRenameProcessor.hasProcessors()

    /**
     * The K2 `RefactoringSupportProvider` allows no inline rename: the IDE takes it from [KotlinMemberInplaceRenameHandler] and
     * [KotlinVariableInplaceRenameHandler]. So this asks their checks.
     */
    override fun isInlineRenameAvailable(subject: PsiElement, nameContext: PsiElement?): Boolean {
        return isVariableInplaceRenameAvailable(subject) || isMemberInplaceRenameAvailable(subject, nameContext)
    }

    /**
     * As the legacy rename: the question about a declaration that overrides another one and `substituteElementToRename`. The steps:
     * 1. a request that substitutes asks the question about the base declaration, see [createQuestionsBeforeSubstitute];
     * 2. the processor substitutes the element with the answer, see `substitute`;
     * 3. the substitute is the target. The base class gives it the new name of the subject. Here a light accessor is substituted by its
     *    property, which gets the name of the property, not the name of the accessor, as
     *    `RenameKotlinPropertyProcessor.prepareRenaming` computes it with `propertyNameByAccessor`.
     *
     * For example, the Java code renames the getter of a Kotlin property:
     * ```
     * // Kotlin
     * interface AP { var first: Int }
     * // Java
     * ap.getFirst();   // rename getFirst to getSecond
     * // after, in Kotlin
     * interface AP { var second: Int }
     * ```
     */
    override fun substituteRequest(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer): ModPlanChain<Substitution?> {
        val element = subject.element() ?: return chainBuilder.passValue(null)
        val substitutes = chainBuilder.request.optionValues().get(ModPlanRenameOptions.SUBSTITUTE_TARGET)
        // The question about the base declaration, if the request substitutes. A caller that has substituted already asks none.
        //   Worker.run, SUBSTITUTE_TARGET on   -> the question "Rename the base declarations in Runner"
        //   Worker.run, SUBSTITUTE_TARGET off  -> no question, the target is Worker.run
        return chainBuilder.askAll(if (substitutes) createQuestionsBeforeSubstitute(subject, element) else emptyList()) { afterBase ->
            // PSI can change while the user answers, so the element is found again.
            val answeredElement = subject.element() ?: return@askAll afterBase.passValue(null)
            // The processor substitutes the element with the answer. A request that does not substitute keeps the element.
            //   Worker.run, answer yes                           -> Runner.run
            //   Worker.run, answer no                            -> Worker.run
            //   the light method getFirst of the property first  -> the property first
            val renamed = if (substitutes) {
                substitute(answeredElement, afterBase.request.optionValues())
            } else {
                answeredElement
            } ?: return@askAll afterBase.passValue(null)
            // The new name of the target: the one of the subject, or for a light accessor the name of its property.
            //   Worker.run, target Runner.run                     -> execute
            //   getFirst -> getSecond, target the property first  -> second
            val substitution = if (renamed == answeredElement) {
                Substitution(subject)
            } else {
                Substitution(SymbolPointer.of(renamed)) { renamedSubject, _, subjectNewName, _ ->
                    renamedSubject.element()?.let { computeNameOrPropertyNameByAccessor(it, subjectNewName) } ?: subjectNewName
                }
            }
            afterBase.passValue(substitution)
        }
    }

    /**
     * A light accessor is substituted by its property, so its new name is the name of the property, see `propertyNameByAccessor`. The
     * new name of another element, or of the light method of a function, stays.
     *
     * For example, the light accessors of the property `first` of `interface AP { var first: Int }`:
     * ```
     * getFirst -> getSecond   // the property gets second
     * setFirst -> setSecond   // the property gets second
     * ```
     *
     * @return the new name of what replaces [element]: the name of the property for a light accessor
     */
    private fun computeNameOrPropertyNameByAccessor(element: PsiElement, newName: String): String =
        (element as? KtLightMethod)?.let { propertyNameByAccessor(newName, it) } ?: newName

    /**
     * The question of the legacy rename about a declaration that overrides another one: rename the base declarations instead. The
     * legacy processors ask it in `substituteElementToRename` with a dialog, which the ModPlan path must not show. A declaration with
     * no `override` modifier has no question.
     *
     * For example, `Worker.run` overrides `Runner.run`: the question has the answers "Rename the base declarations in Runner" and
     * "Rename only the declaration in Worker". `Runner.run` overrides nothing, so it has no question.
     *
     * @return the question, or an empty list
     */
    override fun createQuestionsBeforeSubstitute(subject: SymbolPointer, element: PsiElement): List<ModPlanQuestion> {
        val declaration = element.unwrapped as? KtCallableDeclaration
        if (declaration?.hasModifier(KtTokens.OVERRIDE_KEYWORD) != true) return emptyList()
        val baseDeclarations = KotlinSearchUsagesSupport.SearchUtils.findDeepestSuperMethodsNoWrapping(element)
        return listOf(createRenameBaseDeclarationQuestion(declaration, baseDeclarations))
    }

    /**
     * The edits of the declaration. The legacy rename writes them with `setName` and [RenameLightElementsHelper], on the original code. The
     * ModPlan engine writes on copies, so the decision is made on the original code, and the edit writes it on the copy.
     *
     * A light method writes its `@JvmName`, as `renameLightMethod` does. Here the Java reference `foo` is renamed to `bar`:
     * ```
     * class A {
     *     @JvmName("foo")
     *     fun first() = 1
     * }
     * // after
     * class A {
     *     @JvmName("bar")
     *     fun first() = 1
     * }
     * ```
     * A facade class writes the `@file:JvmName` of its files, or renames a file, as `renameFacadeLightClass` does. Here the Java
     * reference `Foo` is renamed to `Bar`:
     * ```
     * @file:JvmName("Foo")
     * package test
     * // after
     * @file:JvmName("Bar")
     * package test
     * ```
     */
    override fun createDeclarationEdits(element: PsiElement, newName: String): List<ModPlanEdit> {
        // A light element has no text of its own: its Kotlin origin is written.
        val declaration = (element as? KtLightElement<*, *>)?.kotlinOrigin ?: element
        return when (element) {
            // The wrapper of an accessor renames its usages only, as its setName does nothing.
            is RenameKotlinPropertyProcessor.PropertyMethodWrapper -> emptyList()
            // The facade class of a renamed file gets its name with the file: only its usages are renamed.
            //   Foo.kt becomes Bar.kt: the facade FooKt gets no edit, and FooKt.getFoo() in Java becomes BarKt.getFoo()
            is RenameKotlinFileProcessor.FileRenamingPsiClassWrapper -> emptyList()
            is KtLightClassForFacade -> RenameLightElementsHelper.createFacadeEdits(element, newName)
            is KtLightMethod -> listOfNotNull(RenameLightElementsHelper.createLightMethodEdit(element, newName))
            else -> listOf(ModPlanRenameEditsUtil.createDeclarationEdit(declaration, newName))
        }
    }

    /**
     * The analysis of the base class, then the edit that drops the `override` modifier of the declaration, see [createDeleteOverrideEdit]. A
     * refusal of the base class stays as it is.
     *
     * For example, `Worker.run` is renamed to `execute` alone: the edits rename `run`, and then `override` goes.
     */
    override fun analyze(
        element: PsiElement,
        newName: String,
        usages: MutableList<UsageInfo>,
        renamed: MutableMap<PsiElement, String>,
    ): ModPlanAnalysisResult {
        val result = super.analyze(element, newName, usages, renamed)
        if (result !is ModPlanAnalysisResult.Found) return result
        // The edit goes last, as the legacy rename drops the modifier after the write. A light element has the modifier in its origin.
        //   Worker.run -> execute alone: the rename of run, then the removal of `override`
        val overrideEdit = createDeleteOverrideEdit((element as? KtLightElement<*, *>)?.kotlinOrigin ?: element, newName, renamed) ?: return result
        return ModPlanAnalysisResult.Found(result.edits + overrideEdit, result.conflicts)
    }

    /**
     * The edits of the references to [element], as the processor writes them. The legacy `renameElement` writes each reference in the
     * original files and sorts the usages while it writes. The ModPlan engine writes on copies, so this code makes the same decisions
     * before the write. It takes them from the processor: `importState` of [RenameKotlinPsiProcessor],
     * [RenameKotlinPropertyProcessor.getUsageKind] and [RenameKotlinPsiProcessor.MangledJavaRefUsageInfo].
     *
     * As the legacy rename, the edits go in this order:
     * 1. the simple imports, such as `import p.foo`;
     * 2. the other references, one group for each new name. The references of one name are written together, see
     *    [ModPlanRenameEditsUtil.createReferenceEdits];
     * 3. the new imports of the ambiguous imports, see [addAmbiguousImportEdits].
     *
     * Null refuses the plan: a collision has no edit of its own, or a reference cannot get the new name.
     *
     * A usage of an accessor gets the name of the new accessor, see [computeNewReferenceName]:
     * ```
     * // Kotlin
     * class Counter { var hits: Int = 0 }   // rename hits to count
     * // Java
     * counter.setHits(counter.getHits());
     * // after
     * counter.setCount(counter.getCount());
     * ```
     * An import of several declarations keeps the old name for the others, see [addAmbiguousImportEdits].
     */
    override fun createReferenceEdits(
        element: PsiElement,
        newName: String,
        references: MutableList<UsageInfo>,
        renamed: MutableMap<PsiElement, String>,
    ): List<ModPlanEdit>? {
        val declaration = (element as? KtLightElement<*, *>)?.kotlinOrigin ?: element
        // The usages go to groups: the simple imports, the references by their new name, and the edits of the ambiguous imports.
        //   hits -> count  -> usagesByNewName: getCount = [counter.getHits()], setCount = [counter.setHits(0)], count = [hits in Kotlin]
        val importUsages = ArrayList<UsageInfo>()
        val usagesByNewName = LinkedHashMap<String, MutableList<UsageInfo>>()
        val importDirectiveEdits = ArrayList<ModPlanEdit>()
        for (usage in references) {
            // A collision that is not a ModPlanWritableUsageInfo has no edit: legacy calls its resolveCollision after the write.
            if (usage is ResolvableCollisionUsageInfo) return null
            // `a.component1()` of `data class A(val foo: Int, ...)` keeps its name when foo is renamed, see isComponentUsage.
            if (declaration is KtParameter && isComponentUsage(usage)) continue
            val reference = usage.reference
            // A bindable reference, which the legacy rename binds after the write, such as a reference of a framework to a class.
            if (reference == null || !ModPlanRenameEditsUtil.isRenamedByName(reference)) return null
            val newReferenceName = computeNewReferenceName(element, usage, newName)
            when {
                // `counter.getHits()` in Java gets `getCount()` when the property hits is renamed to count.
                // See computeNewReferenceName.
                newReferenceName != null -> usagesByNewName.getOrPut(newReferenceName) { ArrayList() }.add(usage)
                // `import lib.Foo` of the class Foo and of the function Foo, when only the function is renamed: see addAmbiguousImportEdits.
                getImportState(usage) == RenameKotlinPsiProcessor.ImportState.AMBIGUOUS -> {
                    val usagesOfNewName = usagesByNewName.getOrPut(newName) { ArrayList() }
                    addAmbiguousImportEdits(usage, newName, renamed, usagesOfNewName, importDirectiveEdits)
                }
                // `import p.foo` of the renamed function: the import is written first, as the legacy rename does.
                getImportState(usage) == RenameKotlinPsiProcessor.ImportState.SIMPLE -> importUsages.add(usage)
                // `foo()`: the reference gets the new name.
                else -> usagesByNewName.getOrPut(newName) { ArrayList() }.add(usage)
            }
        }
        val result = ArrayList<ModPlanEdit>()
        // 1. The simple imports first, as the legacy rename writes them.
        //   import testing.rename.First  -> import testing.rename.Third
        result.addAll(ModPlanRenameEditsUtil.createReferenceEdits(importUsages, newName) ?: return null)
        // 2. Then each group of one new name.
        //   getCount = [counter.getHits()]  -> getHits() becomes getCount()
        for ([name, usagesOfNewName] in usagesByNewName) {
            result.addAll(ModPlanRenameEditsUtil.createReferenceEdits(usagesOfNewName, name) ?: return null)
        }
        // 3. The new imports of the ambiguous imports go last.
        //   import lib.Foo  -> import lib.Foo, then import lib.Foo2
        result.addAll(importDirectiveEdits)
        return result
    }

    /**
     * Sorts the usages for [createReferenceEdits], which writes each kind in a different way: from an import, from an import that also
     * names another declaration, or not from an import:
     * ```
     * // lib/lib.kt
     * package lib
     * fun foo(n: Int) {}    // rename foo to bar
     *
     * // usage/usage.kt
     * package usage
     * import lib.foo        // SIMPLE: becomes `import lib.bar`
     * fun test() = foo(1)   // NOT_IMPORT: becomes `bar(1)`
     * ```
     * If `lib` also has the overload `fun foo(n: Int, s: String)`, and the rename does not change it, `import lib.foo` is AMBIGUOUS. It
     * stays for the overload, and `import lib.bar` is added after it, see [addAmbiguousImportEdits].
     *
     * The state comes from `importState` of [RenameKotlinPsiProcessor]. It is an extension inside the processor, so the call needs the
     * processor. A processor of another type does not sort the imports, so all its usages are NOT_IMPORT.
     *
     * @return how [usage] refers to the renamed declaration
     */
    private fun getImportState(usage: UsageInfo): RenameKotlinPsiProcessor.ImportState {
        val kotlinProcessor = processor as? RenameKotlinPsiProcessor ?: return RenameKotlinPsiProcessor.ImportState.NOT_IMPORT
        return with(kotlinProcessor) { usage.importState() }
    }

    /**
     * The name that the reference of [usage] gets, if it is not [newName]. The cases, in this order:
     * 1. a Kotlin reference to a mangled light method gets the demangled new name;
     * 2. a use of the property through an accessor gets the name of the accessor of the new property, as
     *    `RenameKotlinPropertyProcessor.renameElement` renames them;
     * 3. a usage in Java of an internal declaration gets the mangled name, with the suffix of the module, as `renameMangledUsageIfPossible`
     *    writes it.
     *
     * For example, the property `hits` becomes `count`: the Java call `counter.getHits()` gets `getCount`, and `counter.setHits(0)` gets
     * `setCount`. Here the internal function `overridableMethod` becomes `newOverridableMethod`, and the Java override keeps the suffix:
     * ```
     * // Kotlin
     * sealed class X { internal abstract fun overridableMethod(x: Int): Int }   // rename overridableMethod to newOverridableMethod
     * // Java, after
     * public int newOverridableMethod$light_idea_test_case(int x) { ... }
     * ```
     *
     * @return the name, or null if the reference gets [newName]
     */
    private fun computeNewReferenceName(element: PsiElement, usage: UsageInfo, newName: String): String? {
        // 1. A Kotlin reference to a mangled light method gets the demangled new name.
        if (element is KtLightMethod && element.isMangled && usage.reference is KtReference) {
            return KotlinRenameRefactoringSupport.getInstance().demangleInternalName(newName)
        }
        // 2. A use through an accessor gets the name of the accessor of the new property.
        //   hits -> count  -> counter.getHits() gets getCount, counter.setHits(0) gets setCount, hits in Kotlin gets null
        val unquoted = newName.unquoteKotlinIdentifier()
        // A local property has no accessors.
        val propertyName = (element as? KtProperty)?.takeUnless { it.isLocal }?.name ?: (element as? KtParameter)?.name
        val usageKind = propertyName?.let {
            (processor as? RenameKotlinPropertyProcessor)?.getUsageKind(usage, JvmAbi.getterName(it), JvmAbi.setterName(it))
        }
        val accessorName = when (usageKind) {
            RenameKotlinPropertyProcessor.UsageKind.GETTER_USAGE -> JvmAbi.getterName(unquoted).quoteIfNeeded()
            RenameKotlinPropertyProcessor.UsageKind.SETTER_USAGE -> JvmAbi.setterName(unquoted).quoteIfNeeded()
            else -> null
        }
        // 3. A usage in Java of an internal declaration keeps the suffix of the module in the new name.
        //   Java override of the renamed X.overridableMethod  -> newOverridableMethod$light_idea_test_case
        if (usage is RenameKotlinPsiProcessor.MangledJavaRefUsageInfo) {
            return KotlinRenameRefactoringSupport.getInstance().mangleInternalName(accessorName ?: newName, usage.manglingSuffix)
        }
        return accessorName
    }

    /**
     * As the legacy rename of a parameter: a call of a `componentN` function of a data class keeps its name.
     * ```
     * data class A(val foo: Int, val bar: String)   // rename foo to fooNew
     * a.foo                                         // after: a.fooNew
     * a.component1()                                // after: the call keeps its name
     * ```
     */
    private fun isComponentUsage(usage: UsageInfo): Boolean {
        val target = usage.reference?.resolve()
        return target is KtLightMethod && DataClassResolver.isComponentLike(Name.guessByFirstCharacter(target.name))
    }

    /**
     * Adds the edit of an import of several declarations, which the legacy rename writes after the write: the import gets the new name if
     * all of them are renamed, then [usage] goes to [renamedUsages]; else the old one stays for the others, and an import of the new name
     * is added to [importDirectiveEdits].
     *
     * Here the import `lib.Foo` refers to the class `Foo` and to the function `Foo`, and only the function is renamed:
     * ```
     * package lib
     * class Foo
     * fun Foo(p: Int): Foo = Foo()   // rename the function Foo to Foo2
     *
     * package usage
     * import lib.Foo
     * fun test() { val v: Foo = Foo(1) }
     * // after
     * import lib.Foo
     * import lib.Foo2
     * fun test() { val v: Foo = Foo2(1) }
     * ```
     */
    private fun addAmbiguousImportEdits(
        usage: UsageInfo,
        newName: String,
        renamed: Map<PsiElement, String>,
        renamedUsages: MutableList<UsageInfo>,
        importDirectiveEdits: MutableList<ModPlanEdit>,
    ) {
        val reference = usage.reference as? PsiPolyVariantReference ?: return
        val renamedDeclarations = renamed.keys.mapNotNullTo(HashSet()) { it.unwrapped }
        // The import refers to the class Foo and to the function Foo. If the rename changes both, the import gets the new name.
        if (reference.multiResolve(false).all { it.element?.unwrapped in renamedDeclarations }) {
            renamedUsages.add(usage)
            return
        }
        // Else `import lib.Foo` stays for the class, and `import lib.Foo2` is added after it, unless the file has it.
        //   rename the function Foo to Foo2  -> import lib.Foo, then import lib.Foo2
        val directive = reference.element.getStrictParentOfType<KtImportDirective>() ?: return
        val newFqName = directive.importedFqName?.parent()?.child(Name.identifier(newName)) ?: return
        val importList = directive.parent as? KtImportList ?: return
        if (importList.imports.any { it.importedFqName == newFqName }) return
        importDirectiveEdits.add(ModPlanEdit.update(directive) { copy ->
            copy.parent.addAfter(KtPsiFactory(copy.project).createImportDirective(ImportPath(newFqName, false)), copy)
        })
    }

    /**
     * The edit that drops the `override` modifier of a declaration that overrides nothing under its new name, which the legacy rename finds
     * after the write, see `dropOverrideKeywordIfNecessary`. The copy does not see the other renamed declarations, so this code decides it
     * before the write. Under the new name the declaration still overrides if
     * 1. a declaration that it overrides is renamed to the new name too, or
     * 2. a supertype has a member of the new name that keeps its name.
     *
     * Here the base declaration keeps its name, as the answer to the base-declaration question is no:
     * ```
     * open class Runner { open fun run() {} }
     * class Worker : Runner() { override fun run() {} }   // rename Worker.run to execute
     * // after
     * open class Runner { open fun run() {} }
     * class Worker : Runner() { fun execute() {} }
     * ```
     * If `Runner.run` is renamed too, the modifier stays: `override fun execute()`.
     *
     * @return the edit, or null if the declaration keeps the modifier
     */
    private fun createDeleteOverrideEdit(declaration: PsiElement, newName: String, renamed: Map<PsiElement, String>): ModPlanEdit? {
        val callable = declaration as? KtCallableDeclaration ?: return null
        if (!callable.hasModifier(KtTokens.OVERRIDE_KEYWORD)) return null
        // As the legacy rename of a function, which drops the modifier only if it was needed.
        if (callable is KtNamedFunction && KotlinRenameRefactoringSupport.getInstance().overridesNothing(callable)) return null
        val unquotedNewName = newName.unquoteKotlinIdentifier()
        // The new names of the renamed declarations, by declaration.
        //   A.first, B.first, C.first renamed to second  -> {A.first: second, B.first: second, C.first: second}
        val namesOfRenamed = renamed.entries.associate { [element, name] -> element.unwrapped to name.unquoteKotlinIdentifier() }
        // True keeps the modifier. An unknown symbol keeps it too: the code stays as it is.
        val overrides = analyze(callable) {
            val symbol = callable.symbol as? KaCallableSymbol ?: return@analyze true
            // The parameter of a primary constructor overrides as its property.
            //   class Bar(override val first: String) : Foo(first), Foo has open val first  -> the property first of Bar overrides
            val callableSymbol = (symbol as? KaValueParameterSymbol)?.primaryConstructorProperty ?: symbol
            // A declaration that it overrides is renamed to the new name too: it still overrides.
            //   A.first and B.first are both renamed to second  -> B.second overrides A.second
            if (callableSymbol.directlyOverriddenSymbols.any { namesOfRenamed[it.psi?.unwrapped] == unquotedNewName }) return@analyze true
            val owner = callable.containingClassOrObject?.symbol as? KaClassSymbol ?: return@analyze true
            // A member of the new name of a supertype that keeps its name: the declaration overrides it. A member of the class itself
            // and a renamed one do not count.
            owner.memberScope.callables(Name.identifier(unquotedNewName)).any { member ->
                val psi = member.psi?.unwrapped
                psi != null && psi.getStrictParentOfType<KtNamedDeclaration>() != callable.containingClassOrObject && psi !in namesOfRenamed
            }
        }
        if (overrides) return null
        return ModPlanEdit.update(callable) { copy -> copy.removeModifierKeyword(KtTokens.OVERRIDE_KEYWORD) }
    }
}

/**
 * Asks the Kotlin providers in the order of their registration, by `isAcceptedByProcessor`, not by `isOwner`.
 * [ModPlanKotlinLightOriginRenameProvider] uses it: it owns a light element only if no Kotlin provider accepts it.
 *
 * @return the Kotlin provider of [element]: the first registered one whose processor renames it
 */
private fun findOwnerOfKotlinElement(element: PsiElement): ModPlanKotlinRenameProvider<*>? {
    return ModPlanRenameProvider.EP_NAME.findFirstSafe { it is ModPlanKotlinRenameProvider<*> && it.isAcceptedByProcessor(element) }
        as ModPlanKotlinRenameProvider<*>?
}

/**
 * The rename of a light element that no Kotlin processor renames, which the legacy rename renames with the processor of the Java
 * variables. That processor would write the light element, which the ModPlan engine cannot copy. So this provider substitutes the Kotlin
 * declaration of the element and asks nothing. The provider of the declaration does the rest. It owns a light element only if no Kotlin
 * provider accepts it, see [findOwnerOfKotlinElement].
 *
 * Here the Java code renames the field of an enum entry:
 * ```
 * // Kotlin
 * enum class EnumTarget { RED, GREEN, BLUE }
 * // Java
 * p == EnumTarget.RED   // rename RED to YELLOW
 * // after, in Kotlin
 * enum class EnumTarget { YELLOW, GREEN, BLUE }
 * ```
 */
@ApiStatus.Internal
class ModPlanKotlinLightOriginRenameProvider : ModPlanRenameProvider {
    /**
     * A light element with a Kotlin origin that no Kotlin provider accepts.
     */
    override fun isOwner(subject: SymbolPointer): Boolean {
        val element = subject.element() ?: return false
        return element is KtLightElement<*, *> && element.kotlinOrigin != null && findOwnerOfKotlinElement(element) == null
    }

    /**
     * The Kotlin declaration of the light element, with the new name of the subject. It does not read `SUBSTITUTE_TARGET`. The engine
     * renames the target, so the light element is not searched or written by this provider.
     */
    override fun substituteRequest(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer): ModPlanChain<Substitution?> {
        val declaration = (subject.element() as? KtLightElement<*, *>)?.kotlinOrigin
        return chainBuilder.passValue(declaration?.let { Substitution(SymbolPointer.of(it)) })
    }

    /** Nothing: the provider of the Kotlin declaration, which is the target, searches the usages. */
    override fun findUsages(subject: SymbolPointer, elementsForRename: ElementsForRename, request: ModPlanRequest): List<UsageInfo> = emptyList()

    /** Refuses: this provider writes nothing, as the light element is substituted. */
    override fun analyze(subject: SymbolPointer, elementsForRename: ElementsForRename, keptUsages: List<UsageInfo>): ModPlanAnalysisResult {
        return ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED)
    }
}

/**
 * The rename of a Kotlin element that no Kotlin processor renames, which the default processor renames. The default processor accepts
 * the elements of every language, so this provider accepts the named Kotlin elements alone. It is registered after the providers of
 * the Kotlin processors.
 *
 * For example, a label:
 * ```
 * fun test() {
 *     foo@ for (n in 1..10) {   // rename the label foo to bar
 *         if (n == 5) continue@foo
 *         if (n > 8) break@foo
 *     }
 * }
 * // after: bar@, continue@bar, break@bar
 * ```
 */
@ApiStatus.Internal
class ModPlanKotlinPlainRenameProvider : ModPlanKotlinRenameProvider<RenamePsiElementProcessor>(RenamePsiElementProcessor.DEFAULT) {
    /**
     * A physical named Kotlin element that is not a file or a directory. The default processor accepts every element, so the check is here.
     *
     * For example, the label `foo@` is accepted. A Java class is not: its language is not Kotlin.
     */
    override fun isAcceptedByProcessor(element: PsiElement): Boolean {
        return element.language == KotlinLanguage.INSTANCE && element.isPhysical && element is PsiNamedElement && element !is PsiFileSystemItem
    }

    /**
     * The element is accepted here, and `forElement` gives it to the default processor: no other processor renames it.
     */
    override fun isOwner(subject: SymbolPointer): Boolean {
        val element = subject.element() ?: return false
        return isAcceptedByProcessor(element) && super.isOwner(subject)
    }
}

/**
 * The chooser "the declaration overrides some, rename the base declarations instead?". The answers name the classes of [baseDeclarations]
 * and of [declaration], as the dialog of the legacy rename does. The answer is [ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION].
 *
 * @param question the whole question; by default the one of the legacy dialog, see [getRenameBaseQuestion]
 */
internal fun createRenameBaseDeclarationQuestion(
    declaration: KtCallableDeclaration,
    baseDeclarations: List<PsiElement>,
    question: @Nls String = getRenameBaseQuestion(declaration, baseDeclarations),
): ModPlanQuestion.Chooser<Boolean> {
    return ModPlanQuestion.Chooser.yesNo(
        ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION,
        question,
        KotlinBundle.message("rename.the.base.declarations.in.0", baseDeclarations.joinToString { getContainingClassName(it) }),
        KotlinBundle.message("rename.only.the.declaration.in.0", getContainingClassName(declaration)),
    )
}

/**
 * The name of the class that holds the member [element], for the answers of [createRenameBaseDeclarationQuestion].
 *
 * For example:
 * ```
 * package test
 * open class Runner { open fun run() {} }                        // run: "test.Runner"
 * val worker = object : Runner() { override fun run() {} }       // run: "the anonymous object"
 * ```
 *
 * @return the qualified name of the class of the member [element], else its short name. For a member of an object expression, it is
 * "the anonymous object".
 */
@ApiStatus.Internal
fun getContainingClassName(element: PsiElement): String {
    val name = when (val unwrapped = element.unwrapped) {
        is KtDeclaration -> unwrapped.containingClassOrObject?.let {
            it.fqName?.asString() ?: it.name ?: KotlinBundle.message("the.anonymous.object")
        }
        is PsiMember -> unwrapped.containingClass?.let { it.qualifiedName ?: it.name }
        else -> null
    }
    return name.orEmpty()
}
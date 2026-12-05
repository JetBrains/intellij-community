// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.lang.java.JavaLanguage
import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiReference
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.OverridingMethodsSearch
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.listeners.RefactoringElementListener
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.ModPlanUiInterpreter
import com.intellij.refactoring.modplan.rename.ModPlanRenameEditsUtil
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.ElementsForRename
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.Substitution
import com.intellij.refactoring.rename.ModPlanJavaRenameOptions
import com.intellij.refactoring.rename.RenameJavaMethodProcessor
import com.intellij.refactoring.rename.RenameJavaMethodProcessor.ModPlanJavaMethodRenameProvider
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.refactoring.util.MoveRenameUsageInfo
import com.intellij.usageView.UsageInfo
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.asJava.canHaveSyntheticGetter
import org.jetbrains.kotlin.asJava.canHaveSyntheticSetter
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.asJava.syntheticGetter
import org.jetbrains.kotlin.idea.base.util.restrictToKotlinSources
import org.jetbrains.kotlin.idea.refactoring.rename.RenameJavaSyntheticPropertyHandler.SyntheticPropertyWrapper
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.KtReferenceMutateService
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.load.java.propertyNameByGetMethodName
import org.jetbrains.kotlin.load.java.propertyNameBySetMethodName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression

private val RENAME_JAVA_GETTER_MARKER = Key.create<Boolean>("RenameJavaGetterMarker")
internal fun isKotlinAwareJavaGetterRename(ref: KtReference) : Boolean = ref.element.getUserData(RENAME_JAVA_GETTER_MARKER) != null

/**
 * The new names of the accessors of a Java property, for the write of a Kotlin access of the property. Null keeps the name of an
 * accessor. The rename gives both names to the write, see [KtReferenceMutateServiceBase.renameJavaPropertyAccess], because
 * `handleElementRename` gets only one name.
 * ```
 * // Java: getCount() {...} setCount(int) {...}; getCount is renamed to getHit, setCount keeps its name
 * bean.count = bean.count + 1     // Kotlin, before
 * bean.setCount(bean.hit + 1)     // after, with JavaPropertyAccessorNames("getHit", null)
 * ```
 */
internal data class JavaPropertyAccessorNames(val newGetterName: String?, val newSetterName: String?)

/**
 * @return whether [reference] is a Kotlin access of the property of [accessor], such as `bean.count`, and not a call of the accessor by its
 * own name, such as `bean.getCount()`
 */
private fun isJavaPropertyAccess(reference: PsiReference, accessor: PsiMethod): Boolean {
    val expression = reference.element as? KtSimpleNameExpression ?: return false
    if (expression.getReferencedName() != accessor.name) return true
    // A property such as `flag.isActive` has the name of its getter isActive(), so only the syntax tells it from the call `flag.isActive()`.
    return (expression.parent as? KtCallElement)?.calleeExpression != expression && expression.parent !is KtCallableReferenceExpression
}

/**
 * The other accessors of the Java property of [accessor], with their new names, that a rename of [accessor] to [newName] leaves on the
 * old property:
 * - A getter: its setters get the setter name of the new property.
 *   `getCount` to `getHit` gives `setCount` to `setHit`. `isActive` to `isEnabled` gives `setActive` to `setEnabled`.
 * - A setter: its getters get the getter name of the new property, with `is` if the getter has it.
 *   `setCount` to `setHit` gives `getCount` to `getHit`. `setActive` to `setEnabled` gives `isActive` to `isEnabled`.
 *
 * The search looks in the class of [accessor] and in the classes of the methods of [renamedMethods] with its name. The class of a base
 * getter, such as `HasCount`, has no setter, and the class of an overrider, such as `Bean`, has it. A method of [renamedMethods] is not
 * returned.
 * @return empty if [newName] is not an accessor name of the same kind, such as `getCount` to `hit`, or if it keeps the property; empty for
 * a method that is not in a Java file, such as a Groovy one
 */
private fun findOtherAccessors(accessor: PsiMethod, newName: String, renamedMethods: Collection<PsiElement>): Map<PsiMethod, String> {
    if (!accessor.isPhysical || !accessor.language.`is`(JavaLanguage.INSTANCE)) return emptyMap()
    val isGetter = accessor.syntheticGetter != null
    if (if (isGetter) !JvmAbi.isGetterName(newName) else !JvmAbi.isSetterName(newName)) return emptyMap()
    val methods = renamedMethods.filterIsInstance<PsiMethod>().filter { it.name == accessor.name } + accessor
    val result = LinkedHashMap<PsiMethod, String>()
    for (other in methods.distinct().flatMap { findOtherAccessorsInClass(it, isGetter) }) {
        val otherNewName = findOtherNewName(other, newName, isGetter)
        if (other !in renamedMethods && otherNewName != null && otherNewName != other.name) {
            result[other] = otherNewName
        }
    }
    return result
}

/**
 * @return the other accessors of the property of [accessor] in its class: the setters of a getter, the getters of a setter. The type of
 * the setter parameter is the type of the getter, as Kotlin requires: `setCount(String)` is not a setter of `int getCount()`.
 */
private fun findOtherAccessorsInClass(accessor: PsiMethod, isGetter: Boolean): List<PsiMethod> {
    val containingClass = accessor.containingClass ?: return emptyList()
    if (isGetter) {
        val property = accessor.syntheticGetter ?: return emptyList()
        return containingClass.findMethodsByName(JvmAbi.setterName(property.asString()), false)
            .filter { it.canHaveSyntheticSetter && isPropertyPair(accessor, it) }
    }
    return containingClass.methods.filter { getter ->
        getter.syntheticGetter?.let { JvmAbi.setterName(it.asString()) } == accessor.name && isPropertyPair(getter, accessor)
    }
}

private fun isPropertyPair(getter: PsiMethod, setter: PsiMethod): Boolean =
    getter.returnType == setter.parameterList.parameters.singleOrNull()?.type

/**
 * @return the name of [other] on the property of [newName], the new name of the accessor of the other kind: `setHit` for `getHit`,
 * `getHit` or `isHit` for `setHit`; null if [newName] names no property
 */
private fun findOtherNewName(other: PsiMethod, newName: String, isGetter: Boolean): String? {
    if (isGetter) {
        val newProperty = propertyNameByGetMethodName(Name.identifier(newName)) ?: return null
        return JvmAbi.setterName(newProperty.asString())
    }
    val newProperty = propertyNameBySetMethodName(Name.identifier(newName), withIsPrefix = other.name.startsWith("is")) ?: return null
    return JvmAbi.getterName(newProperty.asString())
}

/**
 * Adds [otherAccessors] and the methods that are renamed with them to [allRenames], as
 * `RenameJavaSyntheticPropertyHandler.Processor.prepareRenaming` adds the setter. An accessor is renamed from its base method with the
 * overriders, so that the overrides stay valid:
 * ```
 * // Java: interface HasCount { int getCount(); }  class Bean implements HasCount { getCount(), setCount(int) }
 * // rename setCount to setHit, and the getter too: HasCount.getCount and Bean.getCount get getHit
 * ```
 */
private fun addOtherAccessors(otherAccessors: Map<PsiMethod, String>, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
    for ([otherAccessor, newName] in otherAccessors) {
        val baseAccessor = RenameJavaMethodProcessor.substituteElementToRename(otherAccessor, null, false, true) as? PsiMethod ?: otherAccessor
        allRenames[baseAccessor] = newName
        RenameJavaMethodProcessor.prepareMethodRenaming(baseAccessor, newName, allRenames, scope)
    }
}

/**
 * Asks whether the other accessors of the property, see [findOtherAccessors], are renamed with [accessor], and adds them if so. Only the
 * legacy rename calls it: the ModPlan rename asks the same question in [ModPlanKotlinAwareJavaMethodRenameProvider.prepare].
 */
private fun prepareOtherAccessors(accessor: PsiMethod, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
    // Only the EDT shows the question. With no question, the other accessor keeps its name.
    if (!ApplicationManager.getApplication().isDispatchThread) return
    // An accessor of an automatic renamer, such as the renamer of the accessors of a field, comes with a map that does not hold it.
    // The renamer renames the other accessor too, so the question is not asked.
    if (accessor !in allRenames) return
    val otherAccessors = findOtherAccessors(accessor, newName, allRenames.keys)
    if (otherAccessors.isEmpty()) return
    val accessorPointers = findPropertyAccessors(accessor, allRenames.keys, otherAccessors.keys).map { SymbolPointer.of(it) }
    val request = ModPlanRequest(accessor.project, listOf(SymbolPointer.of(accessor)), ModPlanOptionValues.EMPTY)
    val question = ModPlanKotlinPropertyRenameProvider.OtherAccessorQuestion(otherAccessors.keys.first().name)
    val finished = ModPlanUiInterpreter.getInstance().interpret(RefactoringBundle.message("rename.title"), request) { chainBuilder ->
        val accessors = accessorPointers.mapNotNull { it.element() as? PsiMethod }
        if (!hasKotlinPropertyAccess(accessors, scope)) {
            chainBuilder.passValue(false)
        }
        else {
            chainBuilder.askAll(listOf(question)) { afterQuestion ->
                afterQuestion.passValue(afterQuestion.request.optionValues().get(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR))
            }
        }
    }
    if (finished?.value == true) {
        addOtherAccessors(otherAccessors, allRenames, scope)
    }
}

/** @return [accessor], the renamed methods of [renamedMethods] with its name, and [otherAccessors]: the accessors of one property */
private fun findPropertyAccessors(
    accessor: PsiMethod,
    renamedMethods: Collection<PsiElement>,
    otherAccessors: Collection<PsiMethod>,
): List<PsiMethod> =
    (renamedMethods.filterIsInstance<PsiMethod>().filter { it.name == accessor.name } + accessor + otherAccessors).distinct()

/**
 * @return whether Kotlin code in [scope] refers to the property of one of [accessors], such as `bean.count` or `bean::isActive`. With no
 * such reference, the answer about the other accessor changes no Kotlin code. So the rename does not ask it, as the rename of a Java
 * method does not. A call of an accessor by its own name, such as `bean.getCount()`, is not a reference to the property.
 */
private fun hasKotlinPropertyAccess(accessors: Collection<PsiMethod>, scope: SearchScope): Boolean {
    val kotlinScope = scope.restrictToKotlinSources()
    return accessors.any { accessor ->
        MethodReferencesSearch.search(accessor, kotlinScope, true).anyMatch { reference ->
            val element = reference.element
            findSyntheticProperty(element.containingFile, element.textRange.startOffset) != null
        }
    }
}

/**
 * The names of the accessors after the rename of [accessor] to [newName], for the Kotlin accesses of its property: the other accessor has
 * its name from [allRenames], or keeps its name. The accesses of a getter and a setter that are both renamed get the same names, so the
 * order of their writes does not change the text. Null if [newName] is not an accessor name of the same kind, such as `getCount` to `hit`.
 * The legacy rename writes the accesses with [RENAME_JAVA_GETTER_MARKER] then.
 */
private fun findAccessNames(accessor: PsiMethod, newName: String, allRenames: Map<out PsiElement, String>): JavaPropertyAccessorNames? {
    val isGetter = accessor.syntheticGetter != null
    if (if (isGetter) !JvmAbi.isGetterName(newName) else !JvmAbi.isSetterName(newName)) return null
    return findAccessorNames(accessor, newName, allRenames)
}

/**
 * @return the names of both accessors of the property of [accessor] after the rename to [newName]. The other accessor has its name from
 * [allRenames], or keeps its name. The search looks in the classes of [accessor], of its overriders, and of the renamed methods with its
 * name. A base getter, such as `HasCount.getCount`, has no setter. The setter `Base.setCount` of a base class is not in the class of the
 * overrider `Bean.getCount`.
 */
private fun findAccessorNames(accessor: PsiMethod, newName: String, allRenames: Map<out PsiElement, String>): JavaPropertyAccessorNames {
    val isGetter = accessor.syntheticGetter != null
    val methods = findPropertyAccessors(accessor, allRenames.keys, emptyList()) + OverridingMethodsSearch.search(accessor).findAll()
    val otherNewName = methods.distinct().flatMap { findOtherAccessorsInClass(it, isGetter) }.firstNotNullOfOrNull { allRenames[it] }
    return if (isGetter) JavaPropertyAccessorNames(newName, otherNewName) else JavaPropertyAccessorNames(otherNewName, newName)
}

/** A Kotlin access of the property of a renamed accessor, with the new names of both accessors, see [replaceJavaPropertyAccesses]. */
private class JavaPropertyAccessUsage(reference: PsiReference, accessor: PsiMethod, val names: JavaPropertyAccessorNames) :
    MoveRenameUsageInfo(reference, accessor)

/**
 * Replaces the Kotlin accesses of the property of [accessor] among [usages] with a [JavaPropertyAccessUsage], if [newName] is an accessor
 * name, see [findAccessNames]. The legacy rename calls it in `findCollisions`, the last step that sees the renames and the usages. An access
 * such as `bean.count++` refers to the getter and to the setter, and gets one usage.
 */
private fun replaceJavaPropertyAccesses(
    accessor: PsiMethod,
    newName: String,
    allRenames: Map<out PsiElement, String>,
    usages: MutableList<UsageInfo>,
) {
    val names = findAccessNames(accessor, newName, allRenames) ?: return
    val accesses = HashSet<PsiElement>()
    val iterator = usages.listIterator()
    while (iterator.hasNext()) {
        val reference = iterator.next().reference ?: continue
        if (!isJavaPropertyAccess(reference, accessor)) continue
        if (accesses.add(reference.element)) {
            iterator.set(JavaPropertyAccessUsage(reference, accessor, names))
        }
        else {
            iterator.remove()
        }
    }
}

/**
 * Writes each [JavaPropertyAccessUsage] of [usages] with the names of both accessors, see
 * [KtReferenceMutateServiceBase.renameJavaPropertyAccess].
 *
 * @return the other usages
 */
private fun renameJavaPropertyAccesses(usages: Array<out UsageInfo>): Array<UsageInfo> {
    val (accesses, otherUsages) = usages.partition { it is JavaPropertyAccessUsage }
    if (accesses.isEmpty()) return otherUsages.toTypedArray()
    val mutateService = ApplicationManager.getApplication().getService(KtReferenceMutateService::class.java) as KtReferenceMutateServiceBase
    for (access in accesses) {
        val reference = access.reference as? KtReference ?: continue
        (val newGetterName, val newSetterName) = (access as JavaPropertyAccessUsage).names
        with(mutateService) { reference.renameJavaPropertyAccess(newGetterName, newSetterName) }
    }
    return otherUsages.toTypedArray()
}

/**
 * Renames a Java getter, and also the Kotlin references which read it as a property.
 *
 * If the class has a setter of the property, the rename asks whether the setter is renamed too. Both answers keep the Kotlin code valid:
 * ```
 * // Java: class Bean { int getCount() {...} void setCount(int c) {...} }
 * bean.count = bean.count + 1     // Kotlin, rename getCount to getHit
 * bean.hit = bean.hit + 1         // after, with the setter renamed to setHit
 * bean.setCount(bean.hit + 1)     // after, with setCount kept
 * ```
 */
class KotlinAwareJavaGetterRenameProcessor : RenameJavaMethodProcessor() {
    override fun canProcessElement(element: PsiElement): Boolean =
        super.canProcessElement(element) && element !is KtLightMethod && (element as PsiMethod).canHaveSyntheticGetter

    override fun findReferences(
        element: PsiElement,
        searchScope: SearchScope,
        searchInCommentsAndStrings: Boolean
    ): Collection<PsiReference> {
        val getters = super.findReferences(element, searchScope, searchInCommentsAndStrings)
        val setters = findSetterReferences(element, searchScope, searchInCommentsAndStrings).orEmpty()
        return (getters + setters).map {
            it.element.putUserData(RENAME_JAVA_GETTER_MARKER, true)
            it
        }
    }

    override fun prepareRenaming(element: PsiElement, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
        super.prepareRenaming(element, newName, allRenames, scope)
        prepareOtherAccessors(element as PsiMethod, newName, allRenames, scope)
    }

    override fun findCollisions(element: PsiElement, newName: String, allRenames: Map<out PsiElement, String>, result: MutableList<UsageInfo>) {
        super.findCollisions(element, newName, allRenames, result)
        replaceJavaPropertyAccesses(element as PsiMethod, newName, allRenames, result)
    }

    override fun renameElement(element: PsiElement, newName: String, usages: Array<out UsageInfo>, listener: RefactoringElementListener?) {
        super.renameElement(element, newName, renameJavaPropertyAccesses(usages), listener)
    }

    /**
     * The Kotlin writes of the property, which refer to the setter. A call of the setter by its own name, such as `bean.setCount(5)`,
     * is not one: the rename of the setter writes it, if the setter is renamed.
     */
    private fun findSetterReferences(
        element: PsiElement,
        searchScope: SearchScope,
        searchInCommentsAndStrings: Boolean
    ): Collection<PsiReference>? {
        val getter = element as? PsiMethod ?: return null
        val propertyName = getter.syntheticGetter ?: return null
        val containingClass = getter.containingClass ?: return null
        val setterName = JvmAbi.setterName(propertyName.asString())
        val restrictedToKotlinScope by lazy { searchScope.restrictToKotlinSources() }
        return containingClass
            .findMethodsByName(setterName, false)
            .filter { it.canHaveSyntheticSetter }
            .asSequence()
            .flatMap { setter ->
                super.findReferences(setter, restrictedToKotlinScope, searchInCommentsAndStrings).filter { isJavaPropertyAccess(it, setter) }
            }
            .toList()
    }
}

/**
 * Renames a Java setter. If the class has a getter of the property, the rename asks whether the getter is renamed too. Both answers keep
 * the Kotlin code valid:
 * ```
 * // Java: class Bean { int getCount() {...} void setCount(int c) {...} }
 * bean.count = bean.count + 1     // Kotlin, rename setCount to setHit
 * bean.hit = bean.hit + 1         // after, with the getter renamed to getHit
 * bean.setHit(bean.count + 1)     // after, with getCount kept
 * ```
 */
class KotlinAwareJavaSetterRenameProcessor : RenameJavaMethodProcessor() {
    /** A setter in a Java file. A method of another language, such as Groovy, or a generated one keeps the processor it had. */
    override fun canProcessElement(element: PsiElement): Boolean =
        super.canProcessElement(element) && element.isPhysical && element.language.`is`(JavaLanguage.INSTANCE) &&
        (element as PsiMethod).canHaveSyntheticSetter

    override fun prepareRenaming(element: PsiElement, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
        super.prepareRenaming(element, newName, allRenames, scope)
        prepareOtherAccessors(element as PsiMethod, newName, allRenames, scope)
    }

    override fun findCollisions(element: PsiElement, newName: String, allRenames: Map<out PsiElement, String>, result: MutableList<UsageInfo>) {
        super.findCollisions(element, newName, allRenames, result)
        replaceJavaPropertyAccesses(element as PsiMethod, newName, allRenames, result)
    }

    override fun renameElement(element: PsiElement, newName: String, usages: Array<out UsageInfo>, listener: RefactoringElementListener?) {
        super.renameElement(element, newName, renameJavaPropertyAccesses(usages), listener)
    }
}

/**
 * The rename on the ModPlan engine of the Java accessors that [KotlinAwareJavaGetterRenameProcessor] and
 * [KotlinAwareJavaSetterRenameProcessor] rename, and of the Java property that [RenameJavaSyntheticPropertyHandler] gives to the rename
 * dialog. It renames the accessors as the provider of the Java methods does, and writes the Kotlin accesses of the property:
 * - A rename that starts at a Kotlin access of the property renames the getter to the getter name of the new name, as
 *   [RenameJavaSyntheticPropertyHandler.Processor.prepareRenaming] does it. The rename dialog gives the property as a wrapper. An LSP or
 *   an MCP rename gives an accessor and the place of the access, see [ModPlanRenameOptions.START_PLACE].
 * - If the class has the other accessor of the property, the rename asks whether it is renamed too.
 * - A Kotlin access gets the new names of both accessors, so it stays valid with both answers:
 * ```
 * // Java: class Bean { int getCount() {...} void setCount(int c) {...} }
 * bean.count = bean.count + 1     // Kotlin, rename getCount to getHit
 * bean.hit = bean.hit + 1         // after, with the setter renamed to setHit
 * bean.setCount(bean.hit + 1)     // after, with setCount kept
 * ```
 */
@ApiStatus.Internal
class ModPlanKotlinAwareJavaMethodRenameProvider : ModPlanJavaMethodRenameProvider(KotlinAwareJavaGetterRenameProcessor()) {
    /**
     * A Java accessor that the legacy rename gives to the getter processor or to the setter processor, and the wrapper of a Java property
     * that the rename dialog gives for a Kotlin access. A method of another language, such as Groovy, is not owned here.
     *
     * For example, `int getCount()` is owned (the getter processor), and so is `void setCount(int count)` (the setter processor).
     * The method `void run()` is not an accessor, so the provider of the Java methods owns it.
     */
    override fun isOwner(subject: SymbolPointer): Boolean {
        val element = subject.element() ?: return false
        if (element is SyntheticPropertyWrapper) return true
        if (element !is PsiMethod || !element.language.`is`(JavaLanguage.INSTANCE)) return false
        val processor = RenamePsiElementProcessor.forElement(element)
        return processor is KotlinAwareJavaGetterRenameProcessor || processor is KotlinAwareJavaSetterRenameProcessor
    }

    /**
     * The processor that the legacy rename gives [element] to: the getter processor or the setter processor.
     *
     * For example, `int getCount()` gives [KotlinAwareJavaGetterRenameProcessor], and `void setCount(int count)` gives
     * [KotlinAwareJavaSetterRenameProcessor].
     */
    override fun findProcessor(element: PsiElement): RenamePsiElementProcessor = RenamePsiElementProcessor.forElement(element)

    /**
     * The getter of a property that the rename started at in Kotlin, see the class KDoc; else as the provider of the Java methods. The
     * rename started in Kotlin if the subject is the wrapper that the rename dialog gives, or if the option START_PLACE of the request
     * is a Kotlin access of the property of the subject.
     *
     * For example, `Bean.getCount` is renamed to `hit`:
     * ```
     * val a = bean.count   // start place in Kotlin: getCount becomes getHit
     * bean.getCount()      // start place in Java: getCount becomes hit
     * ```
     */
    override fun substituteRequest(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer, newName: String): ModPlanChain<Substitution?> {
        val property = when (val element = subject.element()) {
            is SyntheticPropertyWrapper -> element
            is PsiMethod -> ModPlanRenameOptions.findStartElement(chainBuilder.request)
                ?.let { findSyntheticProperty(it.containingFile, it.textRange.startOffset) }
                ?.takeIf { it.getter == element || it.setter == element }
            else -> null
        } ?: return super.substituteRequest(chainBuilder, subject, newName)
        return substituteJavaProperty(chainBuilder, property.getter, newName)
    }

    /**
     * The substitution of a rename of the Java property of [getter] that started in Kotlin: the getter gets the getter name of [newName].
     * If the request substitutes, the question about the base method comes first, as in
     * [RenameJavaSyntheticPropertyHandler.Processor.substituteElementToRename]. Then the base method gets the name.
     * ```
     * // Java: interface HasCount { int getCount(); }  class Bean implements HasCount { ... }
     * bean.count   // Kotlin, rename `count` to `hit`: HasCount.getCount, or Bean.getCount, is renamed to getHit
     * ```
     */
    private fun substituteJavaProperty(chainBuilder: ModPlanChainBuilder, getter: PsiMethod, newName: String): ModPlanChain<Substitution?> {
        val substitutes = chainBuilder.request.optionValues().get(ModPlanRenameOptions.SUBSTITUTE_TARGET)
        val getterPointer = SymbolPointer.of(getter)
        // The question about the base method, if the request substitutes, as the provider of the Java methods asks it. A method that
        // overrides nothing has none.
        //   Bean.getCount overrides HasCount.getCount  -> the question
        //   HasCount.getCount                          -> no question
        val questions = if (substitutes) {
            listOfNotNull(RenameJavaMethodProcessor.baseMethodQuestion(getterPointer, getter))
        } else {
            emptyList()
        }
        // The getter gets the getter name of the new name.
        //   count renamed to hit  -> getHit
        val getterName = JvmAbi.getterName(newName)
        return chainBuilder.askAll(questions) { afterBase ->
            val currentGetter = getterPointer.element() as? PsiMethod ?: return@askAll afterBase.passValue(null)
            // The answer decides: the base method, or the getter itself.
            //   the answer yes  -> HasCount.getCount
            //   the answer no   -> Bean.getCount
            val target = if (substitutes) {
                val renameBase = afterBase.request.optionValues().get(ModPlanJavaRenameOptions.RENAME_BASE_METHOD)
                RenameJavaMethodProcessor.substituteElementToRename(currentGetter, null, false, renameBase)
            } else {
                currentGetter
            } ?: return@askAll afterBase.passValue(null)
            afterBase.passValue(Substitution(if (target == currentGetter) getterPointer else SymbolPointer.of(target), getterName))
        }
    }

    /**
     * As the provider of the Java methods, then the question whether the other accessor of the property is renamed too.
     *
     * For example, `Bean.getCount` is renamed to `getHit`, and `Bean implements HasCount`: the Java provider adds the base method, and
     * the answer yes to the question adds the setter:
     * ```
     * // Java: interface HasCount { int getCount(); }  class Bean implements HasCount { getCount(), setCount(int) }
     * // the answer yes: HasCount.getCount and Bean.getCount get getHit, and Bean.setCount gets setHit
     * ```
     */
    override fun prepare(
        chainBuilder: ModPlanChainBuilder,
        subject: SymbolPointer,
        owner: ModPlanRenameProvider,
        elementsForRename: ElementsForRename,
    ): ModPlanChain<ElementsForRename> =
        super.prepare(chainBuilder, subject, owner, elementsForRename).andThen { afterJava, prepared ->
            askOtherAccessorQuestion(afterJava, subject, owner, prepared)
        }

    /**
     * The question whether the other accessor of the property is renamed too, and the other accessor if it is. The steps:
     * 1. only the owner of the subject asks, for a new name that is an accessor name of the same kind, and if the class has the other
     *    accessor;
     * 2. no question if no Kotlin code reads or writes the property, as the answer would change no Kotlin code;
     * 3. the answer yes adds the other accessors, with what is renamed with them. The answer no leaves them.
     *
     * For example, `Bean.getCount` is renamed to `getHit`, and `Bean` has `setCount`: the question is "Rename setCount() as well".
     * ```
     * bean.count = a + 1    // Kotlin, rename getCount to getHit
     * bean.hit = a + 1      // after, the answer yes: setCount becomes setHit
     * bean.setCount(a + 1)  // after, the answer no: setCount stays
     * ```
     */
    private fun askOtherAccessorQuestion(
        chainBuilder: ModPlanChainBuilder,
        subject: SymbolPointer,
        owner: ModPlanRenameProvider,
        elementsForRename: ElementsForRename,
    ): ModPlanChain<ElementsForRename> {
        val accessor = subject.element() as? PsiMethod
        val newName = elementsForRename.newNameOf(subject)
        // Every provider is asked to prepare the subject: only its owner asks the question.
        if (accessor == null || newName == null || owner !== this) return chainBuilder.passValue(elementsForRename)
        // The renamed methods and the overriders of the accessor: the other accessors are looked up in their classes.
        //   HasCount.getCount renamed, Bean.getCount overrides it  -> Bean.setCount is found, HasCount has no setter
        val renamedMethods = elementsForRename.subjects().mapNotNull { it.element() } + OverridingMethodsSearch.search(accessor).findAll()
        // No other accessor, or a new name that is not an accessor name of the same kind: no question.
        //   getCount -> hit                        -> no other accessor, no question
        //   getCount -> getHit, Bean has setCount  -> Bean.setCount is the other accessor
        val otherAccessors = findOtherAccessors(accessor, newName, renamedMethods)
        if (otherAccessors.isEmpty()) return chainBuilder.passValue(elementsForRename)
        val accessors = findPropertyAccessors(accessor, renamedMethods, otherAccessors.keys)
        // No Kotlin code reads or writes the property: the answer would change no Kotlin code, so the rename does not ask.
        if (!hasKotlinPropertyAccess(accessors, PsiSearchHelper.getInstance(accessor.project).getUseScope(accessor))) {
            return chainBuilder.passValue(elementsForRename)
        }
        val otherPointers = otherAccessors.map { (otherAccessor, otherName) -> SymbolPointer.of(otherAccessor) to otherName }
        val question = ModPlanKotlinPropertyRenameProvider.OtherAccessorQuestion(otherAccessors.keys.first().name)
        return chainBuilder.askAll(listOf(question)) { afterQuestion ->
            // The answer no leaves the other accessors. The Kotlin accesses get the names of both accessors, see createReferenceEdits.
            //   the answer no   -> bean.count = a + 1 becomes bean.setCount(a + 1)
            //   the answer yes  -> bean.count = a + 1 becomes bean.hit = a + 1
            if (!afterQuestion.request.optionValues().get(ModPlanKotlinRenameOptions.RENAME_OTHER_ACCESSOR)) {
                return@askAll afterQuestion.passValue(elementsForRename)
            }
            // The answer yes: each other accessor is renamed with what the Java provider renames with it, as `addOtherAccessors` adds them.
            var result = elementsForRename
            for ((pointer, otherName) in otherPointers) {
                val otherAccessor = pointer.element() as? PsiMethod ?: continue
                val renamed = LinkedHashMap<PsiElement, String>()
                addOtherAccessors(mapOf(otherAccessor to otherName), renamed, PsiSearchHelper.getInstance(otherAccessor.project).getUseScope(otherAccessor))
                for ((element, elementName) in renamed) {
                    result = result.plus(SymbolPointer.of(element), elementName)
                }
            }
            afterQuestion.passValue(result)
        }
    }

    /**
     * The usages of the provider of the Java methods. A Kotlin write such as `bean.count++` refers to the getter and to the setter, so the
     * search finds it twice, and only the first usage stays.
     *
     * For example, `getCount` is renamed. The search of the getter adds the Kotlin writes of the property, which refer to the setter,
     * see `findReferences` of the processor, so `bean.count++` comes twice: the getter and the setter at `count`. The result keeps the
     * first one.
     */
    override fun findUsagesOf(element: PsiElement, newName: String, request: ModPlanRequest, renamed: MutableMap<PsiElement, String>): List<UsageInfo> {
        val usages = super.findUsagesOf(element, newName, request, renamed)
        val accessor = element as? PsiMethod ?: return usages
        val accesses = HashSet<PsiElement>()
        // Only a Kotlin access of the property is counted: a call of the accessor by its own name is not an access.
        //   bean.count++     -> twice at count: the first stays
        //   bean.getCount()  -> once, not an access: stays
        return usages.filter { usage ->
            val reference = usage.reference
            reference == null || !isJavaPropertyAccess(reference, accessor) || accesses.add(reference.element)
        }
    }

    /**
     * The edits of the provider of the Java methods for every reference but the Kotlin accesses of the property. This provider writes these
     * accesses with the new names of both accessors, see [KtReferenceMutateServiceBase.renameJavaPropertyAccess].
     *
     * For example, `getCount` is renamed to `getHit`, and `setCount` keeps its name:
     * ```
     * val a = bean.count        // after: val a = bean.hit
     * bean.count = a + 1        // after: bean.setCount(a + 1)
     * bean.getCount()           // after: bean.getHit()
     * bean.setCount(5)          // after: no change
     * ```
     */
    override fun createReferenceEdits(
        element: PsiElement,
        newName: String,
        references: List<UsageInfo>,
        renamed: MutableMap<PsiElement, String>,
    ): List<ModPlanEdit>? {
        val accessor = element as? PsiMethod ?: return super.createReferenceEdits(element, newName, references, renamed)
        // The Kotlin accesses of the property are written here, the other references by the provider of the Java methods.
        //   bean.count = a + 1  -> an access, written here
        //   bean.getCount()     -> a call by name, written by the Java provider
        val (accesses, otherReferences) = references.partition { usage -> usage.reference?.let { isJavaPropertyAccess(it, accessor) } == true }
        val otherEdits = super.createReferenceEdits(element, newName, otherReferences, renamed) ?: return null
        if (accesses.isEmpty()) return otherEdits
        // The names of both accessors, so that the access is valid with the answer yes and with the answer no. Null keeps the name.
        //   getCount -> getHit, setCount kept       -> (getHit, null)
        //   getCount -> getHit, setCount -> setHit  -> (getHit, setHit)
        val (newGetterName, newSetterName) = findAccessorNames(accessor, newName, renamed)
        val mutateService = ApplicationManager.getApplication().getService(KtReferenceMutateService::class.java) as KtReferenceMutateServiceBase
        val accessEdits = ModPlanRenameEditsUtil.createReferenceEdits(accesses) { reference ->
            with(mutateService) { (reference as KtReference).renameJavaPropertyAccess(newGetterName, newSetterName) }
        } ?: return null
        return otherEdits + accessEdits
    }
}

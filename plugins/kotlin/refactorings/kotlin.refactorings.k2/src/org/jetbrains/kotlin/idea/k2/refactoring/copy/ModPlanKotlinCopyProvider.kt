// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.copy

import com.intellij.modcommand.FutureVirtualFile
import com.intellij.model.SymbolPointer
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.ResolveScopeManager
import com.intellij.psi.impl.source.PostprocessReformattingAspect
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.PsiSearchScopeUtil
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.copy.ModPlanJavaCopyProvider
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanConflicts
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanQuestion.Form
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider.Copy
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider.Target
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.fileClasses.javaFileFacadeFqName
import org.jetbrains.kotlin.idea.base.util.quoteIfNeeded
import org.jetbrains.kotlin.idea.core.getFqNameWithImplicitPrefix
import org.jetbrains.kotlin.idea.core.packageMatchesDirectoryOrImplicit
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.usages.K2MoveRenameUsageInfo
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.usages.K2MoveRenameUsageInfo.Companion.internalUsageElements
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.usages.K2MoveRenameUsageInfo.Companion.markInternalUsages
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.usages.K2MoveRenameUsageInfo.Companion.unMarkAllUsages
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.usages.K2MoveRenameUsageInfo.Companion.updatableUsageInfo
import org.jetbrains.kotlin.idea.refactoring.copy.CopyKotlinDeclarationDialog
import org.jetbrains.kotlin.idea.refactoring.copy.copyCommandName
import org.jetbrains.kotlin.idea.refactoring.copy.getCopyableElement
import org.jetbrains.kotlin.load.kotlin.PackagePartClassUtils
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.resolve.ImportPath

/**
 * The copy of Kotlin files and top-level declarations on the ModPlan engine. The text of the copy is built in a non-physical file, as
 * [CopyKotlinDeclarationsHandler] builds it in the physical one: a whole file, or a file with the copied declarations only.
 *
 * The steps of the text are the ones of [CopyKotlinDeclarationsHandler]: [collectInternalUsageConflicts], [updateCopiedFile] and
 * [copyDeclarations]; a Java class of another copy is [ModPlanJavaCopyProvider.createCopyOfClass]. Written again: the rename of the single
 * declaration, since the legacy one searches out of the write action; the package of a directory that the engine creates; the references
 * to the other copies of the run, since these copies are in no index, and the legacy ones are physical.
 *
 * Declarations copied onto an existing Kotlin file are appended to it if the user chooses so, see [canAppendTo], as in the legacy copy.
 *
 * Known differences from the legacy copy: a copy onto an existing file is skipped unless the user chooses the append or the overwrite,
 * the legacy copy appends in tests; for an appended copy, [redirectImportsToCopies] and [unqualifyCopiedJavaReferences] also edit the old
 * text of the file, the legacy copy edits only the copied declarations; K1 files are not copied.
 */
@ApiStatus.Experimental
internal class ModPlanKotlinCopyProvider : ModPlanCopyProvider {
    override fun isOwner(file: PsiFile): Boolean = file is KtFile && !file.isCompiled

    /**
     * The dialog of the legacy copy of one declaration, if the copy starts in a source root; a file asks the question of the files.
     */
    override fun prepareRequest(chainBuilder: ModPlanChainBuilder): ModPlanChain<Target?> {
        val declaration = chainBuilder.request.subjects().singleOrNull()?.element()?.getCopyableElement() as? KtNamedDeclaration
                          ?: return ModPlanCopyRefactoring.askTarget(chainBuilder)
        val initialDirectory = ModPlanJavaCopyProvider.findInitialDirectory(declaration.containingFile, chainBuilder.request.optionValues())
        if (initialDirectory == null || ProjectFileIndex.getInstance(declaration.project).getSourceRootForFile(initialDirectory) == null) {
            return ModPlanCopyRefactoring.askTarget(chainBuilder)
        }
        val question = CopyDeclarationQuestion(SymbolPointer.of(declaration), initialDirectory.url)
        val project = chainBuilder.request.project()
        return chainBuilder.ask(question) { answered ->
            answered.passValue(ModPlanJavaCopyProvider.findAnsweredTarget(project, answered.request.optionValues()))
        }
    }

    /**
     * @return the qualified name of each copied declaration, mapped to its qualified name in the copy. The engine gives this map to the
     * other copies of the run, so they can point to the new names. A whole file also maps its facade class, which Java code calls.
     *
     * For example, `foo/test.kt` with `class A` and `fun f()` is copied as a file to `bar`:
     * ```
     * foo.A      -> bar.A
     * foo.f      -> bar.f
     * foo.TestKt -> bar.TestKt   // the facade of the file
     * ```
     * `class A` of a file, copied to `bar/X.kt` with the new name `X`, gives `foo.A -> bar.X`.
     */
    override fun getCopiedQualifiedNames(copy: Copy): Map<String, String> {
        val originalFile = copy.original.element as? KtFile ?: return emptyMap()
        val explicitDeclarations = findRequestedDeclarations(copy) ?: return emptyMap()
        val isWholeFile = isWholeFileCopy(originalFile, explicitDeclarations)
        val newPackage = getPackageOfCopy(originalFile, copy, isWholeFile)
        val newQualifiedNames = LinkedHashMap<String, String>()
        val copiedDeclarations = explicitDeclarations.ifEmpty { originalFile.declarations.filterIsInstance<KtNamedDeclaration>() }
        for (declaration in copiedDeclarations) {
            val qualifiedName = declaration.fqName?.asString() ?: continue
            val newName = copy.newName?.takeIf { explicitDeclarations.size == 1 } ?: declaration.name ?: continue
            newQualifiedNames[qualifiedName] = StringUtil.getQualifiedName(newPackage, newName)
        }
        if (isWholeFile && copiedDeclarations.any { it is KtNamedFunction || it is KtProperty }) {
            val facadeName = originalFile.javaFileFacadeFqName
            val newFacadeName = if (copy.target.name == originalFile.name) {
                facadeName.shortName().asString()
            }
            else {
                PackagePartClassUtils.getFilePartShortName(copy.target.name)
            }
            newQualifiedNames[facadeName.asString()] = StringUtil.getQualifiedName(newPackage, newFacadeName)
        }
        return newQualifiedNames
    }

    /**
     * As in the legacy copy, the declarations that are not their whole file can be appended to an existing Kotlin file. The copy of a whole
     * file goes onto an existing file only as its overwrite; the legacy one fails there.
     *
     * For example, `class A` of `foo/test.kt`, which has `class B` too, is copied to `bar`, where `bar/test.kt` exists: the user is asked
     * to append or to overwrite. The whole file `foo/test.kt` copied there can only overwrite `bar/test.kt`.
     */
    override fun canAppendTo(copy: Copy): Boolean {
        if (copy.target is FutureVirtualFile) return false
        val originalFile = copy.original.element as? KtFile ?: return false
        val declarations = findRequestedDeclarations(copy) ?: return false
        if (isWholeFileCopy(originalFile, declarations)) return false
        return originalFile.manager.findFile(copy.target) is KtFile
    }

    override fun analyze(
        chainBuilder: ModPlanChainBuilder,
        copy: Copy,
        newQualifiedNames: Map<String, String>,
    ): ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> {
        return chainBuilder.finish { analyzeCopy(copy, newQualifiedNames) }
    }
    private fun analyzeCopy(copy: Copy, newQualifiedNames: Map<String, String>): ModPlanAnalysisResult {
        val refused = ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
        val originalFile = copy.original.element as? KtFile ?: return refused
        val declarations = findRequestedDeclarations(copy) ?: return refused
        val isWholeFile = isWholeFileCopy(originalFile, declarations)
        val newPackage = getPackageOfCopy(originalFile, copy, isWholeFile)
        val ownQualifiedNames = getCopiedQualifiedNames(copy).keys
        val otherNewQualifiedNames = newQualifiedNames.filterKeys { it !in ownQualifiedNames }
        val otherCopiedClasses = collectJavaClassesOfOtherCopies(originalFile.project, otherNewQualifiedNames)
        val newName = copy.newName.takeIf { declarations.isNotEmpty() }
        val markedElements: List<KtElement> = declarations.ifEmpty { listOf(originalFile) }
        // The usages inside the copied code are marked, so the retargeting of the copy can find them. The marks stay on the original PSI,
        // so they are removed in `finally`, also after a refusal.
        markedElements.forEach(::markInternalUsages)
        try {
            val targetDirectory = findNearestExistingDirectory(originalFile.project, copy.target.parent)
            val conflicts = collectCopyConflicts(declarations, newPackage, targetDirectory)
            // As the physical copy of the legacy copy, the copy resolves in the module of its directory.
            val context = targetDirectory ?: originalFile
            if (targetDirectory != null) {
                // The resolve scope says what the copy sees. The search scope of the request says where to search the usages, and the
                // copy searches none out of the copied code.
                val targetScope = ResolveScopeManager.getInstance(originalFile.project).getResolveScope(targetDirectory)
                unmarkUsagesOutOfTargetScope(markedElements, otherCopiedClasses.keys, targetScope)
            }
            // An appended copy goes after the text of the existing file of the target.
            val appendedFile = if (copy.isAppendedToTarget) {
                originalFile.manager.findFile(copy.target) as? KtFile ?: return refused
            }
            else {
                null
            }
            // A whole file is the text of the original with a new package; declarations are added to a new or an appended file.
            //   foo/test.kt with class A only, copy A            -> the whole file is copied
            //   foo/test.kt with class A and class Other, copy A -> a new file with A only
            val text = if (isWholeFile) {
                buildWholeFileCopyText(originalFile, context, newPackage, newName, otherNewQualifiedNames)
            }
            else {
                buildDeclarationsCopyText(
                    context, declarations, copy.target.name, newPackage, appendedFile, newName, otherCopiedClasses, otherNewQualifiedNames,
                )
            }
            val edit = copy.writeText(text) ?: return refused
            return ModPlanAnalysisResult.Found(listOf(edit), conflicts)
        }
        finally {
            markedElements.forEach(::unMarkAllUsages)
        }
    }

    /**
     * The copy is not physical, so its resolve scope is not the one of the target module. As in the physical copy of the legacy copy,
     * where [org.jetbrains.kotlin.idea.k2.refactoring.K2ReferenceMutateService.bindToFqName] does not bind a reference to a declaration
     * out of the resolve scope, a reference of [markedElements] to a declaration that [targetScope] does not see stays as it is written.
     * The declarations of [markedElements] and [copiedClasses] get copies, so the references to them are kept.
     *
     * For example, the module `B` does not depend on the module `A`, and the class `A` of `foo/test.kt` in `A` is copied to `bar` in `B`:
     * ```
     * package foo
     *
     * class A {
     *     val b: B = B() // foo.B, which is not copied
     * }
     * ```
     * The copy keeps `val b: B = B()` with no `import foo.B`, as the legacy copy does, and the conflict "Class foo.B, referenced in property
     * A.b, will not be accessible in module B" is reported. A copy into a module that sees `foo.B` imports it.
     */
    private fun unmarkUsagesOutOfTargetScope(
        markedElements: List<KtElement>,
        copiedClasses: Collection<PsiClass>,
        targetScope: GlobalSearchScope,
    ) {
        val copiedElements = markedElements + copiedClasses
        for (usageElement in markedElements.flatMap { it.internalUsageElements() }) {
            val referencedElement = (usageElement.updatableUsageInfo as? K2MoveRenameUsageInfo.Source)?.referencedElement ?: continue
            // A usage of a copied declaration is kept: `val a: A = A()` in the copy of `A` points to the copy.
            if (copiedElements.any { PsiTreeUtil.isAncestor(it, referencedElement, false) }) continue
            // As K2ReferenceMutateService.bindToFqName, which does not retarget a reference to an element out of its resolve scope
            if (!PsiSearchScopeUtil.isInScope(targetScope, referencedElement)) {
                usageElement.updatableUsageInfo = null
            }
        }
    }

    /**
     * @return the copied declarations that the request names; empty if it copies the whole file, also for an element out of the top-level
     * declarations, such as the white space at the caret, as the legacy copy takes it with [getCopyableElement]; null if one of them is gone
     *
     * For example, in a file with `class CopyFile1` and `class CopyFile2`, the white space between the classes is the subject: the whole
     * file is copied, so the result is empty.
     */
    private fun findRequestedDeclarations(copy: Copy): List<KtNamedDeclaration>? {
        val declarations = ArrayList<KtNamedDeclaration>()
        for (pointer in copy.declarations) {
            when (val copyableElement = pointer.element()?.getCopyableElement()) {
                is KtNamedDeclaration -> declarations.add(copyableElement)
                is KtFile -> return emptyList()
                else -> return null
            }
        }
        return declarations.distinct()
    }

    /**
     * As the legacy copy: the declaration that is alone in its file is copied with the file, then renamed.
     *
     * For example, `foo/test.kt` has `class A` and `class Other`: copying `A` makes a file with `A` only. If `A` is the only declaration,
     * the whole file is copied.
     */
    private fun isWholeFileCopy(originalFile: KtFile, declarations: List<KtNamedDeclaration>): Boolean {
        return declarations.isEmpty() || declarations.size == 1 && originalFile.declarations.singleOrNull() == declarations.single()
    }

    /**
     * @return the package of the copy: the one of the appended file; the one of the target directory; the original one for a file that
     * does not match its directory
     */
    private fun getPackageOfCopy(originalFile: KtFile, copy: Copy, isWholeFile: Boolean): String {
        if (copy.isAppendedToTarget) {
            val appendedFile = originalFile.manager.findFile(copy.target) as? KtFile
            if (appendedFile != null) return appendedFile.packageFqName.asString()
        }
        val originalPackage = originalFile.packageFqName.asString()
        if (isWholeFile && !originalFile.packageMatchesDirectoryOrImplicit()) return originalPackage
        return findPackageOfDirectory(originalFile.project, copy.target.parent) ?: originalPackage
    }

    /**
     * @return the package of [directory] with the implicit package prefix, as the legacy copy takes it; also of a directory that the copy
     * creates; null out of a source root
     */
    private fun findPackageOfDirectory(project: Project, directory: VirtualFile): String? {
        if (directory is FutureVirtualFile) {
            val parentPackage = findPackageOfDirectory(project, directory.parent) ?: return null
            return StringUtil.getQualifiedName(parentPackage, directory.name)
        }
        return PsiManager.getInstance(project).findDirectory(directory)?.getFqNameWithImplicitPrefix()?.asString()
    }

    /** @return [targetDirectory], or its nearest parent if the copy creates it */
    private fun findNearestExistingDirectory(project: Project, targetDirectory: VirtualFile): PsiDirectory? {
        var existingDirectory = targetDirectory
        while (existingDirectory is FutureVirtualFile) {
            existingDirectory = existingDirectory.parent
        }
        return PsiManager.getInstance(project).findDirectory(existingDirectory)
    }

    private fun collectCopyConflicts(
        declarations: List<KtNamedDeclaration>,
        newPackage: String,
        directory: PsiDirectory?,
    ): ModPlanConflicts {
        if (declarations.isEmpty() || directory == null) return ModPlanConflicts.EMPTY
        val messages = collectInternalUsageConflicts(declarations, declarations, FqName(newPackage), directory)
        val conflicts = ModPlanConflicts.builder()
        for ([element, elementMessages] in messages.entrySet()) {
            elementMessages.forEach { conflicts.broken(element, it) }
        }
        return conflicts.build()
    }

    /**
     * The copies of the Java classes that other copies of the run make, by the original class. The copy of a class is in no index, so the
     * reference of this copy to it cannot resolve to it. A Kotlin declaration of another copy is reached by its import, see
     * [redirectImportsToCopies].
     *
     * For example, `foo/J.java` is copied with a declaration of `foo/test.kt` to `bar`: the other new names are `foo.J -> bar.J`, and the
     * result maps the class `J` to `bar.J`. A Kotlin class is not in the result.
     */
    private fun collectJavaClassesOfOtherCopies(project: Project, otherNewQualifiedNames: Map<String, String>): Map<PsiClass, String> {
        val copiedClasses = LinkedHashMap<PsiClass, String>()
        for ([qualifiedName, newQualifiedName] in otherNewQualifiedNames) {
            val originalClass = JavaPsiFacade.getInstance(project).findClass(qualifiedName, GlobalSearchScope.allScope(project)) ?: continue
            if (originalClass !is KtLightClass) copiedClasses[originalClass] = newQualifiedName
        }
        return copiedClasses
    }

    private fun buildDeclarationsCopyText(
        context: PsiElement,
        originals: List<KtNamedDeclaration>,
        targetFileName: String,
        targetPackage: String,
        appendedFile: KtFile?,
        newName: String?,
        otherCopiedClasses: Map<PsiClass, String>,
        otherNewQualifiedNames: Map<String, String>,
    ): String {
        val psiFactory = KtPsiFactory.contextual(context, markGenerated = false)
        // As the legacy copy appends, the declarations go after the text of the existing file, whose package stays.
        val initialText = when {
            appendedFile != null -> appendedFile.text
            targetPackage.isEmpty() -> ""
            else -> "package ${FqName(targetPackage).quoteIfNeeded().asString()}\n\n"
        }
        val targetFile = psiFactory.createFile(targetFileName, initialText)
        runWithPostponedFormatting(targetFile) {
            // The order matters: the copies of the Java classes first, so the retargeting of `copyDeclarations` can point to them;
            // the qualifiers that the retargeting writes for them are removed last.
            val javaCopies = HashMap<PsiElement, PsiElement>()
            otherCopiedClasses.forEach { [originalClass, newQualifiedName] ->
                ModPlanJavaCopyProvider.createCopyOfClass(originalClass, newQualifiedName)?.let { javaCopies[originalClass] = it }
            }
            val copiedDeclarations = copyDeclarations(originals, targetFile, javaCopies)
            redirectImportsToCopies(targetFile, otherNewQualifiedNames)
            renameDeclaration(copiedDeclarations.singleOrNull(), newName)
            unqualifyCopiedJavaReferences(targetFile, otherCopiedClasses.values)
        }
        return targetFile.text
    }

    private fun buildWholeFileCopyText(
        originalFile: KtFile,
        context: PsiElement,
        targetPackage: String,
        newName: String?,
        otherNewQualifiedNames: Map<String, String>,
    ): String {
        val psiFactory = KtPsiFactory.contextual(context, markGenerated = false)
        val fileCopy = psiFactory.createFile(originalFile.name, originalFile.text)
        runWithPostponedFormatting(fileCopy) {
            updateCopiedFile(originalFile, fileCopy, FqName(targetPackage))
            redirectImportsToCopies(fileCopy, otherNewQualifiedNames)
            renameDeclaration(fileCopy.declarations.singleOrNull() as? KtNamedDeclaration, newName)
        }
        return fileCopy.text
    }

    /**
     * Renames the copied declaration and its references inside its own text. The legacy rename searches out of the write action, so this
     * searches in the declaration only.
     *
     * For example, `class A { val a: A = A(); val b: B = B() }` is copied to `foo` with the new name `X`:
     * `class X { val a: X = X(); val b: B = B() }`.
     */
    private fun renameDeclaration(renamedDeclaration: KtNamedDeclaration?, newName: String?) {
        if (renamedDeclaration == null || newName == null || newName == renamedDeclaration.name) return
        val selfReferences = ReferencesSearch.search(renamedDeclaration, LocalSearchScope(renamedDeclaration)).findAll()
        selfReferences.forEach { it.handleElementRename(newName) }
        renamedDeclaration.setName(newName)
    }

    /** Runs [edits] with the postponed formatting of [file], as a command formats a physical file. */
    private fun runWithPostponedFormatting(file: KtFile, edits: () -> Unit) {
        val aspect = PostprocessReformattingAspect.getInstance(file.project)
        aspect.forcePostprocessFormatInside(file) { aspect.postponeFormattingInside(Computable { edits() }) }
    }

    /**
     * The imports of the originals of what the other copies of the run copy point to the copies. The retargeting imports an original that
     * is in the old package of the file; the copy is in no index, so the shortener cannot do it.
     *
     * For example, `foo/Foo.kt` and `other/User.kt` are copied to `bar`. `User` has `import foo.Foo`, and `foo.Foo` becomes `bar.Foo`,
     * which is of the package of the copy, so the import is deleted:
     * ```
     * // foo/Foo.kt
     * package foo
     *
     * class Foo
     *
     * // other/User.kt, before
     * package other
     *
     * import foo.Foo
     *
     * class User(val foo: Foo)
     *
     * // bar/User.kt, after
     * package bar
     *
     * class User(val foo: Foo)   // no import foo.Foo
     * ```
     */
    private fun redirectImportsToCopies(file: KtFile, otherNewQualifiedNames: Map<String, String>) {
        val psiFactory = KtPsiFactory(file.project)
        for ([qualifiedName, newQualifiedName] in otherNewQualifiedNames) {
            val newFqName = FqName(newQualifiedName)
            for (importDirective in file.importDirectives.filter { it.importedFqName == FqName(qualifiedName) }) {
                // The copy is in the package of the file: the import is not needed. In another package, the import points to the copy.
                if (newFqName.parent() == file.packageFqName) {
                    importDirective.delete()
                }
                else {
                    importDirective.replace(psiFactory.createImportDirective(ImportPath(newFqName, false)))
                }
            }
        }
    }

    /**
     * The copy of a Java class is in no index, so the shortener keeps a reference to it qualified. Removes the qualifier by text, and
     * imports the class when it is in another package.
     *
     * For example, `class A { val j: J = J() }` of `foo` is copied to `bar` together with the Java class `foo.J`. The retargeting writes
     * `val j: bar.J = bar.J()`, and this function makes it `val j: J = J()`. A member of the class
     * is the same: `val c = bar.J.CONST` becomes `val c = J.CONST`.
     */
    private fun unqualifyCopiedJavaReferences(file: KtFile, newQualifiedNames: Collection<String>) {
        for (newQualifiedName in newQualifiedNames) {
            val fqName = FqName(newQualifiedName)
            val packageText = fqName.parent().asString()
            val shortName = fqName.shortName().asString()
            var qualifiedReferenceFound = false
            // A type: `bar.J` of `val j: bar.J`
            for (userType in file.collectDescendantsOfType<KtUserType>()) {
                if (userType.referencedName == shortName && userType.qualifier?.text == packageText) {
                    val unqualifiedType = KtPsiFactory(file.project).createType(userType.text.removePrefix("$packageText.")).typeElement!!
                    userType.replace(unqualifiedType)
                    qualifiedReferenceFound = true
                }
            }
            // An expression: `bar.J()` or the receiver `bar.J` of `bar.J.CONST`
            for (expression in file.collectDescendantsOfType<KtDotQualifiedExpression>()) {
                val selector = expression.selectorExpression
                val calleeName = ((selector as? KtCallExpression)?.calleeExpression ?: selector) as? KtSimpleNameExpression
                val isQualifiedByPackage = expression.isValid && expression.receiverExpression.text == packageText
                if (isQualifiedByPackage && calleeName?.getReferencedName() == shortName) {
                    expression.replace(selector!!)
                    qualifiedReferenceFound = true
                }
            }
            // A class of another package than the file needs an import: `import bar.J` in a file of another package.
            if (qualifiedReferenceFound && packageText != file.packageFqName.asString()) {
                file.importList?.add(KtPsiFactory(file.project).createImportDirective(ImportPath(fqName, false)))
            }
        }
    }

    /**
     * The dialog of the legacy copy of one declaration. The answer is [ModPlanCopyOptions.TARGET_PATH], the URL of the directory of the
     * chosen package in the chosen source root, with [ModPlanCopyOptions.NEW_NAME] and [ModPlanCopyOptions.OPEN_IN_EDITOR].
     */
    private class CopyDeclarationQuestion(
        private val declaration: SymbolPointer,
        private val initialDirectoryUrl: String,
    ) : ModPlanQuestion.Custom {
        override fun options(): List<ModPlanOption<*>> {
            return listOf(
                ModPlanCopyOptions.TARGET_PATH,
                ModPlanCopyOptions.NEW_NAME,
                ModPlanCopyOptions.OPEN_IN_EDITOR,
            )
        }

        override fun isAnswered(currentValues: ModPlanOptionValues): Boolean {
            return currentValues.has(ModPlanCopyOptions.TARGET_PATH)
        }

        @RequiresEdt
        override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues? {
            val copiedDeclaration = declaration.element() as? KtNamedDeclaration ?: return null
            val initialDirectory = VirtualFileManager.getInstance().findFileByUrl(initialDirectoryUrl)
                ?.let { PsiManager.getInstance(project).findDirectory(it) } ?: return null
            val dialog = CopyKotlinDeclarationDialog(copiedDeclaration, initialDirectory, project)
            dialog.title = copyCommandName
            if (!dialog.showAndGet()) return null
            val sourceRoot = dialog.targetSourceRoot ?: return null
            val targetPackage = dialog.targetDirectory?.targetPackage?.qualifiedName ?: return null
            val targetUrl = ModPlanJavaCopyProvider.findPackageDirectoryUrl(project, sourceRoot, targetPackage) ?: return null
            return currentValues
                .with(ModPlanCopyOptions.TARGET_PATH, targetUrl)
                .with(ModPlanCopyOptions.NEW_NAME, dialog.newName)
                .with(ModPlanCopyOptions.OPEN_IN_EDITOR, dialog.openInEditor)
        }

        override fun fallback(): Form = ModPlanJavaCopyProvider.createFallbackForm(declaration, initialDirectoryUrl)
    }
}


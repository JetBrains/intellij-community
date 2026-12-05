// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.rename.ModPlanRenameEditsUtil
import org.jetbrains.kotlin.asJava.classes.KtLightClassForFacade
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.asJava.propertyNameByAccessor
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.fileClasses.JvmFileClassUtil
import org.jetbrains.kotlin.idea.refactoring.rename.RenameLightElementsHelper.findFacadeFileRename
import org.jetbrains.kotlin.idea.refactoring.rename.RenameLightElementsHelper.findLightMethodRename
import org.jetbrains.kotlin.load.kotlin.PackagePartClassUtils
import org.jetbrains.kotlin.name.JvmStandardClassIds
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.siblings

internal object RenameLightElementsHelper {
    /**
     * What [renameLightMethod] and [createLightMethodEdit] write, decided on the code before the write. The ModPlan engine writes on
     * copies, and a light method has no copy.
     * ```
     * @JvmName("foo") fun first() = 1   // Java renames the light method foo
     * // to bar, ReplaceJvmName
     * @JvmName("bar") fun first() = 1
     * // to first, DeleteJvmName
     * fun first() = 1
     * ```
     * [LightMethodRename.RenameOrigin] is the case with no `@JvmName`: Java renames the light method `foo` of `fun foo() = 1` to `bar`,
     * and the declaration becomes `fun bar() = 1`.
     */
    private sealed interface LightMethodRename {
        /** The [JvmName] annotation goes, as the declaration has the new name. */
        class DeleteJvmName(val annotation: PsiElement) : LightMethodRename

        /** The name of the [JvmName] annotation becomes [name]. */
        class ReplaceJvmName(val nameExpression: KtStringTemplateExpression, val name: String) : LightMethodRename

        /** The declaration gets [name]. */
        class RenameOrigin(val origin: PsiNamedElement, val name: String) : LightMethodRename
    }

    /**
     * Decides what the rename of [lightMethod] to [name] writes. The cases, in this order:
     * 1. the new name is the name of the declaration: the `@JvmName` goes, if there is one, as the name needs no annotation;
     * 2. the declaration has `@JvmName` or `@JvmExposeBoxed` with a name: the name in the annotation changes;
     * 3. else the declaration is renamed.
     *
     * For example, Java renames the light method `foo` of `@JvmName("foo") fun first() = 1`:
     * ```
     * foo -> first   // case 1: fun first() = 1
     * foo -> bar     // case 2: @JvmName("bar") fun first() = 1
     * ```
     *
     * @return what the rename of [lightMethod] to [name] writes; null if nothing. See [LightMethodRename].
     */
    private fun findLightMethodRename(lightMethod: KtLightMethod, name: String): LightMethodRename? {
        val jvmNameAnnotation = lightMethod.modifierList.findAnnotation(JvmStandardClassIds.JVM_NAME.asString())
        // A mangled light method: the declaration has the new name without the suffix of the module, if the new name has one.
        val demangledName =
            (if (lightMethod.isMangled) KotlinRenameRefactoringSupport.getInstance().demangleInternalName(name) else null) ?: name
        // A light accessor of a property: the declaration gets the name of the property.
        //   the light getter getFirst of the property first, new name getSecond  -> second
        val newNameForOrigin = propertyNameByAccessor(demangledName, lightMethod) ?: demangledName
        // The new name is the name of the declaration: the annotation is not needed.
        //   @JvmName("foo") fun first(), foo -> first  -> the annotation goes
        if (newNameForOrigin == lightMethod.kotlinOrigin?.name) {
            return jvmNameAnnotation?.let { LightMethodRename.DeleteJvmName(it) }
        }
        // The declaration has an annotation with a name: the annotation gets the new name, and the declaration keeps its name.
        //   @JvmName("foo") fun first(), foo -> bar  -> @JvmName("bar") fun first()
        val jvmExposeBoxedAnnotation =
            lightMethod.modifierList.findAnnotation(JvmStandardClassIds.JVM_EXPOSE_BOXED_ANNOTATION_FQ_NAME.asString())
        val nameExpression = (jvmNameAnnotation?.findAttributeValue("name")
            ?: jvmExposeBoxedAnnotation?.findAttributeValue("jvmName"))?.unwrapped as? KtStringTemplateExpression
        if (nameExpression != null) return LightMethodRename.ReplaceJvmName(nameExpression, name)
        // No annotation: the declaration is renamed. A light method with no Kotlin origin gives nothing.
        //   fun foo() = 1, the light method foo -> bar  -> fun bar() = 1
        val toRename = lightMethod.kotlinOrigin as? PsiNamedElement ?: return null
        return LightMethodRename.RenameOrigin(toRename, newNameForOrigin)
    }

    /**
     * This method properly updates [JvmName] annotations on [lightMethod] and removes it in case
     * it's no longer necessary. It also accounts for the mangled names.
     *
     * This method is a copy from [org.jetbrains.kotlin.asJava.elements.KtLightMethodImpl.setName].
     * We use it, so we don't have to call [PsiNamedElement.setName] on [KtLightMethod] elements,
     * since they should not be used to modify code.
     *
     * It takes [KtLightMethod] as an argument to handle annotations and mangled names
     * more easily and without any logic duplication.
     *
     * @param lightMethod A light element for Kotlin declaration needs to be renamed.
     * @param name A new JVM name for that declaration.
     */
    fun renameLightMethod(lightMethod: KtLightMethod, name: String) {
        when (val rename = findLightMethodRename(lightMethod, name)) {
            is LightMethodRename.DeleteJvmName -> rename.annotation.delete()
            is LightMethodRename.ReplaceJvmName ->
                rename.nameExpression.replace(KtPsiFactory(lightMethod.project).createStringTemplate(rename.name))
            is LightMethodRename.RenameOrigin -> rename.origin.setName(rename.name)
            null -> {}
        }
    }

    /**
     * For example, Java renames the light method `foo` of `@JvmName("foo") fun first() = 1` to `bar`: the edit changes the name in the
     * annotation, see [findLightMethodRename].
     *
     * @return the edit of the ModPlan rename of [lightMethod] to [name], as [renameLightMethod] writes it; null if nothing
     */
    fun createLightMethodEdit(lightMethod: KtLightMethod, name: String): ModPlanEdit? {
        return when (val rename = findLightMethodRename(lightMethod, name)) {
            is LightMethodRename.DeleteJvmName -> ModPlanEdit.delete(rename.annotation.unwrapped ?: rename.annotation)
            is LightMethodRename.ReplaceJvmName -> ModPlanEdit.update(rename.nameExpression) { copy ->
                copy.replace(KtPsiFactory(copy.project).createStringTemplate(rename.name))
            }
            is LightMethodRename.RenameOrigin -> ModPlanRenameEditsUtil.createDeclarationEdit(rename.origin, rename.name)
            null -> null
        }
    }

    /**
     * What [renameFacadeLightClass] and [createFacadeEdits] write in one file of the facade class, decided on the code before the write.
     * [RenameFile] is a rename of the file, not an update of its copy.
     * ```
     * // test.kt, no @file:JvmName: the facade class is TestKt. Java renames it
     * // to FooKt, RenameFile: the file is foo.kt
     * // to Foo, AddJvmName: @file:JvmName("Foo")
     * // test.kt with @file:JvmName("Foo")
     * // to Bar, ReplaceJvmName: @file:JvmName("Bar")
     * // to TestKt, DeleteJvmName: the annotation goes
     * ```
     */
    private sealed interface FacadeFileRename {
        /** The [JvmName] annotation of the file goes, as the name of the file gives the new name. */
        class DeleteJvmName(val annotation: PsiElement) : FacadeFileRename

        /** The file gets [newFileName], which gives the new name. */
        class RenameFile(val file: KtFile, val newFileName: String) : FacadeFileRename

        /** The file gets a [JvmName] annotation with the new name. */
        class AddJvmName(val file: KtFile, val name: String) : FacadeFileRename

        /** The name of the [JvmName] annotation of the file becomes [name]. */
        class ReplaceJvmName(val nameExpression: KtStringTemplateExpression, val name: String) : FacadeFileRename
    }

    /**
     * Decides what the rename of a facade class to [name] writes in [file]. The cases, in this order:
     * 1. the new name is the default name of the file: the `@file:JvmName` goes, if there is one;
     * 2. the file has no annotation: the file is renamed, if the name gives a file name and the directory has no such file; else the
     *    file gets an annotation;
     * 3. the file has an annotation: its name changes.
     *
     * For example, `test.kt` has the facade class `TestKt`:
     * ```
     * TestKt -> FooKt   // case 2: the file is foo.kt
     * TestKt -> Foo     // case 2: @file:JvmName("Foo") is added, as Foo has no suffix Kt
     * ```
     * and `test.kt` with `@file:JvmName("Foo")`:
     * ```
     * Foo -> Bar        // case 3: @file:JvmName("Bar")
     * Foo -> TestKt     // case 1: the annotation goes
     * ```
     *
     * @return what the rename of a facade class to [name] writes in [file], one of its files; null if nothing. See [FacadeFileRename].
     */
    private fun findFacadeFileRename(file: KtFile, name: String): FacadeFileRename? {
        val jvmNameEntry = JvmFileClassUtil.findAnnotationEntryOnFileNoResolve(file, JvmStandardClassIds.JVM_NAME_SHORT)
        return when {
            // The new name is the default name of the file: the annotation is not needed.
            //   @file:JvmName("Foo") in test.kt, Foo -> TestKt  -> the annotation goes
            PackagePartClassUtils.getFilePartShortName(file.name) == name -> jvmNameEntry?.let { FacadeFileRename.DeleteJvmName(it) }
            // No annotation: the file is renamed, or it gets an annotation.
            jvmNameEntry == null -> {
                // A name that ends with Kt gives the name of the file, with its first letter in lower case. Other names give null.
                //   FooKt  -> foo.kt
                //   Foo    -> null, the file gets an annotation
                val newFileName = PackagePartClassUtils.getFileNameByFacadeName(name)
                val facadeDir = file.parent
                if (newFileName != null && facadeDir != null && facadeDir.findFile(newFileName) == null) {
                    FacadeFileRename.RenameFile(file, newFileName)
                }
                else {
                    FacadeFileRename.AddJvmName(file, name)
                }
            }
            // The annotation has a name: it gets the new name.
            //   @file:JvmName("Foo"), Foo -> Bar  -> @file:JvmName("Bar")
            else -> (jvmNameEntry.valueArguments.firstOrNull()?.getArgumentExpression() as? KtStringTemplateExpression)
                ?.let { FacadeFileRename.ReplaceJvmName(it, name) }
        }
    }

    /** Adds the [JvmName] annotation with [name] to [file]. */
    private fun addJvmName(file: KtFile, name: String) {
        val psiFactory = KtPsiFactory(file.project)
        val annotationText = "${JvmStandardClassIds.JVM_NAME_SHORT}(\"$name\")"
        val newFileAnnotationList = psiFactory.createFileAnnotationListWithAnnotation(annotationText)
        val annotationList = file.fileAnnotationList
        if (annotationList != null) {
            annotationList.add(newFileAnnotationList.annotationEntries.first())
        } else {
            val anchor = file.firstChild.siblings().firstOrNull { it !is PsiWhiteSpace && it !is PsiComment }
            file.addBefore(newFileAnnotationList, anchor)
        }
    }

    /**
     * Properly renames facade Kotlin class with regard to [JvmName].
     *
     * This method is a copy from [org.jetbrains.kotlin.asJava.classes.KtLightClassForFacadeBase.setName].
     */
    fun renameFacadeLightClass(classForFacade: KtLightClassForFacade, name: String): PsiElement {
        for (file in classForFacade.files) {
            when (val rename = findFacadeFileRename(file, name)) {
                is FacadeFileRename.DeleteJvmName -> rename.annotation.delete()
                is FacadeFileRename.RenameFile -> rename.file.name = rename.newFileName
                is FacadeFileRename.AddJvmName -> addJvmName(rename.file, rename.name)
                is FacadeFileRename.ReplaceJvmName -> ElementManipulators.handleContentChange(rename.nameExpression, rename.name)
                null -> {}
            }
        }
        return classForFacade
    }

    /**
     * For example, `test.kt` has the facade class `TestKt`, and Java renames it to `FooKt`: one edit renames the file to `foo.kt`. A
     * facade class of several files has an edit for each file that needs one, see [findFacadeFileRename].
     *
     * @return the edits of the ModPlan rename of [classForFacade] to [name], as [renameFacadeLightClass] writes them
     */
    fun createFacadeEdits(classForFacade: KtLightClassForFacade, name: String): List<ModPlanEdit> {
        return classForFacade.files.mapNotNull { file -> findFacadeFileRename(file, name) }.map { rename ->
            when (rename) {
                is FacadeFileRename.DeleteJvmName -> ModPlanEdit.delete(rename.annotation)
                is FacadeFileRename.RenameFile -> ModPlanRenameEditsUtil.createDeclarationEdit(rename.file, rename.newFileName)
                is FacadeFileRename.AddJvmName -> ModPlanEdit.update(rename.file) { copy -> addJvmName(copy, name) }
                is FacadeFileRename.ReplaceJvmName -> ModPlanEdit.update(rename.nameExpression) { copy ->
                    ElementManipulators.handleContentChange(copy, name)
                }
            }
        }
    }

}
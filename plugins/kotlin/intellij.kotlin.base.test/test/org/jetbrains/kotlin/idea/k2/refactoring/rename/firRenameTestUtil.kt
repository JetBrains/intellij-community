// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.google.gson.JsonObject
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.scopes.packageScope
import org.jetbrains.kotlin.analysis.api.scopes.staticDeclaredMemberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.symbols.findPackage
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaDeclarationContainerSymbol
import org.jetbrains.kotlin.idea.base.analysis.api.utils.getSymbolContainingMemberDeclarations
import org.jetbrains.kotlin.idea.refactoring.rename.KotlinTarget
import org.jetbrains.kotlin.idea.refactoring.rename.RenameRunner
import org.jetbrains.kotlin.idea.refactoring.rename.doRenameTest
import org.jetbrains.kotlin.idea.refactoring.rename.renameProjectDescriptor
import org.jetbrains.kotlin.idea.refactoring.rename.runRenameProcessor
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/** The descriptor of a K2 rename test without the `libraries` value. Give it to `kotlinProjectFixture`. */
val FIR_RENAME_DESCRIPTOR: LightProjectDescriptor get() = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()

/** Returns the descriptor of the K2 rename test of [mainFile], as [renameProjectDescriptor] selects it with [FIR_RENAME_DESCRIPTOR]. */
fun firRenameProjectDescriptor(mainFile: File): LightProjectDescriptor = renameProjectDescriptor(mainFile, FIR_RENAME_DESCRIPTOR)

/** Runs [doRenameTest] for [path] with the K2 search of the Kotlin declarations. */
fun doFirRenameTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    runRename: RenameRunner = ::runRenameProcessor,
    configExtra: (rootDir: VirtualFile, renameParamsObject: JsonObject) -> Unit = { _, _ -> },
) {
    doRenameTest(fixture, path, ::findFirPsiDeclarationToRename, runRename, configExtra)
}

/** Finds the declaration of [target] with the Analysis API from [contextFile]. Call it in a read action. */
private fun findFirPsiDeclarationToRename(contextFile: KtFile, target: KotlinTarget): PsiElement = analyze(contextFile) {
    fun getContainingMemberSymbol(classId: ClassId): KaDeclarationContainerSymbol {
        findClass(classId)?.let { return it }
        val parentSymbol = findClass(classId.outerClassId!!)!!

        // The function supports getting a `KaEnumEntrySymbol`'s initializer via the enum entry's "class ID". Despite not being 100%
        // semantically correct in FIR (enum entries aren't classes), it simplifies referring to the initializing object.
        val declarationSymbol = parentSymbol.staticDeclaredMemberScope.callables(classId.shortClassName).first()
        return declarationSymbol.getSymbolContainingMemberDeclarations() ?:
            error("Unexpected declaration symbol `$classId` of type `${declarationSymbol.javaClass.simpleName}`.")
    }

    when (target) {
        is KotlinTarget.Classifier -> getContainingMemberSymbol(target.classId).psi!!

        is KotlinTarget.Callable -> {
            val callableId = target.callableId
            val scope = callableId.classId
                ?.let { classId -> getContainingMemberSymbol(classId).memberScope }
                ?: findPackage(callableId.packageName)!!.packageScope

            val callablesOfProperType = scope.callables(callableId.callableName)
                .mapNotNull {
                    when (target.type) {
                        KotlinTarget.CallableType.FUNCTION -> it as? KaNamedFunctionSymbol
                        KotlinTarget.CallableType.PROPERTY -> it as? KaPropertySymbol
                    }
                }

            callablesOfProperType.first().psi!!
        }

        is KotlinTarget.EnumEntry -> {
            val callableId = target.callableId
            val containingScope = getContainingMemberSymbol(callableId.classId!!).staticDeclaredMemberScope
            containingScope.callables(callableId.callableName).singleOrNull()?.psi!!
        }
    }
}

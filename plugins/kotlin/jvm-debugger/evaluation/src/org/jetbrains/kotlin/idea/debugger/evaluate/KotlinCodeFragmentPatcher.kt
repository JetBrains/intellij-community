// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.kotlin.idea.debugger.evaluate

import com.intellij.openapi.application.ReadAction
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.projectStructure.refinedContextModule
import org.jetbrains.kotlin.config.LanguageVersionSettings
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.util.KotlinPlatformUtils
import org.jetbrains.kotlin.idea.base.util.module
import org.jetbrains.kotlin.idea.debugger.base.util.evaluate.ExecutionContext
import org.jetbrains.kotlin.idea.debugger.coroutine.proxy.CoroutineStackFrameProxyImpl
import org.jetbrains.kotlin.idea.debugger.evaluate.classLoading.GENERATED_CLASS_NAME
import org.jetbrains.kotlin.idea.debugger.evaluate.classLoading.GENERATED_FUNCTION_NAME
import org.jetbrains.kotlin.idea.debugger.evaluate.compilation.CodeFragmentCompilationStats
import org.jetbrains.kotlin.psi.KtBlockCodeFragment
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtExpressionCodeFragment
import java.util.concurrent.Callable

/**
 * Returns a non-physical copy of [original]. The wrappers change the copy in place without a write action.
 *
 * The copy is always a [KtBlockCodeFragment]: [KtExpressionCodeFragment] has no constructor that takes a view provider.
 */
@ApiStatus.Internal
@VisibleForTesting
@OptIn(KaImplementationDetail::class)
fun createWorkingCodeFragment(original: KtCodeFragment): KtCodeFragment = ReadAction.nonBlocking(Callable {
    val project = original.project
    val viewProvider = PsiManagerEx.getInstanceEx(project).fileManager.createFileViewProvider(
        LightVirtualFile(original.name, KotlinFileType.INSTANCE, original.text),
        /* eventSystemEnabled = */ false,
    )
    KtBlockCodeFragment(viewProvider, original.importsToString(), original.context).also {
        original.copyCopyableDataTo(it)
        it.refinedContextModule = original.refinedContextModule
        it.forceResolveScope(original.forcedResolveScope)
        it.thisType = original.thisType
        it.superType = original.superType
        it.exceptionHandler = original.exceptionHandler
    }
}).executeSynchronously()

private class KotlinCodeFragmentPatcher(private val codeFragment: KtCodeFragment) {
    private val workingFragment = createWorkingCodeFragment(codeFragment)
    private val expressionWrappers = mutableListOf<KotlinCodeFragmentWrapper>()

    fun addWrapper(wrapper: KotlinCodeFragmentWrapper): KotlinCodeFragmentPatcher {
        expressionWrappers.add(wrapper)
        return this
    }

    fun wrapFragmentExpressionIfNeeded(): PatchedCodeFragment {
        for (wrapper in expressionWrappers)
            wrapper.transformIfNeeded(workingFragment)
        return PatchedCodeFragment(codeFragment, workingFragment)
    }
}

/** The compiler uses [fragment] and reads only these values from the original fragment. */
internal class PatchedCodeFragment(private val original: KtCodeFragment, val fragment: KtCodeFragment) {
    val classAndFunctionNames: Pair<String, String> =
        KOTLIN_CODE_FRAGMENT_CLASS_AND_FUNCTION_NAMES.get(original) ?: (GENERATED_CLASS_NAME to GENERATED_FUNCTION_NAME)
    val suppressCompilationLogging: Boolean = original.getUserData(KotlinPlatformUtils.suppressCodeFragmentCompilationLogging) == true

    @RequiresReadLock
    fun moduleName(): String? = original.module?.name

    @RequiresReadLock
    fun languageVersionSettings(): LanguageVersionSettings = original.languageVersionSettings
}

internal fun patchCodeFragment(context: ExecutionContext, codeFragment: KtCodeFragment, stats: CodeFragmentCompilationStats): PatchedCodeFragment {
    return KotlinCodeFragmentPatcher(codeFragment)
        .addWrapper(KotlinRuntimeTypeCastWrapper(stats, context))
        .addWrapper(KotlinRuntimeStaticMemberWrapper(stats, context))
        .addWrapper(KotlinValueClassToStringWrapper(stats))
        .addWrapper(
            KotlinSuspendFunctionWrapper(
                stats,
                context,
                codeFragment.context,
                (context.frameProxy as? CoroutineStackFrameProxyImpl)?.isCoroutineScopeAvailable() ?: false
            )
        ).wrapFragmentExpressionIfNeeded()
}

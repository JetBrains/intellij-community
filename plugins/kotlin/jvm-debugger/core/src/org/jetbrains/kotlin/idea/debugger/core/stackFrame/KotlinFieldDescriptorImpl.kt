// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.engine.JavaValue
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.impl.DebuggerContextImpl
import com.intellij.debugger.impl.descriptors.data.DescriptorData
import com.intellij.debugger.impl.descriptors.data.DisplayKey
import com.intellij.debugger.impl.descriptors.data.SimpleDisplayKey
import com.intellij.debugger.ui.impl.watch.DebuggerTreeNodeExpression
import com.intellij.debugger.ui.impl.watch.FieldDescriptorImpl
import com.intellij.debugger.ui.impl.watch.ThisDescriptorImpl
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.psi.CommonClassNames
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiNameHelper
import com.sun.jdi.Field
import com.sun.jdi.ObjectReference
import org.jetbrains.kotlin.idea.debugger.core.KotlinEvaluationExpressionConverter
import org.jetbrains.kotlin.idea.debugger.findThisClass
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

internal data class KotlinFieldData(
    val objRef: ObjectReference,
    val field: Field,
    val capturedName: String?,
) : DescriptorData<FieldDescriptorImpl>() {
    override fun createDescriptorImpl(project: Project): FieldDescriptorImpl = KotlinFieldDescriptorImpl(project, objRef, field, capturedName)

    override fun getDisplayKey(): DisplayKey<FieldDescriptorImpl> = SimpleDisplayKey(field)
}

/**
 * A field named `default`, `when` or `my value`, or the field `$x` of a local [capturedName] `x` that an anonymous
 * object or a local class captured. In a Kotlin frame its prefill keeps the source name.
 */
/**
 * The tree evaluation of the field of a local [capturedName] that an anonymous object or a local class captured.
 * Returns `null` outside a Kotlin frame.
 */
internal fun capturedValueTreeEvaluation(
    capturedName: String,
    value: JavaValue,
    context: DebuggerContextImpl,
    project: Project,
): CompletableFuture<PsiElement>? {
    if (!isKotlinContext(context)) return null
    // `VariableFinder` finds the field by the source name, but only in a frame of the class itself.
    if (value.parent?.descriptor !is ThisDescriptorImpl) return CompletableFuture.completedFuture(null)
    return CompletableFuture.completedFuture(
        ReadAction.nonBlocking<PsiElement> { kotlinTreeRoot(capturedName.quoteIfNeeded(), project, null) }.executeSynchronously()
    )
}

internal class KotlinFieldDescriptorImpl(
    project: Project,
    objRef: ObjectReference,
    field: Field,
    private val capturedName: String?,
) : FieldDescriptorImpl(project, objRef, field) {

    override fun getTreeEvaluation(value: JavaValue, context: DebuggerContextImpl): CompletableFuture<PsiElement> {
        val parent = value.parent
        if (capturedName != null) {
            capturedValueTreeEvaluation(capturedName, value, context, project)?.let { return it }
        }
        if (parent == null || !isKotlinContext(context)) {
            // Java has no expression for `default`, and an exception here becomes an IDE error.
            if (!PsiNameHelper.getInstance(project).isIdentifier(name)) return CompletableFuture.completedFuture(null)
            return super.getTreeEvaluation(value, context)
        }
        val parentDescriptor = parent.descriptor
        return parentDescriptor.getTreeEvaluation(parent, context).thenApply { parentEvaluation ->
            if (parentEvaluation !is PsiExpression) return@thenApply null
            try {
                ReadAction.nonBlocking<PsiElement?> { memberEvaluation(parentEvaluation, parentDescriptor, context) }
                    .executeSynchronously()
            } catch (e: Exception) {
                // `executeSynchronously` wraps checked exceptions.
                val cause = e.cause as? EvaluateException ?: throw e
                throw CompletionException(cause)
            }
        }
    }

    private fun memberEvaluation(
        parentEvaluation: PsiExpression,
        parentDescriptor: ValueDescriptorImpl,
        context: DebuggerContextImpl,
    ): PsiExpression? {
        val thisClass = findThisClass(`object`.referenceType(), name, parentDescriptor.declaredType, context)
        // An anonymous object has no Java class, and a cast to `Object` gives Kotlin nothing.
        val receiver = if (thisClass == null || thisClass.qualifiedName == CommonClassNames.JAVA_LANG_OBJECT) {
            parentEvaluation
        } else {
            val thisExpression = JavaPsiFacade.getElementFactory(project).createExpressionFromText("this", thisClass)
            DebuggerTreeNodeExpression.substituteThis(
                thisExpression, parentEvaluation, parentDescriptor.value, parentDescriptor.declaredType
            ) ?: return null
        }
        val receiverText = KotlinEvaluationExpressionConverter().convert(receiver)?.text ?: return null
        val imports = receiver.getUserData(DebuggerTreeNodeExpression.ADDITIONAL_IMPORTS_KEY)
        return kotlinTreeRoot("$receiverText.${name.quoteIfNeeded()}", project, imports)
    }
}

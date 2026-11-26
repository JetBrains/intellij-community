// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.core.render

import com.intellij.debugger.DebuggerContext
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl
import com.intellij.debugger.ui.tree.DescriptorWithParentObject
import com.intellij.debugger.ui.tree.render.NodeRenderer
import com.intellij.debugger.ui.tree.render.OnDemandRenderer
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiExpression
import com.intellij.ui.IconManager
import com.intellij.ui.PlatformIcons
import com.intellij.xdebugger.frame.presentation.XRegularValuePresentation
import com.sun.jdi.ClassType
import com.sun.jdi.Method
import com.sun.jdi.ObjectReference
import com.sun.jdi.Type
import com.sun.jdi.Value
import org.jetbrains.kotlin.idea.debugger.base.util.safeReturnType
import org.jetbrains.kotlin.idea.debugger.core.KotlinDebuggerCoreBundle
import org.jetbrains.kotlin.idea.debugger.core.UnsignedArrayKind
import org.jetbrains.kotlin.idea.debugger.core.boxValueClassValue
import org.jetbrains.kotlin.idea.debugger.core.setUnsignedArrayRenderer
import java.util.concurrent.CompletableFuture

/**
 * A property that the variables view shows with its [getter].
 * If [valueClassFqName] is not `null`, the getter returns the underlying value of this inline class.
 * The variables view then shows the value as an instance of the inline class.
 */
class GetterDescriptor(
    private val parentObject: ObjectReference,
    val getter: Method,
    project: Project,
    private val valueClassFqName: String? = null
) : ValueDescriptorImpl(project), DescriptorWithParentObject {
    companion object {
        val GETTER_PREFIXES = arrayOf("get", "is")
    }

    // The name of a getter of an inline class type has a mangling suffix after `-`
    private val name = getter.name().removeGetterPrefix().substringBefore('-').decapitalize()

    private val unsignedArrayKind = valueClassFqName?.let { UnsignedArrayKind.of(it) }

    private var valueClassType: ClassType? = null

    init {
        OnDemandRenderer.ON_DEMAND_CALCULATED.set(this, false)
        val returnTypeName = valueClassFqName ?: getter.returnTypeName()
        setOnDemandPresentationProvider { node ->
            node.setFullValueEvaluator(OnDemandRenderer.createFullValueEvaluator(node, this, KotlinDebuggerCoreBundle.message("message.variables.property.get")))
            node.setPresentation(IconManager.getInstance().getPlatformIcon(PlatformIcons.Property), XRegularValuePresentation("", returnTypeName, " "), false)
        }
    }

    private fun String.removeGetterPrefix(): String {
        if (startsWith("get")) {
            return drop(3)
        }
        // For properties starting with 'is' leave the name unmodified
        return this
    }

    override fun getObject() = parentObject

    override fun getDescriptorEvaluation(context: DebuggerContext): PsiExpression =
        throw EvaluateException("Getter evaluation is not supported")

    override fun getName() = name

    override fun getType(): Type? = valueClassType ?: getter.safeReturnType()

    override fun getDeclaredType(): String? = unsignedArrayKind?.arrayClassFqName ?: valueClassType?.name() ?: super.getDeclaredType()

    override fun isPrimitive(): Boolean = valueClassType == null && super.isPrimitive()

    override fun getRenderer(debugProcess: DebugProcessImpl?): CompletableFuture<NodeRenderer> =
        getRenderer(type, debugProcess)

    override fun calcValue(evaluationContext: EvaluationContextImpl?): Value? {
        if (evaluationContext == null) return null
        val value = evaluationContext.debugProcess.invokeMethod(evaluationContext, parentObject, getter, emptyList())
        if (unsignedArrayKind != null) {
            setUnsignedArrayRenderer(this, unsignedArrayKind)
            return value
        }
        val instance = valueClassFqName?.let { boxValueClassValue(evaluationContext, it, value) }
        valueClassType = instance?.type
        return if (instance != null) instance.value else value
    }
}

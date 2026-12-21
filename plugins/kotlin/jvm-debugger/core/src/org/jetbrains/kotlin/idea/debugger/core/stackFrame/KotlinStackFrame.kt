// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.stackFrame

import com.intellij.debugger.engine.JavaStackFrame
import com.intellij.debugger.engine.JavaStaticGroup
import com.intellij.debugger.engine.JavaValue
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.impl.instanceOf
import com.intellij.debugger.jdi.LocalVariableProxyImpl
import com.intellij.debugger.jdi.StackFrameProxyImpl
import com.intellij.debugger.ui.impl.watch.NodeManagerImpl
import com.intellij.debugger.ui.impl.watch.StackFrameDescriptorImpl
import com.intellij.debugger.ui.impl.watch.StaticDescriptorImpl
import com.intellij.xdebugger.frame.XValueChildrenList
import com.sun.jdi.ObjectReference
import com.sun.jdi.Value
import org.jetbrains.kotlin.codegen.AsmUtil
import org.jetbrains.kotlin.codegen.coroutines.CONTINUATION_VARIABLE_NAME
import org.jetbrains.kotlin.codegen.coroutines.SUSPEND_CALL_RESULT_NAME
import org.jetbrains.kotlin.codegen.coroutines.SUSPEND_FUNCTION_COMPLETION_PARAMETER_NAME
import org.jetbrains.kotlin.codegen.inline.dropInlineScopeInfo
import org.jetbrains.kotlin.idea.debugger.base.util.CONTINUATION_TYPE
import org.jetbrains.kotlin.idea.debugger.base.util.KotlinDebuggerConstants.DESTRUCTURED_LAMBDA_ARGUMENT_VARIABLE_PREFIX
import org.jetbrains.kotlin.idea.debugger.base.util.KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX
import org.jetbrains.kotlin.idea.debugger.base.util.KotlinDebuggerConstants.INLINE_SCOPE_NUMBER_SEPARATOR
import org.jetbrains.kotlin.idea.debugger.base.util.ValueClassVariableName
import org.jetbrains.kotlin.idea.debugger.base.util.decodeValueClassVariableName
import org.jetbrains.kotlin.idea.debugger.base.util.dropInlineSuffix
import org.jetbrains.kotlin.idea.debugger.base.util.getInlineDepth
import org.jetbrains.kotlin.idea.debugger.base.util.isSubtype
import org.jetbrains.kotlin.idea.debugger.base.util.safeVisibleVariables
import org.jetbrains.kotlin.idea.debugger.core.ToggleKotlinVariablesState
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.name.NameUtils.CONTEXT_RECEIVER_PREFIX

@Suppress("EqualsOrHashCode")
open class KotlinStackFrame(
    stackFrameDescriptorImpl: StackFrameDescriptorImpl,
    visibleVariables: List<LocalVariableProxyImpl>
) : JavaStackFrame(stackFrameDescriptorImpl, true) {
    private val kotlinVariableViewService = ToggleKotlinVariablesState.getService()

    init {
        descriptor.method?.let { method ->
            descriptor.setMethodName(toSourceMethodNames(method.name()) { descriptor.sourcePosition })
        }
    }

    constructor(frame: StackFrameProxyImpl, visibleVariables: List<LocalVariableProxyImpl>) :
            this(StackFrameDescriptorImpl(frame), visibleVariables)

    override fun buildLocalVariables(
        evaluationContext: EvaluationContextImpl,
        children: XValueChildrenList,
        localVariables: List<LocalVariableProxyImpl>
    ) {
        if (!kotlinVariableViewService.kotlinVariableView) {
            return super.buildLocalVariables(evaluationContext, children, localVariables)
        }
        buildVariablesInKotlinView(evaluationContext, children, localVariables)
    }

    override fun createStaticGroup(
        staticDescriptor: StaticDescriptorImpl,
        evaluationContext: EvaluationContextImpl,
        nodeManager: NodeManagerImpl
    ): JavaStaticGroup = KotlinStaticGroup(staticDescriptor, evaluationContext, nodeManager)

    override fun superBuildVariables(evaluationContext: EvaluationContextImpl, children: XValueChildrenList) {
        if (!kotlinVariableViewService.kotlinVariableView) {
            return super.superBuildVariables(evaluationContext, children)
        }
        buildVariablesInKotlinView(evaluationContext, children, visibleVariables)
    }

    private fun buildVariablesInKotlinView(
        evaluationContext: EvaluationContextImpl,
        children: XValueChildrenList,
        variables: List<LocalVariableProxyImpl>
    ) {
        val (thisVariables, otherVariables) = variables
            .partition { it.nameWithoutScopeNumber() == AsmUtil.THIS || it is ThisLocalVariable }

        val existingVariables = ExistingVariables(thisVariables, otherVariables)

        if (!removeSyntheticThisObject(evaluationContext, children, existingVariables) && thisVariables.isNotEmpty()) {
            remapThisObjectForOuterThis(evaluationContext, children, existingVariables)
        }
        children.add(evaluationContext, thisVariables, otherVariables)
        for (contributor in KotlinStackFrameValueContributor.EP.extensions) {
            for (value in contributor.contributeValues(this, evaluationContext, variables)) {
                children.add(value)
            }
        }
    }

    private fun XValueChildrenList.add(
        evaluationContext: EvaluationContextImpl,
        thisVariables: List<LocalVariableProxyImpl>,
        otherVariables: List<LocalVariableProxyImpl>
    ) {
        val nodeManager = evaluationContext.debugProcess.xdebugProcess?.nodeManager ?: return

        fun addItem(variable: LocalVariableProxyImpl) {
            val valueClassFqName = variable.valueClassParameterName()?.classFqName
            val variableDescriptor = if (valueClassFqName != null) {
                nodeManager.getDescriptor(null, ValueClassParameterData(variable, valueClassFqName))
            } else {
                nodeManager.getLocalVariableDescriptor(null, variable)
            }
            add(JavaValue.create(null, variableDescriptor, evaluationContext, nodeManager, false))
        }

        thisVariables.forEach(::addItem)
        val localNames = otherVariables.map { it.nameWithoutScopeNumber() }.filterNot { it.startsWith(AsmUtil.CAPTURED_PREFIX) }.toSet()
        otherVariables.forEach {
            val nameWithoutScope = it.nameWithoutScopeNumber()
            if (nameWithoutScope.startsWith(AsmUtil.CAPTURED_PREFIX)) {
                val sourceName = nameWithoutScope.drop(1)
                // A local with the same name shadows the captured variable in the source.
                if (sourceName in localNames) return@forEach
                val valueData = CapturedAsLocalVariableValueData(sourceName, it, it.valueClassParameterName()?.classFqName)
                val variableDescriptor = nodeManager.getDescriptor(null, valueData)
                add(JavaValue.create(null, variableDescriptor, evaluationContext, nodeManager, false))
            } else if (it.name().contains(INLINE_SCOPE_NUMBER_SEPARATOR)) {
                addItem(it.clone(nameWithoutScope, null))
            } else {
                addItem(it)
            }
        }
    }

    private fun removeSyntheticThisObject(
        evaluationContext: EvaluationContextImpl,
        children: XValueChildrenList,
        existingVariables: ExistingVariables
    ): Boolean {
        val thisObject = evaluationContext.frameProxy?.thisObject() ?: return false

        val thisObjectType = thisObject.type()
        if (thisObjectType.instanceOf(Function::class.java.name) && '$' in thisObjectType.signature()) {
            val existingThis = ExistingInstanceThisRemapper.find(children)
            if (existingThis != null) {
                existingThis.remove()
                val containerJavaValue = existingThis.value as? JavaValue
                val containerValue = containerJavaValue?.descriptor?.calcValue(evaluationContext) as? ObjectReference
                if (containerValue != null) {
                    attachCapturedValues(evaluationContext, children, containerValue, existingVariables)
                }
            }
            return true
        }

        // Only real suspend/coroutine frames carry a KotlinStackFrameProxyImpl; a plain Continuation method keeps `this`.
        val kotlinFrameProxy = evaluationContext.frameProxy as? KotlinStackFrameProxyImpl
        if (kotlinFrameProxy != null && thisObject.type().isSubtype(CONTINUATION_TYPE)) {
            ExistingInstanceThisRemapper.find(children)?.remove()
            val dispatchReceiver = kotlinFrameProxy.dispatchReceiver() ?: return true
            val dispatchReceiverType = dispatchReceiver.type()
            if (dispatchReceiverType.instanceOf(Function::class.java.name) && '$' in dispatchReceiverType.signature()) {
                attachCapturedValues(evaluationContext, children, dispatchReceiver, existingVariables)
            }
            return true
        }

        return removeCallSiteThisInInlineFunction(evaluationContext, children)
    }

    private fun removeCallSiteThisInInlineFunction(evaluationContext: EvaluationContextImpl, children: XValueChildrenList): Boolean {
        val variables = evaluationContext.frameProxy?.safeVisibleVariables() ?: return false
        val declarationSiteThis = variables.firstOrNull { isInlineDeclarationSiteThis(it.name()) } ?: return false

        if (declarationSiteThis.name().contains(INLINE_SCOPE_NUMBER_SEPARATOR) || getInlineDepth(variables) > 0) {
            ExistingInstanceThisRemapper.find(children)?.remove()
            return true
        }

        return false
    }

    private fun attachCapturedValues(
        evaluationContext: EvaluationContextImpl,
        children: XValueChildrenList,
        containerValue: ObjectReference,
        existingVariables: ExistingVariables
    ) {
        val nodeManager = evaluationContext.debugProcess.xdebugProcess?.nodeManager ?: return

        attachCapturedValues(containerValue, existingVariables) { valueData ->
            val valueDescriptor = nodeManager.getDescriptor(this.descriptor, valueData)
            children.add(JavaValue.create(null, valueDescriptor, evaluationContext, nodeManager, false))
        }
    }

    private fun remapThisObjectForOuterThis(
        evaluationContext: EvaluationContextImpl,
        children: XValueChildrenList,
        existingVariables: ExistingVariables
    ) {
        val thisObject = evaluationContext.frameProxy?.thisObject() ?: return
        val variable = ExistingInstanceThisRemapper.find(children) ?: return

        val thisLabel = generateThisLabel(thisObject.referenceType())
        val thisName = thisLabel?.let(::getThisName)

        if (thisName == null || !existingVariables.add(ExistingVariable.LabeledThis(thisLabel))) {
            variable.remove()
            return
        }

        // add additional checks?
        variable.remapName(getThisName(thisLabel))
    }

    private val _visibleVariables: List<LocalVariableProxyImpl> = visibleVariables.remapInKotlinView()

    final override fun getVisibleVariables(): List<LocalVariableProxyImpl> {
        if (!kotlinVariableViewService.kotlinVariableView) {
            val allVisibleVariables = stackFrameProxy.safeVisibleVariables()
            return allVisibleVariables.map { variable ->
                if (JvmAbi.isFakeLocalVariableForInline(variable.name())) variable.wrapSyntheticInlineVariable() else variable
            }
        }

        return _visibleVariables
    }

    private fun List<LocalVariableProxyImpl>.remapInKotlinView(): List<LocalVariableProxyImpl> {
        val (thisVariables, otherVariables) = filter { variable ->
                val name = variable.nameWithoutScopeNumber()
                !JvmAbi.isFakeLocalVariableForInline(name) &&
                    !name.startsWith(DESTRUCTURED_LAMBDA_ARGUMENT_VARIABLE_PREFIX) &&
                    !name.startsWith(AsmUtil.LOCAL_FUNCTION_VARIABLE_PREFIX) &&
                    name != CONTINUATION_VARIABLE_NAME &&
                    name != SUSPEND_FUNCTION_COMPLETION_PARAMETER_NAME &&
                    name != SUSPEND_CALL_RESULT_NAME
            }.partition { variable ->
            val jvmName = variable.nameWithoutScopeNumber()
            val name = decodeValueClassVariableName(jvmName)?.parameterName ?: jvmName
            name == AsmUtil.THIS ||
                    name == AsmUtil.THIS_IN_DEFAULT_IMPLS ||
                    name.startsWith(AsmUtil.LABELED_THIS_PARAMETER) ||
                    // An inlined `this_` has a scope number or an inline suffix. It keeps its label, as `this (@A)`.
                    variable.name() == AsmUtil.INLINE_DECLARATION_SITE_THIS
            }

        // The variables are already sorted, so the mainThis is the last one in the list.
        // All parameters start at the same offset, so the sort puts them in the order of their names.
        // Like the JVM `this` of a class member, the dispatch receiver of an inline class member is the mainThis
        // only if the member has no extension receiver. Thus, it goes first.
        val (valueClassDispatchThis, receiverThis) = thisVariables.partition { it.isValueClassDispatchReceiver() }
        val orderedThis = valueClassDispatchThis + receiverThis
        val mainThis = orderedThis.lastOrNull()
        val otherThis = orderedThis.dropLast(1)

        val remappedMainThis = mainThis?.remapVariableIfNeeded(AsmUtil.THIS)
        val remappedOtherThis = otherThis.map { it.remapVariableIfNeeded() }
        val remappedOther = otherVariables.map { it.remapVariableIfNeeded() }
        return (remappedOtherThis + listOfNotNull(remappedMainThis) + remappedOther)
    }

    private fun LocalVariableProxyImpl.remapVariableIfNeeded(customName: String? = null): LocalVariableProxyImpl {
        val jvmName = dropInlineSuffix(nameWithoutScopeNumber())
        // A captured value shows the name of the captured parameter, like a captured value of another type
        val valueClassParameterName = decodeValueClassVariableName(jvmName)
        val name = valueClassParameterName?.parameterName ?: jvmName

        return when {
            name.startsWith(AsmUtil.LABELED_THIS_PARAMETER) -> {
                val label = name.drop(AsmUtil.LABELED_THIS_PARAMETER.length)
                clone(customName ?: getThisName(label), label)
            }
            name.startsWith(AsmUtil.CAPTURED_LABELED_THIS_FIELD) -> {
                val label = name.drop(AsmUtil.CAPTURED_LABELED_THIS_FIELD.length)
                clone(customName ?: getThisName(label), label)
            }
            name == AsmUtil.THIS_IN_DEFAULT_IMPLS -> clone(customName ?: ("${AsmUtil.THIS} (outer)"), null)
            name == AsmUtil.RECEIVER_PARAMETER_NAME -> clone(customName ?: ("${AsmUtil.THIS} (receiver)"), null)
            name == AsmUtil.INLINE_DECLARATION_SITE_THIS -> {
                val label = generateThisLabel(frame.getValue(this)?.type())
                if (label != null) {
                    clone(customName ?: getThisName(label), label)
                } else {
                    this
                }
            }
            name.startsWith(CONTEXT_RECEIVER_PREFIX) || name.startsWith(AsmUtil.CAPTURED_PREFIX + CONTEXT_RECEIVER_PREFIX) -> {
                val label = generateThisLabel(type)
                if (label != null) {
                    clone(getThisName(label), null)
                } else {
                    this
                }
            }
            // The dispatch receiver of an inline class member holds the underlying value of the inline class.
            name == AsmUtil.THIS && valueClassParameterName != null -> {
                val label = valueClassParameterName.classFqName.substringAfterLast('.').ifEmpty { null }
                clone(customName ?: label?.let(::getThisName) ?: name, label)
            }
            name != name() -> {
                object : LocalVariableProxyImpl(frame, variable) {
                    override fun name() = name
                }
            }
            else -> this
        }
    }

    private fun LocalVariableProxyImpl.clone(name: String, label: String?): LocalVariableProxyImpl {
        return object : LocalVariableProxyImpl(frame, variable), ThisLocalVariable {
            override fun name() = name
            override val label = label
        }
    }

    override fun equals(other: Any?): Boolean {
        val eq = super.equals(other)
        return other is KotlinStackFrame && eq
    }
}

interface ThisLocalVariable {
    val label: String?
}

private fun LocalVariableProxyImpl.wrapSyntheticInlineVariable(): LocalVariableProxyImpl {
    val proxyWrapper = object : StackFrameProxyImpl(frame.threadProxy(), frame.stackFrame, frame.indexFromBottom) {
        override fun getValue(localVariable: LocalVariableProxyImpl): Value {
            return frame.virtualMachine.mirrorOfVoid()
        }
    }
    return LocalVariableProxyImpl(proxyWrapper, variable)
}

private fun LocalVariableProxyImpl.nameWithoutScopeNumber(): String =
    name().dropInlineScopeInfo()

/**
 * Decodes the JVM name of the variable, see [decodeValueClassVariableName].
 * The JVM name stays the same when the Kotlin view remaps the variable.
 */
private fun LocalVariableProxyImpl.valueClassParameterName(): ValueClassVariableName? =
    decodeValueClassVariableName(dropInlineSuffix(variable.name().dropInlineScopeInfo()))

private fun LocalVariableProxyImpl.isValueClassDispatchReceiver(): Boolean =
    valueClassParameterName()?.parameterName == AsmUtil.THIS

/**
 * Returns `true` if [name] is the name of `this` of an inlined member function.
 * The inliner renames `this` of a class member to [AsmUtil.INLINE_DECLARATION_SITE_THIS].
 * The dispatch receiver of an inline class member is a parameter, so it keeps its name, see [decodeValueClassVariableName].
 */
private fun isInlineDeclarationSiteThis(name: String): Boolean {
    val nameWithoutInlineInfo = when {
        name.endsWith(INLINE_FUN_VAR_SUFFIX) -> dropInlineSuffix(name)
        name.contains(INLINE_SCOPE_NUMBER_SEPARATOR) -> name.dropInlineScopeInfo()
        else -> return false
    }
    return nameWithoutInlineInfo == AsmUtil.INLINE_DECLARATION_SITE_THIS ||
            decodeValueClassVariableName(nameWithoutInlineInfo)?.parameterName == AsmUtil.THIS
}

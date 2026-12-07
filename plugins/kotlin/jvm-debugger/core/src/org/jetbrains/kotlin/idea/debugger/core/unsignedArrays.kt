// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core

import com.intellij.debugger.DebuggerContext
import com.intellij.debugger.DebuggerManagerEx
import com.intellij.debugger.JavaDebuggerBundle
import com.intellij.debugger.engine.DebugProcess
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.JavaValue
import com.intellij.debugger.engine.JavaValueModifier
import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluateExceptionUtil
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.impl.descriptors.data.DescriptorData
import com.intellij.debugger.impl.descriptors.data.DisplayKey
import com.intellij.debugger.impl.descriptors.data.SimpleDisplayKey
import com.intellij.debugger.jdi.VirtualMachineProxyImpl
import com.intellij.debugger.settings.NodeRendererSettings
import com.intellij.debugger.ui.impl.watch.ArrayElementDescriptorImpl
import com.intellij.debugger.ui.impl.watch.NodeManagerImpl
import com.intellij.debugger.ui.impl.watch.ValueDescriptorImpl
import com.intellij.debugger.ui.tree.ArrayElementDescriptor
import com.intellij.debugger.ui.tree.DebuggerTreeNode
import com.intellij.debugger.ui.tree.NodeDescriptor
import com.intellij.debugger.ui.tree.NodeDescriptorFactory
import com.intellij.debugger.ui.tree.ValueDescriptor
import com.intellij.debugger.ui.tree.render.ArrayRenderer
import com.intellij.debugger.ui.tree.render.ChildrenBuilder
import com.intellij.debugger.ui.tree.render.CompoundReferenceRenderer
import com.intellij.debugger.ui.tree.render.DescriptorLabelListener
import com.intellij.debugger.ui.tree.render.NodeRenderer
import com.intellij.debugger.ui.tree.render.NodeRendererImpl
import com.intellij.debugger.ui.tree.render.ValueLabelRenderer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.frame.XValueModifier
import com.sun.jdi.ArrayReference
import com.sun.jdi.ArrayType
import com.sun.jdi.ByteValue
import com.sun.jdi.ClassLoaderReference
import com.sun.jdi.IntegerValue
import com.sun.jdi.LongValue
import com.sun.jdi.ObjectReference
import com.sun.jdi.PrimitiveType
import com.sun.jdi.PrimitiveValue
import com.sun.jdi.ShortValue
import com.sun.jdi.Type
import com.sun.jdi.Value
import java.util.Objects
import java.util.concurrent.CompletableFuture

/**
 * An unsigned array class of the Kotlin standard library, such as `UByteArray`.
 * An instance of the class wraps a signed primitive array that holds the unsigned elements.
 */
enum class UnsignedArrayKind(val arrayClassFqName: String, val elementClassFqName: String) {
    UBYTE("kotlin.UByteArray", "kotlin.UByte"),
    USHORT("kotlin.UShortArray", "kotlin.UShort"),
    UINT("kotlin.UIntArray", "kotlin.UInt"),
    ULONG("kotlin.ULongArray", "kotlin.ULong");

    /**
     * Returns the unsigned value of an element of the underlying array.
     */
    fun toUnsignedString(element: PrimitiveValue): String = toULong(element).toString()

    private fun toULong(element: PrimitiveValue): ULong = when (this) {
        UBYTE -> element.byteValue().toUByte().toULong()
        USHORT -> element.shortValue().toUShort().toULong()
        UINT -> element.intValue().toUInt().toULong()
        ULONG -> element.longValue().toULong()
    }

    /**
     * Returns the element of the underlying array for [number], or `null` if the element type cannot hold [number].
     */
    private fun toElement(vm: VirtualMachineProxyImpl, number: ULong): PrimitiveValue? = when (this) {
        UBYTE -> if (number <= UByte.MAX_VALUE) vm.mirrorOf(number.toByte()) else null
        USHORT -> if (number <= UShort.MAX_VALUE) vm.mirrorOf(number.toShort()) else null
        UINT -> if (number <= UInt.MAX_VALUE) vm.mirrorOf(number.toInt()) else null
        ULONG -> vm.mirrorOf(number.toLong())
    }

    companion object {
        fun of(classFqName: String): UnsignedArrayKind? = entries.find { it.arrayClassFqName == classFqName }

        /**
         * Returns `true` if [classFqName] is an unsigned number class, such as `kotlin.UInt`.
         * The variables view shows a value of such a class like a value of a primitive type, with no type label.
         */
        fun isUnsignedNumber(classFqName: String): Boolean = entries.any { it.elementClassFqName == classFqName }

        /**
         * Converts an integer [value] to the underlying value of the unsigned type [classFqName], such as `kotlin.UByte`.
         * The [value] can have any unsigned or signed integer type.
         * For example, both `255u` and `255` give the byte `-1` for `kotlin.UByte`.
         * Returns `null` if [classFqName] is not an unsigned type or [value] is not an integer.
         * Throws [EvaluateException] if the unsigned type cannot hold [value].
         */
        fun toUnsignedUnderlyingValue(evaluationContext: EvaluationContextImpl, classFqName: String, value: Value?): PrimitiveValue? {
            val kind = entries.find { it.elementClassFqName == classFqName } ?: return null
            val text: String
            val number: ULong?
            when (value) {
                is ByteValue, is ShortValue, is IntegerValue, is LongValue -> {
                    val signed = (value as PrimitiveValue).longValue()
                    text = signed.toString()
                    number = if (signed >= 0) signed.toULong() else null
                }
                is ObjectReference -> {
                    val valueKind = entries.find { it.elementClassFqName == value.referenceType().name() } ?: return null
                    val underlyingValue = unboxValueClassValue(evaluationContext, valueKind.elementClassFqName, value) as? PrimitiveValue ?: return null
                    number = valueKind.toULong(underlyingValue)
                    text = number.toString()
                }
                else -> return null
            }
            return number?.let { kind.toElement(evaluationContext.virtualMachineProxy, it) }
                ?: throw EvaluateExceptionUtil.createEvaluateException(
                    KotlinDebuggerCoreBundle.message("error.unsigned.value.out.of.range", text, classFqName)
                )
        }
    }
}

/**
 * Makes [descriptor] show its value, the underlying array of [kind], as an array of unsigned elements.
 * The debugger does not create an instance of the unsigned array class for it, so it invokes no methods.
 * "Auto" and the platform "Array" of "View As" show the unsigned elements.
 * A renderer with its own label and the elements of "Array", such as "String", keeps its label and shows the unsigned elements.
 * Another renderer that the user selects replaces this one.
 */
fun setUnsignedArrayRenderer(descriptor: ValueDescriptorImpl, kind: UnsignedArrayKind) {
    val arrayRenderer = NodeRendererSettings.getInstance().arrayRenderer
    val lastRenderer = descriptor.lastRenderer
    if (lastRenderer == null || lastRenderer === arrayRenderer) {
        descriptor.setRenderer(UnsignedArrayRenderer(kind))
    } else if (lastRenderer is CompoundReferenceRenderer && lastRenderer.childrenRenderer === arrayRenderer) {
        descriptor.setRenderer(UnsignedArrayRenderer(kind, lastRenderer.name, lastRenderer.labelRenderer))
    }
}

/**
 * Renders the underlying array of an unsigned array class as an array of unsigned elements, see [setUnsignedArrayRenderer].
 * If [labelRenderer] is not `null`, it renders the label, and [name] is the name of the renderer that the user selected.
 */
class UnsignedArrayRenderer(
    internal val kind: UnsignedArrayKind,
    private val name: String? = null,
    private val labelRenderer: ValueLabelRenderer? = null,
) : ArrayRenderer() {
    override fun getName(): String = name ?: KotlinDebuggerCoreBundle.message("renderer.kotlin.unsigned.array")

    override fun getUniqueId(): String = "KotlinUnsignedArrayRenderer"

    override fun calcLabel(descriptor: ValueDescriptor, evaluationContext: EvaluationContext, listener: DescriptorLabelListener): String {
        labelRenderer?.let { return it.calcLabel(descriptor, evaluationContext, listener) }
        val array = descriptor.value as? ArrayReference ?: return super.calcLabel(descriptor, evaluationContext, listener)
        return valueLabel(array)
    }

    /** The unsigned elements of [array], for example `[253, 254, 255]`. */
    internal fun valueLabel(array: ArrayReference): String {
        val length = array.length()
        val shownLength = minOf(length, Registry.intValue("debugger.renderers.arrays.max.primitives"))
        val elements = array.getValues(0, shownLength).map { kind.toUnsignedString(it as PrimitiveValue) }
        val remaining = length - shownLength
        val more = if (remaining > 0) listOf(JavaDebuggerBundle.message("message.node.array.elements.more", remaining)) else emptyList()
        return (elements + more).joinToString(", ", "[", "]")
    }

    /**
     * Shows the unsigned array class in the type label, for example `UByteArray[3]` and not `byte[3]`.
     * The label keeps the length and the object id, as the label of a Java array does.
     */
    override fun calcIdLabel(descriptor: ValueDescriptor, process: DebugProcess, labelListener: DescriptorLabelListener): String? {
        val array = descriptor.value as? ArrayReference ?: return super.calcIdLabel(descriptor, process, labelListener)
        if (!isShowType) return null
        return idLabel(array.length(), array.uniqueID())
    }

    /** The type label of an unsigned array of [length] elements, for example `UByteArray[3]@1097` for the object [uniqueId]. */
    internal fun idLabel(length: Int, uniqueId: Long): String {
        val classRenderer = NodeRendererSettings.getInstance().classRenderer
        return buildString {
            append(classRenderer.renderTypeName(kind.arrayClassFqName))
            append('[').append(length).append(']')
            if (classRenderer.SHOW_OBJECT_ID) {
                append('@')
                append(if (ApplicationManager.getApplication().isUnitTestMode) "uniqueID" else uniqueId.toString())
            }
        }
    }

    private val elementRenderer = UnsignedElementRenderer(kind)

    override fun buildChildren(value: Value?, builder: ChildrenBuilder, evaluationContext: EvaluationContext) {
        super.buildChildren(value, UnsignedElementsBuilder(builder), evaluationContext)
    }

    /**
     * Makes [ArrayRenderer] create the elements as [UnsignedArrayElementDescriptorImpl].
     */
    private inner class UnsignedElementsBuilder(private val builder: ChildrenBuilder) : ChildrenBuilder by builder {
        override fun getDescriptorManager(): NodeDescriptorFactory = object : NodeDescriptorFactory by builder.descriptorManager {
            override fun getArrayItemDescriptor(parent: NodeDescriptor?, array: ArrayReference, index: Int): ArrayElementDescriptor =
                (builder.nodeManager as NodeManagerImpl).getDescriptor(parent, UnsignedArrayItemData(array, index, kind, elementRenderer))
        }

        override fun addChildren(children: List<DebuggerTreeNode>, last: Boolean) {
            builder.addChildren(children, last)
        }
    }
}

private class UnsignedArrayItemData(
    val array: ArrayReference,
    val index: Int,
    val kind: UnsignedArrayKind,
    private val elementRenderer: NodeRenderer,
) : DescriptorData<ArrayElementDescriptorImpl>() {
    override fun createDescriptorImpl(project: Project): ArrayElementDescriptorImpl =
        UnsignedArrayElementDescriptorImpl(project, array, index, kind, elementRenderer)

    // The renderer does not identify the element
    override fun equals(other: Any?): Boolean =
        other is UnsignedArrayItemData && array == other.array && index == other.index && kind == other.kind

    override fun hashCode(): Int = Objects.hash(array, index, kind)

    override fun getDisplayKey(): DisplayKey<ArrayElementDescriptorImpl> = SimpleDisplayKey(kind.elementClassFqName + "#" + index)
}

/**
 * An element of the underlying array of an unsigned array class.
 * The variables view shows the element as an unsigned value.
 */
private class UnsignedArrayElementDescriptorImpl(
    project: Project,
    array: ArrayReference,
    index: Int,
    private val kind: UnsignedArrayKind,
    private val elementRenderer: NodeRenderer,
) : ArrayElementDescriptorImpl(project, array, index) {
    override fun getDeclaredType(): String = kind.elementClassFqName

    // "Auto" and the platform "Primitive" show the unsigned value. "Hex" and "Binary" show the bits of the underlying value.
    override fun getRenderer(debugProcess: DebugProcessImpl): CompletableFuture<NodeRenderer> {
        val renderer = lastRenderer as? NodeRenderer
        val isUnsignedView = renderer == null || renderer === NodeRendererSettings.getInstance().primitiveRenderer
        return CompletableFuture.completedFuture(if (isUnsignedView) elementRenderer else renderer)
    }

    /**
     * Accepts a new value as an unsigned number, for example `255u`, and stores its underlying value in the array.
     */
    override fun getModifier(value: JavaValue): XValueModifier = object : JavaValueModifier(value) {
        override fun calculateInitialValueEditorText(callback: XInitialValueCallback) {
            val element = this@UnsignedArrayElementDescriptorImpl.value as? PrimitiveValue
            callback.setValue(element?.let { kind.toUnsignedString(it) + "u" })
        }

        override fun setValueImpl(expression: XExpression, callback: XModificationCallback) {
            val arrayType = array.referenceType() as ArrayType
            val debuggerContext = DebuggerManagerEx.getInstanceEx(project).context
            set(expression, callback, debuggerContext, object : SetValueRunnable {
                override fun setValue(evaluationContext: EvaluationContextImpl, newValue: Value?) {
                    val element = UnsignedArrayKind.toUnsignedUnderlyingValue(evaluationContext, kind.elementClassFqName, newValue)
                    array.setValue(index, element ?: preprocessValue(evaluationContext, newValue, lType))
                    update(debuggerContext)
                }

                override fun getClassLoader(evaluationContext: EvaluationContextImpl): ClassLoaderReference? = arrayType.classLoader()

                override fun getLType(): Type = arrayType.componentType()
            })
        }
    }
}

private class UnsignedElementRenderer(private val kind: UnsignedArrayKind) :
    NodeRendererImpl(KotlinDebuggerCoreBundle.message("renderer.kotlin.unsigned.number")) {
    override fun getUniqueId(): String = "KotlinUnsignedElementRenderer"

    override fun isApplicable(type: Type?): Boolean = type is PrimitiveType

    override fun calcLabel(descriptor: ValueDescriptor, evaluationContext: EvaluationContext, listener: DescriptorLabelListener): String {
        val element = descriptor.value as? PrimitiveValue ?: return descriptor.value.toString()
        return kind.toUnsignedString(element)
    }

    override fun buildChildren(value: Value?, builder: ChildrenBuilder, evaluationContext: EvaluationContext) {
        builder.setChildren(emptyList<DebuggerTreeNode>())
    }

    override fun getChildValueExpression(node: DebuggerTreeNode, context: DebuggerContext): PsiElement? = null

    override fun isExpandableAsync(value: Value?, evaluationContext: EvaluationContext, parentDescriptor: NodeDescriptor): CompletableFuture<Boolean> =
        CompletableFuture.completedFuture(false)
}

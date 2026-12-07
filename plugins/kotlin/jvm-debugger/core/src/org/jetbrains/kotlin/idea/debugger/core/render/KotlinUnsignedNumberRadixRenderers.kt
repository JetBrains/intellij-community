// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.render

import com.intellij.debugger.engine.evaluation.EvaluationContext
import com.intellij.debugger.ui.tree.ValueDescriptor
import com.intellij.debugger.ui.tree.render.ChildrenBuilder
import com.intellij.debugger.ui.tree.render.DescriptorLabelListener
import com.intellij.debugger.ui.tree.render.NodeRendererImpl
import com.sun.jdi.ByteValue
import com.sun.jdi.IntegerValue
import com.sun.jdi.LongValue
import com.sun.jdi.ObjectReference
import com.sun.jdi.PrimitiveValue
import com.sun.jdi.ShortValue
import com.sun.jdi.Type
import com.sun.jdi.Value

/**
 * Renders an instance of `kotlin.UByte`, `kotlin.UShort`, `kotlin.UInt` or `kotlin.ULong` in another radix,
 * as the platform renderers "Hex" and "Binary" render a value of a primitive type.
 * The platform renderers do not apply, because the value is an instance of the unsigned class, not a primitive value.
 */
internal sealed class KotlinUnsignedNumberRadixRenderer(name: String, private val id: String) : NodeRendererImpl(name) {
    /** Formats the underlying value of the unsigned number, with the width of its type. */
    protected abstract fun format(underlyingValue: PrimitiveValue): String

    init {
        // Like a value of a primitive type, see [KotlinUnsignedNumberRenderer]
        isShowType = false
    }

    override fun getUniqueId(): String = id

    // An expanded node asks for children after a switch from a renderer with children, so the answer must come
    override fun buildChildren(value: Value?, builder: ChildrenBuilder, evaluationContext: EvaluationContext?) {
        builder.setChildren(emptyList())
    }

    override fun isApplicable(type: Type?): Boolean = type.isUnsignedNumberType()

    override fun calcLabel(descriptor: ValueDescriptor, evaluationContext: EvaluationContext, listener: DescriptorLabelListener): String {
        val instance = descriptor.value as? ObjectReference ?: return "null"
        val field = instance.referenceType().fieldByName(UNDERLYING_FIELD_NAME) ?: return instance.toString()
        val underlyingValue = instance.getValue(field) as? PrimitiveValue ?: return instance.toString()
        return format(underlyingValue)
    }

    private companion object {
        /** The field of `kotlin.UInt` and the other unsigned classes that holds the underlying value. */
        const val UNDERLYING_FIELD_NAME = "data"
    }
}

internal class KotlinUnsignedNumberHexRenderer : KotlinUnsignedNumberRadixRenderer("Hex", "KotlinUnsignedNumberHexRenderer") {
    override fun format(underlyingValue: PrimitiveValue): String = "0x" + when (underlyingValue) {
        is ByteValue -> Integer.toHexString(underlyingValue.value().toInt() and 0xFF)
        is ShortValue -> Integer.toHexString(underlyingValue.value().toInt() and 0xFFFF)
        is IntegerValue -> Integer.toHexString(underlyingValue.value())
        is LongValue -> java.lang.Long.toHexString(underlyingValue.value())
        else -> underlyingValue.toString()
    }.uppercase()
}

internal class KotlinUnsignedNumberBinaryRenderer : KotlinUnsignedNumberRadixRenderer("Binary", "KotlinUnsignedNumberBinaryRenderer") {
    override fun format(underlyingValue: PrimitiveValue): String {
        val digits = when (underlyingValue) {
            is ByteValue -> Integer.toBinaryString(underlyingValue.value().toInt() and 0xFF)
            is ShortValue -> Integer.toBinaryString(underlyingValue.value().toInt() and 0xFFFF)
            is IntegerValue -> Integer.toBinaryString(underlyingValue.value())
            is LongValue -> java.lang.Long.toBinaryString(underlyingValue.value())
            else -> return underlyingValue.toString()
        }
        // Leading zeros to whole bytes, and groups of 8 digits, as the platform renderer "Binary" shows them
        val padded = digits.padStart((digits.length + 7) / 8 * 8, '0')
        return "0b" + padded.chunked(8).joinToString("_")
    }
}

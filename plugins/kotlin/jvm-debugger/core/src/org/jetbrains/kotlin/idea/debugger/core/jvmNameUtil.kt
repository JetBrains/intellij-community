// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.core

import com.intellij.debugger.engine.JVMNameUtil
import com.intellij.util.asSafely
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.base.KaConstantValue
import org.jetbrains.kotlin.analysis.api.javaInterop.javaMethodName
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertyAccessorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertyGetterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.containingFile
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isLocal
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.fileClasses.JvmFileClassUtil
import org.jetbrains.kotlin.fileClasses.javaFileFacadeFqName
import org.jetbrains.kotlin.idea.debugger.base.util.fqnToInternalName
import org.jetbrains.kotlin.idea.debugger.base.util.internalNameToFqn
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.resolve.jvm.JvmClassName

@ApiStatus.Internal
context(session: KaSession)
fun methodName(symbol: KaFunctionSymbol): String? = when (symbol) {
    is KaNamedFunctionSymbol -> getByteCodeMethodName(symbol)
    is KaConstructorSymbol -> JVMNameUtil.CONSTRUCTOR_NAME
    is KaPropertyAccessorSymbol -> getByteCodeAccessorName(symbol)

    else -> null
}

@ApiStatus.Internal
context(session: KaSession)
fun getByteCodeMethodName(symbol: KaNamedFunctionSymbol): String {
    val localFunPrefix = if (symbol.isLocal) {
        generateSequence(symbol) { if (it.isLocal) it.containingSymbol as? KaNamedFunctionSymbol else null }
            .drop(1).toList().map { it.name.asString() }
            .reversed().joinToString("$", postfix = "$")
    } else ""
    // Containing function JvmName annotation does not affect a local function name
    val jvmName = symbol.annotations.jvmName()
    val actualName = jvmName ?: symbol.name.asString()
    return "$localFunPrefix$actualName"
}

/**
 * Returns the JVM name of [accessor] without the `internal` and the value class mangling, like [getByteCodeMethodName].
 */
context(session: KaSession)
private fun getByteCodeAccessorName(accessor: KaPropertyAccessorSymbol): String? {
    val property = accessor.containingSymbol as? KaPropertySymbol ?: return null
    if (property is KaSyntheticJavaPropertySymbol) return accessor.javaMethodName
    return accessor.annotations.jvmName() ?: getAccessorNameWithoutJvmName(accessor)
}

/** Returns the name of [accessor] that the compiler makes from the property name, for example `getX`. A `@JvmName` has no effect on it. */
context(session: KaSession)
internal fun getAccessorNameWithoutJvmName(accessor: KaPropertyAccessorSymbol): String? {
    val name = (accessor.containingSymbol as? KaPropertySymbol)?.name?.identifierOrNullIfSpecial ?: return null
    return if (accessor is KaPropertyGetterSymbol) JvmAbi.getterName(name) else JvmAbi.setterName(name)
}

internal fun Iterable<KaAnnotation>.jvmName(): String? = this
    .filter { it.classId?.asFqNameString() == "kotlin.jvm.JvmName" }
    .firstNotNullOfOrNull {
        it.arguments.singleOrNull { a -> a.name.asString() == "name" }
            ?.expression?.asSafely<KaAnnotationValue.ConstantValue>()
            ?.value?.asSafely<KaConstantValue.StringValue>()?.value
    }

@ApiStatus.Internal
fun isInlineClass(symbol: KaDeclarationSymbol?): Boolean = symbol is KaNamedClassSymbol && symbol.isInline

@ApiStatus.Internal
context(session: KaSession)
fun getClassName(declaration: KtDeclaration): String? {
    val symbol = declaration.symbol as? KaFunctionSymbol ?: return null
    return getJvmInternalClassName(symbol)?.internalNameToFqn()
}

@ApiStatus.Internal
context(session: KaSession)
fun getJvmInternalClassName(symbol: KaCallableSymbol): String? {
    val classOrObject = getContainingClassOrObjectSymbol(symbol)
    if (classOrObject != null) {
        return classOrObject.getJvmInternalName()
    }
    val fileSymbol = symbol.containingFile ?: return null
    val file = fileSymbol.psi as? KtFile ?: return null
    if (file.isCompiled) {
        return file.javaFileFacadeFqName.asString().fqnToInternalName()
    }

    return JvmFileClassUtil.getFileClassInfoNoResolve(file).facadeClassFqName.asString().fqnToInternalName()
}

@ApiStatus.Internal
fun KaClassSymbol.getJvmInternalName(): String? {
    val classId = classId ?: return null
    val internalName = JvmClassName.internalNameByClassId(classId)
    if (internalName == "kotlin/Any") return "java/lang/Object"
    return internalName
}

@ApiStatus.Internal
context(session: KaSession)
fun getContainingClassOrObjectSymbol(symbol: KaCallableSymbol): KaClassSymbol? {
    var containerSymbol = symbol.containingSymbol
    while (containerSymbol != null) {
        if (containerSymbol is KaClassSymbol) return containerSymbol
        containerSymbol = containerSymbol.containingDeclaration
    }
    return null
}

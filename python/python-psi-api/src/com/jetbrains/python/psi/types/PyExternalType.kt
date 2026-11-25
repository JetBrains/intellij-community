// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

/**
 * The base interface for a type that a plugin implements outside the native type engine.
 *
 * A plugin implements this interface instead of [PyType], for example for a type of a Java class in Jython
 * or for a type of a template variable. The native engine does not know the meaning of such a type.
 * It resolves the members of the type through [resolveMember] and shows the type by its [name].
 * The type checker matches the type through its other interfaces, such as [PyCallableType], or through a type checker extension.
 *
 * This interface does not mean a type from an external type engine, such as a language server.
 * Such an engine gives its results as native types.
 */
interface PyExternalType : PyType

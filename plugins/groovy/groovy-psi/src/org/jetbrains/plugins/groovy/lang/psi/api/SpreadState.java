// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.psi.api;

import com.intellij.openapi.util.Key;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiType;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.groovy.lang.psi.impl.statements.expressions.TypesUtil;
import org.jetbrains.plugins.groovy.lang.psi.util.CompileStaticUtil;

/**
* @author Max Medvedev
*/
public final class SpreadState {
  public static final Key<SpreadState> SPREAD_STATE = Key.create("Spread state");

  private final @Nullable SpreadState innerState;

  private SpreadState(@Nullable SpreadState state) {
    innerState = state;
  }

  public @Nullable SpreadState getInnerState() {
    return innerState;
  }

  public static SpreadState create(@Nullable SpreadState state) {
    return new SpreadState(state);
  }

  public static @Nullable PsiType apply(@Nullable PsiType item, @Nullable SpreadState state, PsiElement context) {
    if (state == null) return item;
    item = TypesUtil.boxPrimitiveType(item, context.getManager(), context.getResolveScope());
    JavaPsiFacade facade = JavaPsiFacade.getInstance(context.getProject());
    String name = CompileStaticUtil.isCompileStatic(context) ? CommonClassNames.JAVA_UTIL_LIST : CommonClassNames.JAVA_UTIL_ARRAY_LIST;
    PsiClass collection = facade.findClass(name, context.getResolveScope());
    if (collection == null) return null;
    return apply(facade.getElementFactory().createType(collection, item), state.getInnerState(), context);
  }
}

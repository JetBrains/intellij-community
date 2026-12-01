// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.intention.valvar.from;

import com.intellij.psi.PsiVariable;
import de.plushnikov.intellij.plugin.LombokClassNames;

public final class ReplaceVarWithExplicitTypeIntentionAction extends AbstractReplaceVariableWithExplicitTypeIntentionAction {

  public ReplaceVarWithExplicitTypeIntentionAction() {
    super(LombokClassNames.VAR);
  }

  @Override
  protected void executeAfterReplacing(PsiVariable psiVariable) {

  }
}

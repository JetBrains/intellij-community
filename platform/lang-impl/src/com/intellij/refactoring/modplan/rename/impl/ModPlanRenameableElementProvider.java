// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename.impl;

import com.intellij.model.SymbolPointer;
import com.intellij.refactoring.modplan.ModPlanRenameableElement;
import com.intellij.refactoring.modplan.rename.ModPlanBridgeRenameProvider;
import com.intellij.refactoring.rename.RenamePsiElementProcessor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Renames a {@link ModPlanRenameableElement} that the default processor renames in the legacy rename, in any language. The element gives
 * the edits of its name, see {@link com.intellij.refactoring.modplan.rename.ModPlanRenameProviderBase#createDeclarationEdits}, and the
 * references get the new name.
 */
@ApiStatus.Internal
final class ModPlanRenameableElementProvider extends ModPlanBridgeRenameProvider {
  ModPlanRenameableElementProvider() {
    super(RenamePsiElementProcessor.DEFAULT);
  }

  @Override
  public boolean isOwner(@NotNull SymbolPointer subject) {
    return subject.element() instanceof ModPlanRenameableElement && super.isOwner(subject);
  }
}

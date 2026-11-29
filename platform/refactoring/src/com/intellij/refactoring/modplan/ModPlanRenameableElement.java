// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan;

import com.intellij.util.concurrency.annotations.RequiresReadLock;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * A fake element, such as a {@link com.intellij.psi.impl.RenameableFakePsiElement}, that the ModPlan rename can rename. The engine
 * writes on copies, and a copy has no fake element, so the {@code setName} of the element cannot run there. The element gives the edits
 * that write its new name on the copies of the physical elements that keep the name.
 */
@ApiStatus.Experimental
public interface ModPlanRenameableElement {
  /**
   * @return the edits that write {@code newName}, as the {@code setName} of the element writes it, see {@link ModPlanEdit#update}; empty
   * if the {@code setName} writes nothing, so that only the references get the new name
   */
  @RequiresReadLock
  @NotNull List<ModPlanEdit> createNameEdits(@NotNull String newName);
}

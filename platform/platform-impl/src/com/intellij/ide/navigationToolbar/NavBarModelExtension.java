// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.navigationToolbar;

import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DataKey;
import com.intellij.openapi.actionSystem.DataMap;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.actionSystem.DataSnapshot;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.util.Processor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.Collection;

/**
 * The interface has a default implementation ({@link DefaultNavBarExtension}) which is normally registered as last.
 * That means that custom implementations are called before the default one - with the exception of {@link #adjustElement(PsiElement)}
 * method, for which the order is reverse.
 *
 * @author anna
 */
public interface NavBarModelExtension {
  ExtensionPointName<NavBarModelExtension> EP_NAME = ExtensionPointName.create("com.intellij.navbar");

  @ApiStatus.Internal
  Key<Boolean> IGNORE_IN_NAVBAR = Key.create("IGNORE_IN_NAVBAR");

  default @Nullable Icon getIcon(Object object) { return null; }

  default @Nullable @Nls String getPresentableText(Object object, boolean forPopup) {
    return getPresentableText(object);
  }

  @Nullable
  @Nls
  String getPresentableText(Object object);

  @Nullable
  PsiElement getParent(PsiElement psiElement);

  @Nullable
  PsiElement adjustElement(@NotNull PsiElement psiElement);

  @NotNull
  Collection<VirtualFile> additionalRoots(Project project);

  default void uiDataSnapshot(@NotNull DataSink sink, @NotNull DataSnapshot snapshot) {
  }

  /**
   * The id of the group that the navigation bar shows as its context menu, or {@code null} to leave the answer to the
   * next extension. The first answer wins, and with no answer the bar shows the platform group. A
   * {@link com.intellij.openapi.actionSystem.DefaultActionGroup} that is registered with no child and keeps the
   * {@code getChildren} of that class gives the bar no context menu.
   * <p>
   * The bar calls this method on a background thread in a read action.
   *
   * @noinspection LambdaUnfriendlyMethodOverload
   */
  default @Nullable String getPopupMenuGroup(@NotNull DataContext dataContext) { return null; }

  /** @noinspection LambdaUnfriendlyMethodOverload*/
  default PsiElement getLeafElement(@NotNull DataMap dataProvider) {
    return getLeafElement((DataContext)dataId -> dataProvider.get(DataKey.create(dataId)));
  }

  /**
   * @noinspection LambdaUnfriendlyMethodOverload, unused
   * @deprecated Use {@link #getLeafElement(DataMap)} instead
   */
  @Deprecated(forRemoval = true)
  default PsiElement getLeafElement(@NotNull DataContext dataContext) {
    return null;
  }

  default boolean processChildren(Object object, Object rootElement, Processor<Object> processor) {
    return true;
  }

  default boolean normalizeChildren() {
    return true;
  }

  @ApiStatus.Internal
  default Boolean shouldExpandOnClick(PsiElement psiElement) {
    return null;
  }

  /**
   * Tells if the directory is a module content root: the nav bar then shows it in bold, with the module icon.
   * The first extension with a non-null answer wins. Return {@code null} to leave the decision to the other extensions,
   * and to the project model when all of them return {@code null}.
   */
  @ApiStatus.Internal
  default @Nullable Boolean isModuleContentRoot(@NotNull PsiDirectory directory) {
    return null;
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.codeInspection.options.OptionController;
import com.intellij.codeInspection.options.OptionControllerProvider;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkModificator;
import com.intellij.openapi.roots.AnnotationOrderRootType;
import com.intellij.openapi.roots.JavaModuleExternalPaths;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.backend.workspace.WorkspaceModel;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.util.ArrayUtil;
import com.intellij.workspaceModel.ide.legacyBridge.LibraryBridgesKt;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Configures external annotation roots for the module, library or SDK that contains the file. */
final class OrderEntryConfigurationProvider implements OptionControllerProvider {
  @Override
  public @NotNull OptionController forContext(@NotNull PsiElement context) {
    VirtualFile file = PsiUtilCore.getVirtualFile(context);
    if (file == null) return OptionController.empty();

    Project project = context.getProject();
    ProjectFileIndex index = ProjectFileIndex.getInstance(project);
    if (index.isInSourceContent(file)) {
      Module module = index.getModuleForFile(file);
      if (module != null) {
        return externalAnnotations(
          () -> List.of(JavaModuleExternalPaths.getInstance(module).getExternalAnnotationsUrls()),
          urls -> ModuleRootModificationUtil.updateModel(module, model ->
            model.getModuleExtension(JavaModuleExternalPaths.class).setExternalAnnotationUrls(ArrayUtil.toStringArray(urls))));
      }
    }

    OrderRootType type = AnnotationOrderRootType.getInstance();
    var snapshot = WorkspaceModel.getInstance(project).getCurrentSnapshot();
    for (var entity : index.findContainingLibraries(file)) {
      Library library = LibraryBridgesKt.findLibraryBridge(entity.getSymbolicId(), snapshot, project);
      if (library == null) continue;
      return externalAnnotations(() -> List.of(library.getUrls(type)), urls -> {
        Library.ModifiableModel model = library.getModifiableModel();
        for (String url : model.getUrls(type)) {
          model.removeRoot(url, type);
        }
        urls.forEach(url -> model.addRoot(url, type));
        model.commit();
      });
    }
    for (var entity : index.findContainingSdks(file)) {
      Sdk sdk = ProjectJdkTable.getInstance(project).findJdk(entity.getName(), entity.getType());
      if (sdk == null) continue;
      return externalAnnotations(() -> List.of(sdk.getRootProvider().getUrls(type)), urls -> {
        SdkModificator model = sdk.getSdkModificator();
        model.removeRoots(type);
        urls.forEach(url -> model.addRoot(url, type));
        model.commitChanges();
      });
    }
    return OptionController.empty();
  }

  private static @NotNull OptionController externalAnnotations(@NotNull Supplier<List<String>> getter,
                                                               @NotNull Consumer<List<String>> setter) {
    return OptionController.empty().onValue("externalAnnotations", getter, urls -> WriteAction.run(() -> setter.accept(urls)));
  }

  @Override
  public @NotNull String name() {
    return "OrderEntryConfiguration";
  }
}

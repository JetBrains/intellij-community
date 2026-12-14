// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.roots.AnnotationOrderRootType;
import com.intellij.openapi.roots.JavaModuleExternalPaths;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.PersistentOrderRootType;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.backend.workspace.VirtualFileUrls;
import com.intellij.platform.workspace.storage.url.VirtualFileUrl;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiModifierListOwner;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.LibraryBridgeImpl;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class ReadableExternalAnnotationsManager extends BaseExternalAnnotationsManager {
  private @Nullable Set<VirtualFile> myAnnotationsRoots;

  public ReadableExternalAnnotationsManager(PsiManager psiManager) {
    super(psiManager);
  }

  @Override
  protected boolean hasAnyAnnotationsRoots() {
    return !initRoots().isEmpty();
  }

  private synchronized @NotNull Set<VirtualFile> initRoots() {
    if (myAnnotationsRoots == null) {
      myAnnotationsRoots = new HashSet<>();
      final Module[] modules = ModuleManager.getInstance(myPsiManager.getProject()).getModules();
      for (Module module : modules) {
        for (OrderEntry entry : ModuleRootManager.getInstance(module).getOrderEntries()) {
          final VirtualFile[] files = AnnotationOrderRootType.getFiles(entry);
          if (files.length > 0) {
            Collections.addAll(myAnnotationsRoots, files);
          }
        }
      }
    }
    return myAnnotationsRoots;
  }

  @Override
  protected @NotNull List<VirtualFile> getExternalAnnotationsRoots(@NotNull VirtualFile libraryFile) {
    if (!hasAnyAnnotationsRoots()) {
      return Collections.emptyList();
    }
    Set<VirtualFile> result = new LinkedHashSet<>(getConfiguredAnnotationRoots(libraryFile));
    ContainerUtil.addIfNotNull(result, getAdditionalAnnotationRoot());
    return new ArrayList<>(result);
  }

  /**
   * Returns the annotation roots of the module, the libraries and the SDKs that contain {@code file}.
   */
  protected final @NotNull List<VirtualFile> getConfiguredAnnotationRoots(@NotNull VirtualFile file) {
    Set<VirtualFile> result = new LinkedHashSet<>();
    Module module = getFileIndex().getModuleForFile(file);
    if (module != null) {
      Collections.addAll(result, ModuleRootManager.getInstance(module).getModuleExtension(JavaModuleExternalPaths.class).getExternalAnnotationsRoots());
    }
    for (List<VirtualFileUrl> urls : getLibraryAndSdkAnnotationRootUrls(file)) {
      for (VirtualFileUrl url : urls) {
        ContainerUtil.addIfNotNull(result, VirtualFileUrls.getVirtualFile(url));
      }
    }
    return new ArrayList<>(result);
  }

  /**
   * Returns {@code true} if the module, a library or an SDK that contains {@code file} has an annotation root.
   * The directory of the root can be absent.
   */
  protected final boolean hasConfiguredAnnotationRootUrl(@NotNull VirtualFile file) {
    Module module = getFileIndex().getModuleForFile(file);
    if (module != null &&
        ModuleRootManager.getInstance(module).getModuleExtension(JavaModuleExternalPaths.class).getExternalAnnotationsUrls().length != 0) {
      return true;
    }
    return ContainerUtil.exists(getLibraryAndSdkAnnotationRootUrls(file), urls -> !urls.isEmpty());
  }

  /**
   * Returns one list for each library and each SDK that contains {@code file}.
   * The list holds the annotation roots of that library or SDK.
   */
  private @NotNull List<List<VirtualFileUrl>> getLibraryAndSdkAnnotationRootUrls(@NotNull VirtualFile file) {
    ProjectFileIndex fileIndex = getFileIndex();
    var libraryRootType = LibraryBridgeImpl.Companion.toLibraryRootType(AnnotationOrderRootType.getInstance());
    var sdkRootName = ((PersistentOrderRootType)AnnotationOrderRootType.getInstance()).getSdkRootName();
    List<List<VirtualFileUrl>> result = new ArrayList<>();
    for (var library : fileIndex.findContainingLibraries(file)) {
      result.add(ContainerUtil.mapNotNull(library.getRoots(), root -> root.getType().equals(libraryRootType) ? root.getUrl() : null));
    }
    for (var sdk : fileIndex.findContainingSdks(file)) {
      result.add(ContainerUtil.mapNotNull(sdk.getRoots(), root -> root.getType().getName().equals(sdkRootName) ? root.getUrl() : null));
    }
    return result;
  }

  private @NotNull ProjectFileIndex getFileIndex() {
    return ProjectRootManager.getInstance(myPsiManager.getProject()).getFileIndex();
  }

  protected @Nullable VirtualFile getAdditionalAnnotationRoot() {
    return null;
  }


  @Override
  protected synchronized void dropCache() {
    myAnnotationsRoots = null;
    super.dropCache();
  }

  public boolean isUnderAnnotationRoot(VirtualFile file) {
    return VfsUtilCore.isUnder(file, initRoots());
  }

  @Override
  public boolean hasConfiguredAnnotationRoot(@NotNull PsiModifierListOwner owner) {
    VirtualFile file = PsiUtilCore.getVirtualFile(owner);
    if (file == null) {
      return false;
    }
    return ContainerUtil.exists(getLibraryAndSdkAnnotationRootUrls(file), urls -> ContainerUtil.count(urls, url -> {
      VirtualFile root = VirtualFileUrls.getVirtualFile(url);
      return root != null && root.isInLocalFileSystem();
    }) == 1);
 }
}

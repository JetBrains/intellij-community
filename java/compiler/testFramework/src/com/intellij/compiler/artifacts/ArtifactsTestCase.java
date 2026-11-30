// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorEx;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactsStructureConfigurableContext;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactManager;
import com.intellij.packaging.artifacts.ArtifactType;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.packaging.elements.CompositePackagingElement;
import com.intellij.packaging.elements.PackagingElementResolvingContext;
import com.intellij.packaging.impl.artifacts.PlainArtifactType;
import com.intellij.testFramework.JavaProjectTestCase;
import com.intellij.testFramework.PsiTestUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/**
 * @deprecated Use {@link ArtifactsTestFixture} in a JUnit 6 test: {@code artifactsTestFixture(projectFixture)}.
 */
@Deprecated
public abstract class ArtifactsTestCase extends JavaProjectTestCase {
  protected boolean mySetupModule;

  protected final ArtifactManager getArtifactManager() {
    return ArtifactManager.getInstance(myProject);
  }

  @Override
  protected void setUpModule() {
    if (mySetupModule) {
      super.setUpModule();
    }
  }

  protected void deleteArtifact(@NotNull Artifact artifact) {
    ModifiableArtifactModel model = getArtifactManager().createModifiableModel();
    model.removeArtifact(artifact);
    commitModel(model);
  }

  protected static void commitModel(@NotNull ModifiableArtifactModel model) {
    WriteAction.runAndWait(() -> model.commit());
  }

  protected final Artifact rename(Artifact artifact, String newName) {
    final ModifiableArtifactModel model = getArtifactManager().createModifiableModel();
    model.getOrCreateModifiableArtifact(artifact).setName(newName);
    commitModel(model);
    return artifact;
  }

  protected final @NotNull Artifact addArtifact(String name) {
    return addArtifact(name, null);
  }

  protected final @NotNull Artifact addArtifact(String name, CompositePackagingElement<?> root) {
    return getArtifactManager().addArtifact(name, PlainArtifactType.getInstance(), root);
  }

  protected final @NotNull Artifact addArtifact(String name, ArtifactType type, CompositePackagingElement<?> root) {
    return getArtifactManager().addArtifact(name, type, root);
  }

  protected final PackagingElementResolvingContext getContext() {
    return ArtifactManager.getInstance(myProject).getResolvingContext();
  }

  public static void renameFile(final VirtualFile file, final String newName) {
    try {
      WriteAction.runAndWait(() -> file.rename(JavaProjectTestCase.class, newName));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  protected Module addModule(@NotNull String moduleName, @Nullable VirtualFile sourceRoot) {
    return WriteAction.computeAndWait(() -> {
      final Module module = createModule(moduleName);
      if (sourceRoot != null) {
        PsiTestUtil.addSourceContentToRoots(module, sourceRoot);
      }
      ModuleRootModificationUtil.setModuleSdk(module, getTestProjectJdk());
      return module;
    });
  }

  public static class MockPackagingEditorContext extends TestPackagingEditorContext {
    public MockPackagingEditorContext(ArtifactsStructureConfigurableContext parent, final ArtifactEditorEx editor) {
      super(parent, editor);
    }
  }

  public final class MockArtifactsStructureConfigurableContext extends TestArtifactsStructureConfigurableContext {
    public MockArtifactsStructureConfigurableContext() {
      super(myProject);
    }
  }
}

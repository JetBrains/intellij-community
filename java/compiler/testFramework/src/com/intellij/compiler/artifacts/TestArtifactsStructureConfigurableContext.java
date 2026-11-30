// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts;

import com.intellij.facet.impl.DefaultFacetsProvider;
import com.intellij.openapi.module.ModifiableModuleModel;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.ui.configuration.DefaultModulesProvider;
import com.intellij.openapi.roots.ui.configuration.FacetsProvider;
import com.intellij.openapi.roots.ui.configuration.ModulesProvider;
import com.intellij.openapi.roots.ui.configuration.ProjectStructureConfigurable;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorManifestFileProvider;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorSettings;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactProjectStructureElement;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactsStructureConfigurableContext;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactManager;
import com.intellij.packaging.artifacts.ArtifactModel;
import com.intellij.packaging.artifacts.ArtifactType;
import com.intellij.packaging.artifacts.ModifiableArtifact;
import com.intellij.packaging.artifacts.ModifiableArtifactModel;
import com.intellij.packaging.elements.CompositePackagingElement;
import com.intellij.packaging.elements.ManifestFileProvider;
import com.intellij.packaging.impl.artifacts.PlainArtifactType;
import com.intellij.packaging.impl.elements.ManifestFileUtil;
import com.intellij.packaging.ui.ArtifactEditor;
import com.intellij.packaging.ui.ManifestFileConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;

import java.util.HashMap;
import java.util.Map;

/**
 * An artifacts structure context of the project structure dialog, without the dialog.
 * It collects the artifact changes in one modifiable model. {@link #commitModel()} commits them.
 */
@TestOnly
public class TestArtifactsStructureConfigurableContext implements ArtifactsStructureConfigurableContext {
  private final Project myProject;
  private ModifiableArtifactModel myModifiableModel;
  private final Map<Module, ModifiableRootModel> myModifiableRootModels = new HashMap<>();
  private final Map<CompositePackagingElement<?>, ManifestFileConfiguration> myManifestFiles =
    new HashMap<>();
  private final ManifestFileProvider myManifestFileProvider = new ArtifactEditorManifestFileProvider(this);

  public TestArtifactsStructureConfigurableContext(@NotNull Project project) {
    myProject = project;
  }

  @Override
  @NotNull
  public ModifiableArtifactModel getOrCreateModifiableArtifactModel() {
    if (myModifiableModel == null) {
      myModifiableModel = ArtifactManager.getInstance(myProject).createModifiableModel();
    }
    return myModifiableModel;
  }

  @Override
  public ModifiableModuleModel getModifiableModuleModel() {
    return null;
  }

  @Override
  @NotNull
  public ModifiableRootModel getOrCreateModifiableRootModel(@NotNull Module module) {
    ModifiableRootModel model = myModifiableRootModels.get(module);
    if (model == null) {
      model = ModuleRootManager.getInstance(module).getModifiableModel();
      myModifiableRootModels.put(module, model);
    }
    return model;
  }

  @Override
  public ArtifactEditorSettings getDefaultSettings() {
    return new ArtifactEditorSettings();
  }

  @Override
  public @NotNull ProjectStructureConfigurable getProjectStructureConfigurable() {
    return ProjectStructureConfigurable.getInstance(myProject);
  }

  @Override
  @NotNull
  public Project getProject() {
    return myProject;
  }

  @Override
  @NotNull
  public ArtifactModel getArtifactModel() {
    if (myModifiableModel != null) {
      return myModifiableModel;
    }
    return ArtifactManager.getInstance(myProject);
  }

  public void commitModel() {
    if (myModifiableModel != null) {
      myModifiableModel.commit();
    }
  }

  @Override
  @NotNull
  public ModulesProvider getModulesProvider() {
    return new DefaultModulesProvider(myProject);
  }

  @Override
  @NotNull
  public FacetsProvider getFacetsProvider() {
    return DefaultFacetsProvider.INSTANCE;
  }

  @Override
  public Library findLibrary(@NotNull String level, @NotNull String libraryName) {
    return ArtifactManager.getInstance(myProject).getResolvingContext().findLibrary(level, libraryName);
  }

  @NotNull
  @Override
  public ManifestFileProvider getManifestFileProvider() {
    return myManifestFileProvider;
  }

  @Override
  public ManifestFileConfiguration getManifestFile(CompositePackagingElement<?> element, ArtifactType artifactType) {
    final VirtualFile manifestFile = ManifestFileUtil.findManifestFile(element, this, PlainArtifactType.getInstance());
    if (manifestFile == null) {
      return null;
    }

    ManifestFileConfiguration configuration = myManifestFiles.get(element);
    if (configuration == null) {
      configuration = ManifestFileUtil.createManifestFileConfiguration(manifestFile);
      myManifestFiles.put(element, configuration);
    }
    return configuration;
  }

  @Override
  public CompositePackagingElement<?> getRootElement(@NotNull Artifact artifact) {
    return artifact.getRootElement();
  }

  @Override
  public void editLayout(@NotNull Artifact artifact, Runnable action) {
    final ModifiableArtifact modifiableArtifact = getOrCreateModifiableArtifactModel().getOrCreateModifiableArtifact(artifact);
    modifiableArtifact.setRootElement(artifact.getRootElement());
    action.run();
  }

  @Override
  public ArtifactEditor getOrCreateEditor(Artifact artifact) {
    throw new UnsupportedOperationException("'getOrCreateEditor' not implemented in " + getClass().getName());
  }

  @Override
  @NotNull
  public Artifact getOriginalArtifact(@NotNull Artifact artifact) {
    if (myModifiableModel != null) {
      return myModifiableModel.getOriginalArtifact(artifact);
    }
    return artifact;
  }

  @Override
  public void queueValidation(Artifact artifact) {
  }

  @Override
  @NotNull
  public ArtifactProjectStructureElement getOrCreateArtifactElement(@NotNull Artifact artifact) {
    throw new UnsupportedOperationException("'getOrCreateArtifactElement' not implemented in " + getClass().getName());
  }
}

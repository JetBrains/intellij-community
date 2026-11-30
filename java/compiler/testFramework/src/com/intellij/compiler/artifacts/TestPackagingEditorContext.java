// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts;

import com.intellij.facet.Facet;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorContextImpl;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorEx;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactsStructureConfigurableContext;
import com.intellij.packaging.artifacts.Artifact;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An artifact editor context that shows no UI: the select methods do nothing, and the choose methods return all the given items.
 */
@TestOnly
public class TestPackagingEditorContext extends ArtifactEditorContextImpl {
  public TestPackagingEditorContext(ArtifactsStructureConfigurableContext parent, final ArtifactEditorEx editor) {
    super(parent, editor);
  }

  @Override
  public void selectArtifact(@NotNull Artifact artifact) {
  }

  @Override
  public void selectFacet(@NotNull Facet<?> facet) {
  }

  @Override
  public void selectModule(@NotNull Module module) {
  }

  @Override
  public void selectLibrary(@NotNull Library library) {
  }

  @Override
  public void queueValidation() {
  }

  @Override
  public List<Artifact> chooseArtifacts(List<? extends Artifact> artifacts, String title) {
    return new ArrayList<>(artifacts);
  }

  @Override
  public List<Module> chooseModules(List<? extends Module> modules, String title) {
    return new ArrayList<>(modules);
  }

  @Override
  public List<Library> chooseLibraries(String title) {
    return Collections.emptyList();
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.dom.impl;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.injected.editor.VirtualFileWindow;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.psi.PsiManager;
import com.intellij.psi.xml.XmlFile;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.xml.DomElement;
import com.intellij.util.xml.DomUtil;
import com.intellij.util.xml.XmlName;
import com.intellij.util.xml.reflect.CustomDomChildrenDescription;
import com.intellij.util.xml.reflect.DomExtender;
import com.intellij.util.xml.reflect.DomExtensionsRegistrar;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.idea.devkit.dom.Extension;
import org.jetbrains.idea.devkit.dom.ExtensionPoint;
import org.jetbrains.idea.devkit.dom.Extensions;
import org.jetbrains.idea.devkit.dom.IdeaPlugin;
import org.jetbrains.idea.devkit.dom.index.ExtensionPointIndex;
import org.jetbrains.idea.devkit.dom.index.PluginIdDependenciesIndex;
import org.jetbrains.idea.devkit.dom.index.PluginIdModuleIndex;
import org.jetbrains.idea.devkit.inspections.DescriptorTopologyKt;
import org.jetbrains.idea.devkit.inspections.ProductionXIncludeEdge;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static java.util.Collections.singleton;

public final class ExtensionsDomExtender extends DomExtender<Extensions> {
  private static final DomExtender<Extension> EXTENSION_EXTENDER = new ExtensionDomExtender();

  @Override
  public boolean supportsStubs() {
    return false;
  }

  @Override
  public void registerExtensions(final @NotNull Extensions extensions, final @NotNull DomExtensionsRegistrar registrar) {
    Project project = extensions.getManager().getProject();
    if (DumbService.isDumb(project)) return;

    VirtualFile currentFile = getVirtualFile(extensions);
    if (currentFile == null) return;
    Set<VirtualFile> files = switch (currentFile) {
      case VirtualFileWithId ignored -> getVisibleFiles(project, currentFile);
      // injected code, consider it the context of all project files:
      case VirtualFileWindow ignored -> new LinkedHashSet<>(PluginIdModuleIndex.getFiles(project, ""));
      default -> null;
    };
    if (files == null) return;

    String epPrefix = extensions.getEpPrefix();
    Map<String, Supplier<ExtensionPoint>> points = ExtensionPointIndex.getExtensionPoints(project, files, epPrefix);

    for (Map.Entry<String, Supplier<ExtensionPoint>> entry : points.entrySet()) {
      registrar.registerCollectionChildrenExtension(new XmlName(entry.getKey().substring(epPrefix.length())), Extension.class)
        .setDeclaringDomElement(entry.getValue())
        .addExtender(EXTENSION_EXTENDER);
    }

    // "fallback" extension
    registrar.registerCustomChildrenExtension(Extensions.UnresolvedExtension.class, new CustomDomChildrenDescription.TagNameDescriptor());
  }

  private static @Nullable VirtualFile getVirtualFile(DomElement domElement) {
    return DomUtil.getFile(domElement).getOriginalFile().getVirtualFile();
  }

  private static Set<VirtualFile> getVisibleFiles(Project project, @NotNull VirtualFile file) {
    Set<VirtualFile> result = new LinkedHashSet<>();
    collectFiles(project, file, result, new HashSet<>(), new HashSet<>());
    result.addAll(PluginIdModuleIndex.getFiles(project, ""));
    return result;
  }

  /**
   * Adds {@code file} and the descriptors of its dependencies to {@code result} in the registration order of the runtime.
   * The core plugin comes first, and a dependency comes before its dependents.
   */
  private static void collectFiles(Project project,
                                   @NotNull VirtualFile file,
                                   Set<VirtualFile> result,
                                   Set<VirtualFile> visited,
                                   Set<String> processedDeps) {
    ProgressManager.checkCanceled();
    if (!visited.add(file)) {
      return;
    }

    for (String id : getDependencies(project, file)) {
      if (!processedDeps.add(id)) continue;
      for (VirtualFile dep : PluginIdModuleIndex.getFiles(project, id)) {
        collectFiles(project, dep, result, visited, processedDeps);
      }
    }
    result.add(file);
  }

  static Collection<String> getDependencies(IdeaPlugin ideaPlugin) {
    final VirtualFile currentFile = getVirtualFile(ideaPlugin);
    if (currentFile == null) {
      return Collections.emptySet();
    }

    final Project project = ideaPlugin.getManager().getProject();
    return getDependencies(project, currentFile);
  }

  /**
   * Returns the plugin ids that {@code currentFile} can see. The implicit core plugin comes first.
   */
  private static Collection<String> getDependencies(Project project, @NotNull VirtualFile currentFile) {
    Set<String> result = new LinkedHashSet<>();
    result.add(PluginManagerCore.CORE_PLUGIN_ID);

    result.addAll(PluginIdDependenciesIndex.getPluginAndDependsIds(project, singleton(currentFile)));

    final String pluginId = PluginIdDependenciesIndex.getPluginId(project, currentFile);
    if (pluginId != null) {
      result.remove(pluginId);
      return result;
    }

    Set<VirtualFile> includingAndDependsFiles = new HashSet<>();
    if (PsiManager.getInstance(project).findFile(currentFile) instanceof XmlFile xmlFile) {
      for (ProductionXIncludeEdge edge : DescriptorTopologyKt.findProductionXIncludeEdges(xmlFile)) {
        ContainerUtil.addIfNotNull(includingAndDependsFiles, edge.getIncluder().getVirtualFile());
      }
    }

    final Collection<VirtualFile> dependsToFiles = PluginIdDependenciesIndex.findDependsTo(project, currentFile);
    includingAndDependsFiles.addAll(dependsToFiles);

    if (includingAndDependsFiles.isEmpty()) {
      return result;
    }

    final Set<String> ids = PluginIdDependenciesIndex.getPluginAndDependsIds(project, includingAndDependsFiles);
    result.addAll(ids);
    return result;
  }

}

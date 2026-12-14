// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.projectView.impl.nodes;

import com.intellij.codeInsight.multiverse.CodeInsightContexts;
import com.intellij.ide.projectView.NodeSortOrder;
import com.intellij.ide.projectView.NodeSortSettings;
import com.intellij.ide.projectView.PresentationData;
import com.intellij.ide.projectView.ViewSettings;
import com.intellij.ide.projectView.impl.CompoundIconProvider;
import com.intellij.ide.projectView.impl.ProjectRootsUtil;
import com.intellij.ide.util.treeView.AbstractTreeNode;
import com.intellij.ide.util.treeView.PathElementIdProvider;
import com.intellij.idea.ActionsBundle;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleGrouperKt;
import com.intellij.openapi.module.ModuleType;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.roots.ui.configuration.ProjectSettingsService;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.NewVirtualFile;
import com.intellij.platform.eel.provider.EelPathDescriptorKt;
import com.intellij.platform.eel.provider.LocalEelDescriptor;
import com.intellij.platform.workspace.jps.entities.LibraryEntity;
import com.intellij.platform.workspace.jps.entities.SdkEntity;
import com.intellij.pom.NavigatableWithText;
import com.intellij.projectImport.ProjectAttachProcessor;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.impl.file.PsiDirectoryFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.ArrayUtil;
import com.intellij.util.IconUtil;
import com.intellij.util.PlatformUtils;
import com.intellij.util.SlowOperations;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.SmartHashSet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.intellij.openapi.vfs.newvfs.NewVirtualFile.asCacheAvoiding;

public class PsiDirectoryNode extends BasePsiNode<PsiDirectory> implements NavigatableWithText, PathElementIdProvider, NodeWithMeasurableExpand {
  // the chain from a parent directory to this one usually contains only one virtual file
  private final Set<VirtualFile> chain = new SmartHashSet<>();

  private final PsiFileSystemItemFilter myFilter;

  public PsiDirectoryNode(Project project, @NotNull PsiDirectory value, ViewSettings viewSettings) {
    this(project, value, viewSettings, null);
  }

  public PsiDirectoryNode(Project project, @NotNull PsiDirectory value, ViewSettings viewSettings, @Nullable PsiFileSystemItemFilter filter) {
    super(project, value, viewSettings);
    myFilter = filter;
  }

  public PsiDirectoryNode(PsiDirectoryNode original) {
    super(original.getProject(), original.getValue(), original.getSettings());
    setParent(original.getParent());
    myFilter = original.getFilter();
  }

  public @Nullable PsiFileSystemItemFilter getFilter() {
    return myFilter;
  }

  protected boolean shouldShowModuleName() {
    return !PlatformUtils.isCidr();
  }

  protected boolean shouldShowSourcesRoot() {
    return true;
  }

  @Override
  public boolean shouldBeInitiallyExpanded() {
    return true;
  }

  @Override
  protected void updateImpl(@NotNull PresentationData data) {
    Project project = getProject();
    assert project != null : this;
    PsiDirectory psiDirectory = getValue();
    assert psiDirectory != null : this;
    VirtualFile directoryFile = getVirtualFile();
    assert directoryFile != null : this;
    Object parentValue = getParentValue();
    data.setTooltip(null);
    synchronized (chain) {
      if (chain.isEmpty()) {
        VirtualFile ancestor = getVirtualFile(parentValue);
        if (ancestor != null) {
          for (VirtualFile file = directoryFile; file != null && VfsUtilCore.isAncestor(ancestor, file, true); file = file.getParent()) {
            chain.add(file);
          }
        }
        if (chain.isEmpty()) chain.add(directoryFile);
      }
    }

    if (ProjectRootsUtil.isModuleContentRoot(directoryFile, project)) {
      ProjectFileIndex fi = ProjectRootManager.getInstance(project).getFileIndex();
      List<Module> modules;
      if (CodeInsightContexts.isSharedSourceSupportEnabled(project)) {
        modules = ContainerUtil.filter(fi.getModulesForFile(directoryFile, true), module -> !ModuleType.isInternal(module));
      }
      else {
        modules = Collections.singletonList(fi.getModuleForFile(directoryFile));
      }

      var directoryName = getPossiblyCompactedDirectoryName();
      data.setPresentableText(directoryName);
      if (!modules.isEmpty()) {
        if (!(parentValue instanceof Module)) {
          if (modules.size() == 1) {
            Module module = modules.iterator().next();
            if (!shouldShowModuleName()) {
              data.addText(directoryName + " ", SimpleTextAttributes.REGULAR_ATTRIBUTES);
            }
            else if (moduleNameMatchesDirectoryName(module, directoryFile, fi)) {
              data.addText(directoryName, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
            }
            else {
              data.addText(directoryName + " ", SimpleTextAttributes.REGULAR_ATTRIBUTES);
              data.addText("[" + module.getName() + "]", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
            }
          }
          else {
            // todo IJPL-339 implement this logic carefully, add support for internal module, support more nodes
            if (shouldShowModuleName()) {
              data.addText(directoryName + " ", SimpleTextAttributes.REGULAR_ATTRIBUTES);
              String moduleNames = "[" + StringUtil.join(modules, module -> module.getName(), ", ") + "]";
              data.addText(moduleNames, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
            }
            else {
              data.addText(directoryName, SimpleTextAttributes.REGULAR_ATTRIBUTES);
            }
          }
        }
        else {
          data.addText(directoryName, SimpleTextAttributes.REGULAR_ATTRIBUTES);
        }

        boolean shouldShowUrl = getSettings().isShowURL() && (parentValue instanceof Module || parentValue instanceof Project);
        data.setLocationString(ProjectViewDirectoryHelper.getInstance(project).getLocationString(psiDirectory,
                                                                                                 shouldShowUrl,
                                                                                                 shouldShowSourcesRoot(),
                                                                                                 shouldShowModuleName()));
        setupIcon(data, psiDirectory);

        return;
      }
    }

    String name = ProjectViewDirectoryHelper.getInstance(psiDirectory.getProject()).getNodeName(getSettings(), parentValue, psiDirectory);
    data.setPresentableText(name);
    data.setLocationString(ProjectViewDirectoryHelper.getInstance(project).getLocationString(psiDirectory, parentValue instanceof Project, false));

    setupIcon(data, psiDirectory);
  }

  private @NotNull String getPossiblyCompactedDirectoryName() {
    if (chain.isEmpty()) throw new IllegalStateException("The chain of compacted parent directories should be computed first");
    // Normally it's just one element, but when the Compact/Hide Empty/Middle Packages option is on,
    // there may be compacted directories in the chain.
    // Usually it's handled by the ProjectViewDirectoryHelper.getNodeName call above, but that only works for Java packages.
    // In exotic cases directories may be compacted even if they're content roots.
    // See BAZEL-1879 for example.
    return StringUtil.join(chain, VirtualFile::getName, ".");
  }

  @Override
  public @NotNull String getPathElementId() {
    if (shouldUseSimplifiedProjectTreeState()) {
      String name = getName();
      return name == null ? "<noname>" : name;
    }
    else {
      var value = getEqualityObject();
      return value == null ? "" : value.toString();
    }
  }

  @Override
  public @Nullable String getPathElementType() {
    if (shouldUseSimplifiedProjectTreeState()) {
      return GENERIC_PROJECT_VIEW_NODE_TYPE;
    } else {
      return null;
    }
  }

  protected static boolean canRealModuleNameBeHidden() {
    return Registry.is("ide.hide.real.module.name");
  }

  private static boolean moduleNameMatchesDirectoryName(@NotNull Module module, @NotNull VirtualFile directoryFile, @NotNull ProjectFileIndex fileIndex) {
    if (canRealModuleNameBeHidden()) return true;
    String moduleName = module.getName();
    String directoryName = directoryFile.getName();
    if (moduleName.equalsIgnoreCase(directoryName)) {
      return true;
    }
    if (ModuleGrouperKt.isQualifiedModuleNamesEnabled(module.getProject()) && StringUtil.endsWithIgnoreCase(moduleName, directoryName)) {
      int parentPrefixLength = moduleName.length() - directoryName.length() - 1;
      if (parentPrefixLength > 0 && moduleName.charAt(parentPrefixLength) == '.') {
        VirtualFile parentDirectory = directoryFile.getParent();
        if (ProjectRootsUtil.isModuleContentRoot(parentDirectory, module.getProject())) {
          Module parentModule = fileIndex.getModuleForFile(parentDirectory);
          if (parentModule != null && parentModule.getName().length() == parentPrefixLength
              && moduleName.startsWith(parentModule.getName())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  protected void setupIcon(PresentationData data, PsiDirectory psiDirectory) {
    final VirtualFile virtualFile = psiDirectory.getVirtualFile();
    if (PlatformUtils.isAppCode()) {
      final Icon icon = IconUtil.getIcon(virtualFile, 0, myProject);
      data.setIcon(icon);
    }
    else {
      Icon icon = CompoundIconProvider.findIcon(psiDirectory, 0);
      if (icon != null) data.setIcon(icon);
    }
  }

  @Override
  public Collection<AbstractTreeNode<?>> getChildrenImpl() {
    return ProjectViewDirectoryHelper.getInstance(myProject).getDirectoryChildren(getValue(), getSettings(), true, getFilter());
  }

  @Override
  @SuppressWarnings("deprecation")
  public String getTestPresentation() {
    return "PsiDirectory: " + Objects.requireNonNull(getVirtualFile()).getName();
  }

  public boolean isFQNameShown() {
    return ProjectViewDirectoryHelper.getInstance(getProject()).isShowFQName(getSettings(), getParentValue(), getValue());
  }

  @Override
  public boolean contains(@NotNull VirtualFile file) {
    VirtualFile directory = getVirtualFile();
    Project project = getProject();
    if (directory == null || project == null) {
      return false;
    }
    if (!directory.isValid()) {
      return false;
    }

    if (directory.isInLocalFileSystem()) {
      file = VfsUtil.getLocalFile(file);
    }

    if (!VfsUtilCore.isAncestor(directory, file, false)) {
      return false;
    }

    PsiFileSystemItemFilter filter = getFilter();
    if (filter != null) {
      PsiFile psiFile = PsiManager.getInstance(project).findFile(file);
      if (psiFile != null && !filter.shouldShow(psiFile)) return false;

      PsiDirectory psiDirectory = PsiManager.getInstance(project).findDirectory(file);
      if (psiDirectory != null && !filter.shouldShow(psiDirectory)) return false;
    }

    if (Registry.is("ide.hide.excluded.files")) {
      final ProjectFileIndex fileIndex = ProjectRootManager.getInstance(project).getFileIndex();
      return !fileIndex.isExcluded(file);
    }
    else {
      return !FileTypeRegistry.getInstance().isFileIgnored(file);
    }
  }

  /**
   * @return a virtual file that identifies the given element
   */
  private static @Nullable VirtualFile getVirtualFile(Object element) {
    if (element instanceof PsiDirectory directory) {
      return directory.getVirtualFile();
    }
    return element instanceof VirtualFile ? (VirtualFile)element : null;
  }

  @Override
  public boolean canRepresent(final Object element) {
    VirtualFile file = getVirtualFile(element);
    if (file != null) {
      synchronized (chain) {
        if (chain.contains(file)) return true;
      }
    }
    if (super.canRepresent(element)) return true;
    PsiDirectory directory = getValue();
    Object owner = getParentValue();
    if (file == null || directory == null) return false;
    ProjectViewDirectoryHelper helper = ProjectViewDirectoryHelper.getInstance(directory.getProject());
    return helper.canRepresent(file, directory) ||
    owner instanceof PsiDirectory && helper.canRepresent(file, directory, (PsiDirectory)owner, getSettings());
  }

  @Override
  public boolean isValid() {
    if (!super.isValid()) return false;
    return ProjectViewDirectoryHelper.getInstance(getProject())
      .isValidDirectory(getValue(), getParentValue(), getSettings(), getFilter());
  }

  @Override
  public boolean canNavigate() {
    VirtualFile file = getVirtualFile();
    Project project = getProject();

    ProjectSettingsService service = ProjectSettingsService.getInstance(myProject);
    return file != null && (ProjectRootsUtil.isModuleContentRoot(file, project) && service.canOpenModuleSettings() ||
                            ProjectRootsUtil.isModuleSourceRoot(file, project)  && service.canOpenContentEntriesSettings() ||
                            ProjectRootsUtil.isLibraryRoot(file, project) && service.canOpenModuleLibrarySettings());
  }

  @Override
  public boolean canNavigateToSource() {
    return false;
  }

  @Override
  public void navigate(final boolean requestFocus) {
    Project project = getProject();
    ProjectSettingsService service = ProjectSettingsService.getInstance(project);
    Runnable runnable;
    PsiDirectory value = getValue();
    if (value == null) return;
    VirtualFile file = value.getVirtualFile();
    try (AccessToken ignore = SlowOperations.knownIssue("IJPL-162972")) {
      Module module = ModuleUtilCore.findModuleForPsiElement(value);
      if (module == null) {
        runnable = null;
      }
      else if (ProjectRootsUtil.isModuleContentRoot(file, project)) {
        runnable = () -> service.openModuleSettings(module);
      }
      else if (ProjectRootsUtil.isLibraryRoot(file, project)) {
        ProjectFileIndex fileIndex = ProjectFileIndex.getInstance(project);
        LibraryEntity library = ContainerUtil.getFirstItem(fileIndex.findContainingLibraries(file));
        SdkEntity sdk = library != null ? null : ContainerUtil.getFirstItem(fileIndex.findContainingSdks(file));
        runnable = library != null ? () -> service.openLibrarySettings(project, library) :
                   sdk != null ? () -> service.openSdkSettings(project, sdk) :
                   null;
      }
      else {
        runnable = () -> service.openContentEntriesSettings(module);
      }
    }
    if (runnable != null) runnable.run();
  }

  @Override
  public String getNavigateActionText(boolean focusEditor) {
    VirtualFile file = getVirtualFile();
    Project project = getProject();

    if (file != null && project != null) {
      if (ProjectRootsUtil.isModuleContentRoot(file, project) || ProjectRootsUtil.isModuleSourceRoot(file, project)) {
        return ActionsBundle.message("action.ModuleSettings.navigate");
      }
      if (ProjectRootsUtil.isLibraryRoot(file, project)) {
        return ActionsBundle.message("action.LibrarySettings.navigate");
      }
    }

    return null;
  }

  @Override
  public int getWeight() {
    ViewSettings settings = getSettings();
    if (settings == null || settings.isFoldersAlwaysOnTop()) {
      return 20;
    }
    return isFQNameShown() ? 70 : 0;
  }

  @Override
  public String getTitle() {
    final PsiDirectory directory = getValue();
    if (directory != null) {
      return PsiDirectoryFactory.getInstance(getProject()).getQualifiedName(directory, true);
    }
    return super.getTitle();
  }

  @Override
  public @NotNull NodeSortOrder getSortOrder(@NotNull NodeSortSettings settings) {
    return settings.isFoldersAlwaysOnTop() ? NodeSortOrder.FOLDER : super.getSortOrder(settings);
  }

  @Override
  public Comparable getSortKey() {
    if (ProjectAttachProcessor.canAttachToProject()) {
      // primary module is always on top; attached modules are sorted alphabetically
      final VirtualFile file = getVirtualFile();
      if (Comparing.equal(file, myProject.getBaseDir())) {
        return "";    // sorts before any other name
      }
      return toString();
    }
    return null;
  }

  @Override
  public Comparable getTypeSortKey() {
    VirtualFile file = getVirtualFile();
    String extension = file == null ? null : file.getExtension();
    return extension == null ? null : new PsiFileNode.ExtensionSortKey(extension);
  }

  @Override
  public String getQualifiedNameSortKey() {
    final PsiDirectoryFactory factory = PsiDirectoryFactory.getInstance(getProject());
    return factory.getQualifiedName(getValue(), true);
  }

  @Override
  public int getTypeSortWeight(final boolean sortByType) {
    return 3;
  }

  @Override
  public boolean shouldDrillDownOnEmptyElement() {
    return true;
  }

  /**
   * For a remote directory, this method lists no children.
   * It returns {@code false} only when the VFS already knows that the directory has no children.
   */
  @Override
  public boolean isAlwaysShowPlus() {
    final VirtualFile file = getVirtualFile();
    if (file == null || !file.isValid()) return false;

    final boolean mayLoadChildren;
    if (Registry.is("ide.project.view.skip.loading.children.for.remote.directories", true)) {
      Path nioPath = file.getFileSystem().getNioPath(file);
      mayLoadChildren = nioPath == null || LocalEelDescriptor.INSTANCE.equals(EelPathDescriptorKt.getEelDescriptor(nioPath));
    }
    else {
      mayLoadChildren = true;
    }

    if (mayLoadChildren) {
      VirtualFile[] children = asCacheAvoiding(file).getChildren();
      if (ArrayUtil.isEmpty(children)) return false;
      if (ContainerUtil.exists(children, child -> !child.isDirectory())) return true;
      ViewSettings settings = getSettings();
      return settings == null || !settings.isFlattenPackages();
    }
    else {
      return !isKnownToBeEmpty(file);
    }
  }

  /**
   * Tells whether the VFS knows that the directory has no children, with no I/O.
   * It returns {@code false} when the VFS does not know all the children.
   */
  private static boolean isKnownToBeEmpty(@NotNull VirtualFile directory) {
    if (!(directory instanceof NewVirtualFile file)) return false;
    if (file.allChildrenLoaded()) return file.getCachedChildren().isEmpty();
    if (file.allChildrenCached()) return !file.iterInDbChildren().iterator().hasNext();
    return false;
  }
}

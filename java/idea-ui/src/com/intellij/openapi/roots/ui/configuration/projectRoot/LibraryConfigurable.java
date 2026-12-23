// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.openapi.roots.ui.configuration.projectRoot;

import com.intellij.ide.JavaUiBundle;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.roots.libraries.LibraryTable;
import com.intellij.openapi.roots.ui.configuration.libraries.LibraryPresentationManager;
import com.intellij.openapi.roots.ui.configuration.libraryEditor.LibraryEditor;
import com.intellij.openapi.roots.ui.configuration.libraryEditor.LibraryRootsComponent;
import com.intellij.openapi.roots.ui.configuration.projectRoot.daemon.LibraryProjectStructureElement;
import com.intellij.openapi.roots.ui.configuration.projectRoot.daemon.ProjectStructureElement;
import com.intellij.openapi.util.Disposer;
import com.intellij.projectModel.ProjectModelBundle;
import com.intellij.ui.IconDeferrer;
import com.intellij.ui.components.JBLoadingPanel;
import com.intellij.util.LazyInitializer;
import com.intellij.util.PlatformIcons;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JComponent;
import java.awt.BorderLayout;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.util.Collections;

public class LibraryConfigurable extends ProjectStructureElementConfigurable<Library> {
  private static final int LOADING_INDICATOR_DELAY_MS = 300;

  /** {@code null} until the library type is detected, see {@link #createOptionsPanel()} */
  private LibraryRootsComponent myLibraryEditorComponent;
  private Disposable myOptionsPanelDisposable;
  private final Library myLibrary;
  private final StructureLibraryTableModifiableModelProvider myModel;
  private final StructureConfigurableContext myContext;
  private final Project myProject;
  private final LibraryProjectStructureElement myProjectStructureElement;
  private final LazyInitializer.LazyValue<Icon> myIcon;
  private boolean myPropertiesLoaded;

  protected LibraryConfigurable(final StructureLibraryTableModifiableModelProvider modelProvider,
                                final Library library,
                                final StructureConfigurableContext context,
                                final Runnable updateTree) {
    super(true, updateTree);
    myModel = modelProvider;
    myContext = context;
    myProject = context.getProject();
    myLibrary = library;
    myProjectStructureElement = new LibraryProjectStructureElement(context, myLibrary);
    myIcon = LazyInitializer.create(() -> {
      // the icon is initialized on the first access, but because it's on the EDT, even lazily we return a deferred icon
      return IconDeferrer.getInstance().defer(PlatformIcons.LIBRARY_ICON, new Object(), (_) -> {
        return LibraryPresentationManager.getInstance().getNamedLibraryIcon(myLibrary, myContext);
      });
    });
  }

  @Override
  public JComponent createOptionsPanel() {
    Disposable panelDisposable = Disposer.newDisposable();
    myOptionsPanelDisposable = panelDisposable;
    JBLoadingPanel loadingPanel = new JBLoadingPanel(new BorderLayout(), panelDisposable, LOADING_INDICATOR_DELAY_MS);
    loadingPanel.startLoading();
    // the panel can be created before the modal dialog is shown, and the modality state of the dialog is not known until then
    HierarchyListener firstShowListener = new HierarchyListener() {
      @Override
      public void hierarchyChanged(HierarchyEvent e) {
        if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0 || !loadingPanel.isShowing()) return;
        loadingPanel.removeHierarchyListener(this);
        loadLibraryEditorComponent(loadingPanel, panelDisposable);
      }
    };
    loadingPanel.addHierarchyListener(firstShowListener);
    Disposer.register(panelDisposable, () -> loadingPanel.removeHierarchyListener(firstShowListener));
    return loadingPanel;
  }

  private void loadLibraryEditorComponent(@NotNull JBLoadingPanel loadingPanel, @NotNull Disposable panelDisposable) {
    LibraryEditor libraryEditor = getLibraryEditor();
    ReadAction.nonBlocking(() -> {
        // both calls open the library jars; the results are cached, so LibraryRootsComponent doesn't do it on the EDT
        libraryEditor.getType();
        return LibraryPresentationManager.getInstance().getDescriptions(libraryEditor.getFiles(OrderRootType.CLASSES), Collections.emptySet());
      })
      .expireWith(panelDisposable)
      .finishOnUiThread(ModalityState.stateForComponent(loadingPanel), _ -> {
        loadingPanel.add(createLibraryEditorComponent(panelDisposable), BorderLayout.CENTER);
        loadingPanel.stopLoading();
        loadingPanel.revalidate();
        // onSelected() was called before the component was created
        resetProperties();
      })
      .submit(AppExecutorUtil.getAppExecutorService());
  }

  private @NotNull JComponent createLibraryEditorComponent(@NotNull Disposable panelDisposable) {
    myLibraryEditorComponent = new LibraryRootsComponent(myProject, this::getLibraryEditor);
    Disposer.register(panelDisposable, myLibraryEditorComponent);
    myLibraryEditorComponent.addListener(() -> {
      myContext.getDaemonAnalyzer().queueUpdate(myProjectStructureElement);
      updateName();
    });
    return myLibraryEditorComponent.getComponent();
  }

  @Override
  public boolean isModified() {
    return myLibraryEditorComponent != null && myLibraryEditorComponent.hasChanges();
  }

  @Override
  public @NotNull ProjectStructureElement getProjectStructureElement() {
    return myProjectStructureElement;
  }

  @Override
  public void apply() {
    applyProperties();
  }

  @Override
  public void reset() {
    resetProperties();
  }

  @Override
  public void disposeUIResources() {
    if (myOptionsPanelDisposable != null) {
      Disposer.dispose(myOptionsPanelDisposable);
      myOptionsPanelDisposable = null;
      myLibraryEditorComponent = null;
    }
  }

  @Override
  public void setDisplayName(final String name) {
    if (!isUpdatingNameFieldFromDisplayName()) {
      getLibraryEditor().setName(name);
      if (myLibraryEditorComponent != null) {
        myLibraryEditorComponent.onLibraryRenamed();
      }
      myContext.getDaemonAnalyzer().queueUpdateForAllElementsWithErrors();
    }
  }

  protected LibraryEditor getLibraryEditor() {
    return myModel.getModifiableModel().getLibraryEditor(myLibrary);
  }

  @Override
  public Library getEditableObject() {
    return myLibrary;
  }

  @Override
  public String getBannerSlogan() {
    final LibraryTable libraryTable = myLibrary.getTable();
    String libraryType = libraryTable == null
                         ? ProjectModelBundle.message("module.library.display.name", 1)
                         : libraryTable.getPresentation().getDisplayName(false);
    return JavaUiBundle.message("project.roots.library.banner.text", getDisplayName(), libraryType);
  }

  @Override
  public String getDisplayName() {
    if (myModel.getModifiableModel().hasLibraryEditor(myLibrary)) {
      return getLibraryEditor().getName();
    }

    return myLibrary.getName();
  }

  public void onSelected() {
    resetProperties();
  }

  public void onUnselected() {
    applyProperties();
  }

  private void resetProperties() {
    if (myLibraryEditorComponent != null) {
      myLibraryEditorComponent.updatePropertiesLabel();
      myLibraryEditorComponent.resetProperties();
      myPropertiesLoaded = true;
    }
  }

  private void applyProperties() {
    if (myLibraryEditorComponent != null && myPropertiesLoaded) {
      myLibraryEditorComponent.applyProperties();
      myPropertiesLoaded = false;
    }
  }

  @Override
  public Icon getIcon(boolean open) {
    return myIcon.get();
  }

  public void updateComponent() {
    if (myLibraryEditorComponent != null) {
      myLibraryEditorComponent.updateRootsTree();
    }
  }
}

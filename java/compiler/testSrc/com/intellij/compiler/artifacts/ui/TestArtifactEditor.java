// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts.ui;

import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.compiler.artifacts.ArtifactsTestUtil;
import com.intellij.compiler.artifacts.TestArtifactsStructureConfigurableContext;
import com.intellij.compiler.artifacts.TestPackagingEditorContext;
import com.intellij.ide.DataManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorContextImpl;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorEx;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorImpl;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactEditorSettings;
import com.intellij.openapi.roots.ui.configuration.artifacts.ArtifactsStructureConfigurableContext;
import com.intellij.openapi.roots.ui.configuration.artifacts.LayoutTreeComponent;
import com.intellij.openapi.roots.ui.configuration.artifacts.nodes.ComplexPackagingElementNode;
import com.intellij.openapi.roots.ui.configuration.artifacts.nodes.PackagingElementNode;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Ref;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.elements.PackagingElementFactory;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.PathUtil;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.Promise;

import java.util.Arrays;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.tree.TreePath;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An {@link ArtifactEditorImpl} with its Swing tree, and the checks of the artifact editor tests.
 * Create it with {@link #run}. All the members need the EDT.
 */
final class TestArtifactEditor {
  private final ArtifactEditorImpl myEditor;
  private final @Nullable Function<ArtifactEditorEx, AnAction> myActionFactory;

  private TestArtifactEditor(ArtifactsTestFixture fixture, Artifact artifact, boolean showContent,
                             @Nullable Function<ArtifactEditorEx, AnAction> actionFactory) {
    final ArtifactEditorSettings settings;
    if (showContent) {
      settings = new ArtifactEditorSettings(false, Arrays.asList(PackagingElementFactory.getInstance().getComplexElementTypes()));
    }
    else {
      settings = new ArtifactEditorSettings(false, Collections.emptyList());
    }

    myEditor = new ArtifactEditorImpl(new TestArtifactsStructureConfigurableContext(fixture.getProject()), artifact, settings) {
      @Override
      protected ArtifactEditorContextImpl createArtifactEditorContext(ArtifactsStructureConfigurableContext parentContext) {
        return new TestPackagingEditorContext(parentContext, this);
      }
    };
    myEditor.createMainComponent();
    myActionFactory = actionFactory;
  }

  /**
   * Creates the editor of {@code artifact} on the EDT, and runs {@code test} with it on the EDT. Then disposes the editor.
   *
   * @param showContent    whether the editor shows the content of the included artifacts and the other complex elements
   * @param actionFactory  creates the action that {@link #perform()} and the enabled checks use, or {@code null}
   */
  static void run(@NotNull ArtifactsTestFixture fixture, @NotNull Artifact artifact, boolean showContent,
                  @Nullable Function<ArtifactEditorEx, AnAction> actionFactory, @NotNull Consumer<TestArtifactEditor> test) {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestArtifactEditor editor = new TestArtifactEditor(fixture, artifact, showContent, actionFactory);
      try {
        test.accept(editor);
      }
      finally {
        Disposer.dispose(editor.myEditor);
      }
    });
  }

  static void run(@NotNull ArtifactsTestFixture fixture, @NotNull Artifact artifact, boolean showContent,
                  @NotNull Consumer<TestArtifactEditor> test) {
    run(fixture, artifact, showContent, null, test);
  }

  @NotNull ArtifactEditorImpl getEditor() {
    return myEditor;
  }

  @RequiresEdt
  void showContent(String path) {
    selectNode(path);
    final PackagingElementNode<?> node = myEditor.getLayoutTreeComponent().getSelection().getNodeIfSingle();
    myEditor.getSubstitutionParameters().setShowContent(assertInstanceOf(ComplexPackagingElementNode.class, node));
    myEditor.rebuildTries();
  }

  @RequiresEdt
  void selectNode(String path) {
    final LayoutTreeComponent layoutTreeComponent = myEditor.getLayoutTreeComponent();
    layoutTreeComponent.getLayoutTree().clearSelection();
    Promise<TreePath> selection = layoutTreeComponent.selectNode(PathUtil.getParentPath(path), PathUtil.getFileName(path));
    TreePath result = PlatformTestUtil.assertPromiseSucceeds(selection);
    assertFalse(layoutTreeComponent.getSelection().getNodes().isEmpty(), "Node " + path + " not found, result=" + result);
  }

  @RequiresEdt
  void assertLayout(String expected) {
    ArtifactsTestFixture.assertLayout(myEditor.getArtifact(), expected);
  }

  @RequiresEdt
  void applyChanges() {
    ApplicationManager.getApplication().runWriteAction(() -> {
      myEditor.apply();
      ((TestArtifactsStructureConfigurableContext)myEditor.getContext().getParent()).commitModel();
    });
  }

  /**
   * Runs {@code action}, and checks that it shows a confirmation dialog when {@code confirmationExpected}, and no dialog otherwise.
   */
  static void runAction(final Runnable action, boolean confirmationExpected) {
    final Ref<Boolean> dialogShown = Ref.create(false);
    final TestDialog oldDialog = TestDialogManager.setTestDialog(new TestDialog() {
      @Override
      public int show(@NotNull String message) {
        dialogShown.set(true);
        return 0;
      }
    });

    try {
      action.run();
    }
    finally {
      TestDialogManager.setTestDialog(oldDialog);
    }

    if (confirmationExpected) {
      assertTrue(dialogShown.get(), "Dialog wasn't shown");
    }
    else {
      assertFalse(dialogShown.get(), "Dialog was shown");
    }
  }

  @RequiresEdt
  void assertEnabled() {
    assertTrue(isEnabled());
  }

  @RequiresEdt
  void assertDisabled() {
    assertFalse(isEnabled());
  }

  private boolean isEnabled() {
    final AnAction action = createAction();
    final AnActionEvent event = createActionEvent(action);
    action.update(event);
    return event.getPresentation().isEnabled() && event.getPresentation().isVisible();
  }

  @RequiresEdt
  void perform() {
    perform(false);
  }

  @RequiresEdt
  void perform(final boolean confirmationExpected) {
    assertEnabled();
    runAction(() -> {
      final AnAction action = createAction();
      action.actionPerformed(createActionEvent(action));
    }, confirmationExpected);
  }

  @RequiresEdt
  void assertWillNotBePerformed() {
    final String old = ArtifactsTestUtil.printToString(myEditor.getRootElement(), 0);
    perform(true);
    assertLayout(old);
  }

  private AnAction createAction() {
    if (myActionFactory == null) {
      throw new IllegalStateException("The editor has no action factory");
    }
    return myActionFactory.apply(myEditor);
  }

  private static AnActionEvent createActionEvent(AnAction action) {
    final Presentation presentation = new Presentation();
    presentation.copyFrom(action.getTemplatePresentation());
    return AnActionEvent.createFromAnAction(action, null, "", DataManager.getInstance().getDataContext());
  }
}

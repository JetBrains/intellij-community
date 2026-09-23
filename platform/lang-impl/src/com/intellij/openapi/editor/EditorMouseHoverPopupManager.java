// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.HighlightInfoType;
import com.intellij.codeInsight.documentation.DocumentationComponent;
import com.intellij.codeInsight.documentation.DocumentationManager;
import com.intellij.codeInsight.hint.HintManagerImpl;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.multiverse.CodeInsightContext;
import com.intellij.codeInsight.multiverse.EditorContextManager;
import com.intellij.ide.IdeEventQueue;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.actionSystem.ex.AnActionListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ModalityStateListener;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.event.CaretEvent;
import com.intellij.openapi.editor.event.CaretListener;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseEventArea;
import com.intellij.openapi.editor.event.EditorMouseListener;
import com.intellij.openapi.editor.event.EditorMouseMotionListener;
import com.intellij.openapi.editor.event.VisibleAreaEvent;
import com.intellij.openapi.editor.event.VisibleAreaListener;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
import com.intellij.openapi.editor.impl.EditorMouseHoverPopupControl;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.util.PopupUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.reference.SoftReference;
import com.intellij.ui.ComponentUtil;
import com.intellij.ui.MouseMovementTracker;
import com.intellij.ui.codeFloatingToolbar.CodeFloatingToolbar;
import com.intellij.ui.popup.AbstractPopup;
import com.intellij.ui.popup.PopupFactoryImpl;
import com.intellij.util.Alarm;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.CancellablePromise;

import javax.swing.JComponent;
import javax.swing.MenuSelectionManager;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.Objects;


public class EditorMouseHoverPopupManager implements Disposable {
  static final Logger LOG = Logger.getInstance(EditorMouseHoverPopupManager.class);

  public static @NotNull EditorMouseHoverPopupManager getInstance() {
    return ApplicationManager.getApplication().getService(EditorMouseHoverPopupManager.class);
  }

  private final Alarm myAlarm;
  private final MouseMovementTracker myMouseMovementTracker = new MouseMovementTracker();

  private boolean myKeepPopupOnMouseMove;
  private Reference<Editor> myCurrentEditor;
  private Reference<AbstractPopup> myPopupReference;
  private HoverPopupContext myContext;
  private ProgressIndicator myCurrentProgress;
  private CancellablePromise<HoverPopupContext> myPreparationTask;
  private boolean mySkipNextMovement;

  public EditorMouseHoverPopupManager() {
    Disposable parentDisposable = this;
    myAlarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, parentDisposable);
    EditorFactory.getInstance().getEventMulticaster().addCaretListener(new MyCaretListener(), parentDisposable);
    EditorFactory.getInstance().getEventMulticaster().addVisibleAreaListener(new MyVisibleAreaListener(), parentDisposable);
    EditorMouseHoverPopupControl.getInstance().addListener(new MyPopupDisableListener());
    LaterInvocator.addModalityStateListener(new MyModalityStateListener(), parentDisposable);
    IdeEventQueue.getInstance().addDispatcher(new MyEventDispatcher(), parentDisposable);
    ApplicationManager.getApplication().getMessageBus().connect(parentDisposable).subscribe(AnActionListener.TOPIC, new MyActionListener());
  }

  public void showInfoTooltip(@NotNull EditorMouseEvent e) {
    showInfoTooltip(e, true);
  }

  @ApiStatus.Internal
  public void showDocumentationAndProblems(@NotNull Editor editor, int offset) {
    if (editor.getProject() == null || editor.isDisposed()) return;
    cancelProcessingAndCloseHint();
    prepareTooltip(editor, offset, true, true);
  }

  public void showInfoTooltip(@NotNull Editor editor,
                              @NotNull HighlightInfo info,
                              int offset,
                              boolean requestFocus,
                              boolean showImmediately) {
    showInfoTooltip(editor, info, offset, requestFocus, showImmediately, false, false);
  }

  public void showInfoTooltip(@NotNull Editor editor,
                              @NotNull HighlightInfo info,
                              int offset,
                              boolean requestFocus,
                              boolean showImmediately,
                              boolean showDocumentation,
                              boolean keepPopupOnMouseMove) {
    if (editor.getProject() == null) {
      return;
    }
    cancelProcessingAndCloseHint();
    HoverPopupContext context = new HoverPopupContext(System.currentTimeMillis(), offset, info, null, showImmediately, showDocumentation, keepPopupOnMouseMove);
    scheduleProcessing(editor, context, false, true, requestFocus);
  }

  /**
   * @deprecated Returns `null` in v2 implementation.
   */
  @Deprecated
  public @Nullable DocumentationComponent getDocumentationComponent() {
    AbstractPopup hint = getCurrentHint();
    return hint == null ? null : UIUtil.findComponentOfType(hint.getComponent(), DocumentationComponent.class);
  }

  @ApiStatus.Internal
  public boolean isHintShown() {
    return getCurrentHint() != null;
  }

  @Override
  public void dispose() {}

  void validatePopupSize(@NotNull AbstractPopup popup) {
    JComponent component = popup.getComponent();
    if (component != null) {
      updateMinimumSize(popup);
      popup.setSize(component.getPreferredSize());
      popup.moveToFitScreen();
    }
  }

  private static void updateMinimumSize(@NotNull AbstractPopup popup) {
    Insets insets = popup.getContent().getInsets();
    Dimension minimumSize = popup.getComponent().getMinimumSize();
    int width = minimumSize.width + insets.left + insets.right;
    int height = minimumSize.height + insets.top + insets.bottom;
    popup.setMinimumSize(new Dimension(width, height));
  }

  private void handleMouseMoved(@NotNull EditorMouseEvent e) {
    cancelCurrentProcessing();
    if (ignoreEvent(e)) {
      return;
    }
    Editor editor = e.getEditor();
    if (isPopupDisabled(editor)) {
      closeHint();
      return;
    }
    showInfoTooltip(e, false);
  }

  private void showInfoTooltip(@NotNull EditorMouseEvent e, boolean showImmediately) {
    Editor editor = e.getEditor();
    int targetOffset = getTargetOffset(e);
    if (targetOffset < 0) {
      closeHint();
      return;
    }
    prepareTooltip(editor, targetOffset, showImmediately, false);
  }

  private void prepareTooltip(@NotNull Editor editor, int targetOffset, boolean showImmediately, boolean forceDocumentation) {
    long startTimestamp = System.currentTimeMillis();
    myPreparationTask = ReadAction.nonBlocking(() -> createContext(editor, targetOffset, startTimestamp, showImmediately, forceDocumentation))
      .coalesceBy(this)
      .withDocumentsCommitted(Objects.requireNonNull(editor.getProject()))
      .expireWhen(() -> editor.isDisposed())
      .finishOnUiThread(ModalityState.any(), context -> {
        myPreparationTask = null;
        if (context == null || !UIUtil.isShowing(editor.getContentComponent())) {
          closeHint();
          return;
        }
        HoverPopupContext.Relation relation = isHintShown() ? context.compareTo(myContext) : HoverPopupContext.Relation.DIFFERENT;
        if (relation == HoverPopupContext.Relation.SAME) {
          return;
        }
        else if (relation == HoverPopupContext.Relation.DIFFERENT) {
          closeHint();
        }
        scheduleProcessing(editor, context, relation == HoverPopupContext.Relation.SIMILAR, showImmediately, false);
      })
      .submit(AppExecutorUtil.getAppExecutorService());
  }

  private void cancelProcessingAndCloseHint() {
    cancelCurrentProcessing();
    closeHint();
  }

  private void cancelCurrentProcessing() {
    if (myPreparationTask != null) {
      myPreparationTask.cancel();
      myPreparationTask = null;
    }
    myAlarm.cancelAllRequests();
    if (myCurrentProgress != null) {
      myCurrentProgress.cancel();
      myCurrentProgress = null;
    }
  }

  private void skipNextMovement() {
    mySkipNextMovement = true;
  }

  private void scheduleProcessing(@NotNull Editor editor,
                                  @NotNull HoverPopupContext context,
                                  boolean updateExistingPopup,
                                  boolean forceShowing,
                                  boolean requestFocus) {
    ProgressIndicatorBase progress = new ProgressIndicatorBase();
    progress.setModalityProgress(null);
    if (!forceShowing) { // myCurrentProgress is cancelled on every mouse moved - do not use it for forceShowing mode
      myCurrentProgress = progress;
    }
    myAlarm.addRequest(() -> {
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        if (editor.isDisposed()) return;
        // errors are stored in the top level editor markup model, not the injected one
        @NotNull Editor topLevelEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor);
        // a projection paints nothing, so its host editor shows the hint at the position that the projection maps
        @NotNull Editor hintEditor = topLevelEditor instanceof EditorProjection projection ? projection.getHostEditor() : topLevelEditor;

        EditorHoverInfo info = context.calcInfo(topLevelEditor);
        ApplicationManager.getApplication().invokeLater(() -> {
          if (!forceShowing && progress != myCurrentProgress) {
            return;
          }
          if (hintEditor.isDisposed()) return;

          myCurrentProgress = null;
          if (info == null ||
              !UIUtil.isShowing(hintEditor.getContentComponent()) ||
              (!forceShowing && isPopupDisabled(hintEditor))) {
            return;
          }

          VisualPosition position = context.getPopupPosition(topLevelEditor);
          PopupBridge popupBridge = new PopupBridge(editor, position);
          JComponent component = info.createComponent(topLevelEditor, popupBridge, requestFocus);
          if (component == null) {
            closeHint();
          }
          else {
            Project project = editor.getProject();
            if (updateExistingPopup && isHintShown()) {
              AbstractPopup hint = getCurrentHint();
              updateHint(component, popupBridge);
              if (project != null && hint != null) {
                project.getMessageBus().syncPublisher(EditorMouseHoverPopupListener.TOPIC).popupUpdated(editor, hint, context.getHighlightInfo());
              }
            }
            else {
              @NotNull AbstractPopup hint = createHint(component, popupBridge, requestFocus);
              showHintInEditor(hint, hintEditor, position);
              if (project != null) {
                project.getMessageBus().syncPublisher(EditorMouseHoverPopupListener.TOPIC).popupShown(editor, hint, context.getHighlightInfo());
              }
              CodeFloatingToolbar floatingToolbar = CodeFloatingToolbar.getToolbar(editor);
              if (floatingToolbar != null) floatingToolbar.hideOnPopupConflict(hint);
              myPopupReference = new WeakReference<>(hint);
              myCurrentEditor = new WeakReference<>(hintEditor);
            }
            myContext = context;
          }
        });
      }, progress);
    }, context.getShowingDelay());
  }

  private boolean ignoreEvent(EditorMouseEvent e) {
    if (mySkipNextMovement) {
      mySkipNextMovement = false;
      return true;
    }
    if (myContext != null && myContext.keepPopupOnMouseMove()) {
      return true;
    }
    Rectangle currentHintBounds = getCurrentHintBounds(e.getEditor());
    return myMouseMovementTracker.isMovingTowards(e.getMouseEvent(), currentHintBounds) ||
           currentHintBounds != null && myKeepPopupOnMouseMove;
  }

  private Rectangle getCurrentHintBounds(Editor editor) {
    JBPopup popup = getCurrentHint();
    if (popup == null) return null;
    Dimension size = popup.getSize();
    if (size == null) return null;
    Rectangle result = new Rectangle(popup.getLocationOnScreen(), size);
    int borderTolerance = editor.getLineHeight() / 3;
    result.grow(borderTolerance, borderTolerance);
    return result;
  }

  private void showHintInEditor(AbstractPopup hint, @NotNull Editor editor, @NotNull VisualPosition position) {
    closeHint();
    myMouseMovementTracker.reset();
    myKeepPopupOnMouseMove = false;
    editor.putUserData(PopupFactoryImpl.ANCHOR_POPUP_POSITION, position);
    try {
      hint.showInBestPositionFor(editor);
    }
    finally {
      editor.putUserData(PopupFactoryImpl.ANCHOR_POPUP_POSITION, null);
    }
    Window window = hint.getPopupWindow();
    if (window != null) {
      window.setFocusableWindowState(true);
      IdeEventQueue.getInstance().addDispatcher(new IdeEventQueue.NonLockedEventDispatcher() {
        @Override
        public boolean dispatch(@NotNull AWTEvent e) {
          if (e.getID() == MouseEvent.MOUSE_PRESSED && e.getSource() == window) {
            myKeepPopupOnMouseMove = true;
          }
          else if (isValidWindowOpenedEvent(e) && !isParentWindow(window, e.getSource())) {
            closeHint();
          }
          return false;
        }
      }, hint);
    }
  }

  private static boolean isValidWindowOpenedEvent(AWTEvent e) {
    if (e.getID() != WindowEvent.WINDOW_OPENED) return false;
    var source = e.getSource();
    if (!(source instanceof Component sourceComponent)) return false; // not reasonably possible
    var sourceWindow = ComponentUtil.getWindow(sourceComponent); // most likely the component itself
    if (sourceWindow == null) return false; // not reasonably possible either
    // The most important part:
    // because events are asynchronous, sometimes we get an outdated event from the previous popup that is already hidden.
    // So let's check this, otherwise the new popup will disappear as soon as it receives this event.
    // Prior to 2024.3 it happened very often. Then it became better for some reason, likely because
    return sourceWindow.isShowing();
  }

  private static boolean isParentWindow(@NotNull Window parent, Object potentialChild) {
    // hide editor mouse hover popup when any other popup/window is opened
    return parent == potentialChild ||
           (potentialChild instanceof Component) && isParentWindow(parent, ((Component)potentialChild).getParent());
  }

  private void updateHint(JComponent component, PopupBridge popupBridge) {
    AbstractPopup popup = getCurrentHint();
    if (popup != null) {
      WrapperPanel wrapper = (WrapperPanel)popup.getComponent();
      wrapper.setContent(component);
      validatePopupSize(popup);
      popupBridge.setPopup(popup);
    }
  }

  private void closeHint() {
    AbstractPopup hint = getCurrentHint();
    if (hint != null) {
      hint.cancel();
    }
    myPopupReference = null;
    myCurrentEditor = null;
    myContext = null;
  }

  private AbstractPopup getCurrentHint() {
    if (myPopupReference == null) return null;
    AbstractPopup hint = myPopupReference.get();
    if (hint == null || !hint.isVisible()) {
      if (hint != null) {
        // hint's window might've been hidden by AWT without notifying us
        // dispose to remove the popup from IDE hierarchy and avoid leaking components
        hint.cancel();
      }
      myPopupReference = null;
      myCurrentEditor = null;
      myContext = null;
      return null;
    }
    return hint;
  }

  private static @NotNull AbstractPopup createHint(
    @NotNull JComponent component,
    @NotNull PopupBridge popupBridge,
    boolean requestFocus
  ) {
    WrapperPanel wrapper = new WrapperPanel(component);
    @NotNull AbstractPopup popup = (AbstractPopup)JBPopupFactory.getInstance()
      .createComponentPopupBuilder(wrapper, component)
      .setResizable(true)
      .setFocusable(requestFocus)
      .setRequestFocus(requestFocus)
      .setModalContext(false)
      .createPopup();
    updateMinimumSize(popup);
    popupBridge.setPopup(popup);
    return popup;
  }

  private static int getTargetOffset(@NotNull EditorMouseEvent event) {
    Editor editor = event.getEditor();
    if (editor instanceof EditorEx &&
        editor.getProject() != null &&
        event.getArea() == EditorMouseEventArea.EDITING_AREA &&
        event.getMouseEvent().getModifiersEx() == 0 &&
        event.isOverText() &&
        event.getCollapsedFoldRegion() == null) {
      return event.getOffset();
    }
    return -1;
  }

  private static @Nullable HoverPopupContext createContext(
    @NotNull Editor editor,
    int offset,
    long startTimestamp,
    boolean showImmediately,
    boolean forceDocumentation
  ) {
    Project project = Objects.requireNonNull(editor.getProject());
    HighlightInfo info = null;
    if (!Registry.is("ide.disable.editor.tooltips")) {
      DaemonCodeAnalyzerImpl daemonCodeAnalyzer = (DaemonCodeAnalyzerImpl)DaemonCodeAnalyzer.getInstance(project);
      boolean highestPriorityOnly = !Registry.is("ide.tooltip.showAllSeverities");
      CodeInsightContext context = EditorContextManager.getEditorContext(editor, project);
      info = daemonCodeAnalyzer.findHighlightsByOffset(
        editor.getDocument(),
        offset,
        false,
        highestPriorityOnly,
        HighlightInfoType.SYMBOL_TYPE_SEVERITY,
        false,
        context
      );
    }
    boolean showDocumentation = forceDocumentation || EditorSettingsExternalizable.getInstance().isShowQuickDocOnMouseOverElement();
    PsiElement elementForQuickDoc = showDocumentation ? findElementForQuickDoc(editor, offset, project) : null;
    if (info == null && elementForQuickDoc == null) {
      return null;
    }
    return new HoverPopupContext(startTimestamp, offset, info, elementForQuickDoc, showImmediately, showDocumentation, false);
  }

  private static @Nullable PsiElement findElementForQuickDoc(@NotNull Editor editor, int offset, @NotNull Project project) {
    PsiFile psiFile = EditorContextManager.getPsiFileForEditor(editor, project);
    if (psiFile == null) {
      return null;
    }
    PsiElement result = findElementForQuickDoc(project, psiFile, offset);
    if (result instanceof PsiWhiteSpace) {
      return null;
    }
    return result;
  }

  private static @Nullable PsiElement findElementForQuickDoc(@NotNull Project project, @NotNull PsiFile psiFile, int offset) {
    PsiElement injected = InjectedLanguageManager.getInstance(project).findInjectedElementAt(psiFile, offset);
    if (injected != null) {
      return injected;
    }
    return psiFile.findElementAt(offset);
  }

  private static boolean isPopupDisabled(Editor editor) {
    return isAnotherAppInFocus() ||
           EditorMouseHoverPopupControl.arePopupsDisabled(editor) ||
           LookupManager.getActiveLookup(editor) != null ||
           isAnotherPopupFocused() ||
           isContextMenuShown();
  }

  private static boolean isAnotherAppInFocus() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow() == null &&
           !ApplicationManager.getApplication().isUnitTestMode();
  }

  // e.g., if documentation popup (opened via keyboard shortcut) is already shown
  private static boolean isAnotherPopupFocused() {
    // IDEA-229906 Documentation on hover is aligned to commit options panel
    JBPopup popup = PopupUtil.getPopupContainerFor(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
    return popup != null && !popup.isDisposed();
  }

  private static boolean isContextMenuShown() {
    // IDEA-229906 Documentation on hover is aligned to commit options panel
    return MenuSelectionManager.defaultManager().getSelectedPath().length > 0;
  }

  private final class MyCaretListener implements CaretListener {
    @Override
    public void caretPositionChanged(@NotNull CaretEvent event) {
      Editor editor = event.getEditor();
      if (editor == SoftReference.dereference(myCurrentEditor)) {
        DocumentationManager.getInstance(Objects.requireNonNull(editor.getProject())).setAllowContentUpdateFromContext(true);
      }
    }
  }

  private final class MyVisibleAreaListener implements VisibleAreaListener {
    @Override
    public void visibleAreaChanged(@NotNull VisibleAreaEvent e) {
      Rectangle oldRectangle = e.getOldRectangle();
      if (e.getEditor() == SoftReference.dereference(myCurrentEditor) &&
          oldRectangle != null && !oldRectangle.getLocation().equals(e.getNewRectangle().getLocation())) {
        cancelProcessingAndCloseHint();
      }
    }
  }

  private class MyPopupDisableListener implements Runnable {
    @Override
    public void run() {
      Editor editor = SoftReference.dereference(myCurrentEditor);
      if (editor != null && EditorMouseHoverPopupControl.arePopupsDisabled(editor)) {
        closeHint();
      }
    }
  }

  private static final class MyModalityStateListener implements ModalityStateListener {
    @Override
    public void beforeModalityStateChanged(boolean entering, @NotNull Object modalEntity) {
      // IDEA-231582 Editor hover popup does not disappear on opening settings (mac)
      getInstance().cancelProcessingAndCloseHint();
    }
  }

  private static final class MyEventDispatcher implements IdeEventQueue.NonLockedEventDispatcher {
    @Override
    public boolean dispatch(@NotNull AWTEvent event) {
      // IDEA-241266 Editor hint isn't always displayed when pressing Next/Prev error buttons in Inspection Widget
      if (event.getID() == KeyEvent.KEY_PRESSED) {
        getInstance().cancelCurrentProcessing();
      }
      return false;
    }
  }

  static final class MyEditorMouseMotionEventListener implements EditorMouseMotionListener {
    @Override
    public void mouseMoved(@NotNull EditorMouseEvent e) {
      getInstance().handleMouseMoved(e);
    }
  }

  static final class MyEditorMouseEventListener implements EditorMouseListener {
    @Override
    public void mouseEntered(@NotNull EditorMouseEvent event) {
      // we receive MOUSE_MOVED event after MOUSE_ENTERED even if the mouse wasn't physically moved,
      // e.g., if a popup overlapping editor has been closed
      getInstance().skipNextMovement();
    }

    @Override
    public void mouseExited(@NotNull EditorMouseEvent event) {
      getInstance().cancelCurrentProcessing();
    }

    @Override
    public void mousePressed(@NotNull EditorMouseEvent event) {
      getInstance().cancelProcessingAndCloseHint();
    }
  }

  private static final class MyActionListener implements AnActionListener {
    @Override
    public void beforeActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event) {
      if (HintManagerImpl.isActionToIgnore(action)) {
        return;
      }
      AbstractPopup currentHint = getInstance().getCurrentHint();
      if (currentHint != null) {
        Component contextComponent = event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT);
        JBPopup contextPopup = PopupUtil.getPopupContainerFor(contextComponent);
        if (contextPopup == currentHint) {
          return;
        }
      }
      getInstance().cancelProcessingAndCloseHint();
    }

    @Override
    public void beforeEditorTyping(char c, @NotNull DataContext dataContext) {
      getInstance().cancelProcessingAndCloseHint();
    }
  }
}

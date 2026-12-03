// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.options.newEditor;

import com.intellij.icons.AllIcons;
import com.intellij.ide.IdeBundle;
import com.intellij.ide.IdeEventQueue;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.ide.projectView.PresentationData;
import com.intellij.ide.ui.UISettings;
import com.intellij.ide.ui.search.SearchUtilKt;
import com.intellij.internal.inspector.PropertyBean;
import com.intellij.internal.inspector.UiInspectorTreeRendererContextProvider;
import com.intellij.internal.inspector.UiInspectorUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurableEP;
import com.intellij.openapi.options.ConfigurableGroup;
import com.intellij.openapi.options.ConfigurableTreeRenderer;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.options.UnnamedConfigurable;
import com.intellij.openapi.options.ex.ConfigurableExtensionPointUtil;
import com.intellij.openapi.options.ex.ConfigurableWrapper;
import com.intellij.openapi.options.ex.FrameProjectConfigurable;
import com.intellij.openapi.options.ex.SortedConfigurableGroup;
import com.intellij.openapi.options.ex.Weighted;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.Pair;
import com.intellij.ui.CellRendererPanel;
import com.intellij.ui.ClientProperty;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.ComponentUtil;
import com.intellij.ui.IdeUICustomization;
import com.intellij.ui.JBColor;
import com.intellij.ui.RelativeFont;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.TreeUIHelper;
import com.intellij.ui.UIBundle;
import com.intellij.ui.components.Badge;
import com.intellij.ui.components.GradientViewport;
import com.intellij.ui.paint.PaintUtil;
import com.intellij.ui.render.RenderingUtil;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.ui.tree.AsyncTreeModel;
import com.intellij.ui.tree.FilteringTreeModel;
import com.intellij.ui.tree.RestoreSelectionListener;
import com.intellij.ui.tree.ui.Control;
import com.intellij.ui.tree.ui.DefaultControl;
import com.intellij.ui.treeStructure.CachingSimpleNode;
import com.intellij.ui.treeStructure.SimpleNode;
import com.intellij.ui.treeStructure.SimpleTree;
import com.intellij.ui.treeStructure.SimpleTreeStructure;
import com.intellij.ui.treeStructure.filtered.FilteringTreeStructure;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBInsets;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.StartupUiUtil;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.tree.TreeUtil;
import com.intellij.util.ui.tree.WideSelectionTreeUI;
import com.intellij.util.ui.update.DebouncedUpdates;
import com.intellij.util.ui.update.UpdateQueue;
import kotlin.Unit;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.AsyncPromise;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.Action;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.JViewport;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.TransferHandler;
import javax.swing.UIManager;
import javax.swing.plaf.TreeUI;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreeCellRenderer;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.function.Supplier;

@ApiStatus.Internal
public class SettingsTreeView extends JComponent implements Accessible, Disposable, OptionsEditorColleague {
  private static final Logger LOG = Logger.getInstance(SettingsTreeView.class);
  private static final int ICON_GAP = 5;
  private static final String NODE_ICON = "settings.tree.view.icon";
  private static final Color WRONG_CONTENT = JBColor.namedColor("Tree.errorForeground", JBColor.RED);
  private static final Color MODIFIED_CONTENT = JBColor.namedColor("Tree.modifiedItemForeground", JBColor.BLUE);
  private static final Icon NEW_BADGE_DOT = new LargeBlueDotIcon();
  /** The time in milliseconds from the last key move in the tree to the change of the current page. */
  static final int KEY_SELECTION_DELAY_MS = 300;

  private final SimpleTree myTree;

  private final SettingsFilter myFilter;
  private final JScrollPane myScroller;
  private final Map<Configurable, MyNode> myConfigurableToNodeMap = new IdentityHashMap<>();
  /**
   * Shows the page of the selected row {@link #KEY_SELECTION_DELAY_MS} after the last key move in the tree.
   * A walk with the arrow keys thus builds only the page where the walk stops.
   */
  private final UpdateQueue<Unit> myKeySelectionQueue =
    DebouncedUpdates.<Unit>forComponent(this, "SettingsTreeView.keySelection", KEY_SELECTION_DELAY_MS)
      .restartTimerOnAdd(true)
      .runLatest(ignored -> fireSelected(getSelectedConfigurable()))
      .cancelOnDispose(this);

  private final MyRoot myRoot;
  private final FilteringTreeModel myModel;
  private final SettingsNewBadgeState myNewBadgeState = new SettingsNewBadgeState();

  private MyControl myControl;
  private boolean myRegularGroups;

  public SettingsTreeView(@NotNull SettingsFilter filter, @NotNull List<? extends ConfigurableGroup> groups) {
    myFilter = filter;
    myTree = new MyTree();
    myTree.putClientProperty(RenderingUtil.ALWAYS_PAINT_SELECTION_AS_FOCUSED, true);
    myTree.setBackground(UIUtil.SIDE_PANEL_BACKGROUND);
    myTree.getInputMap().clear();
    TreeUtil.installActions(myTree);

    myTree.setOpaque(true);

    myTree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);

    myTree.setCellRenderer(new MyRenderer());
    myTree.setRootVisible(false);
    myTree.setExpandableItemsEnabled(false);
    myTree.addTreeSelectionListener(new RestoreSelectionListener());
    RelativeFont.BOLD.install(myTree);
    setComponentPopupMenuTo(myTree);

    myTree.setTransferHandler(new TransferHandler() {
      @Override
      public boolean canImport(JComponent comp, DataFlavor[] transferFlavors) {
        return ArrayUtil.contains(DataFlavor.stringFlavor, transferFlavors);
      }

      @Override
      public boolean importData(JComponent comp, Transferable t) {
        try {
          String value = ObjectUtils.tryCast(t.getTransferData(DataFlavor.stringFlavor), String.class);
          if (value == null) return false;

          myFilter.setFilterText(value);
          return true;
        }
        catch (IOException | UnsupportedFlavorException e) {
          return false;
        }
      }

      @Override
      protected @Nullable Transferable createTransferable(JComponent c) {
        return SettingsTreeView.createTransferable(myTree.getSelectionPath());
      }

      @Override
      public int getSourceActions(JComponent c) {
        return COPY;
      }
    });

    myScroller = ScrollPaneFactory.createScrollPane(null, true);
    myScroller.setViewport(new GradientViewport(myTree, JBUI.insetsTop(5), true) {
      private JLabel myHeader;

      @Override
      protected Component getHeader() {
        if (0 == myTree.getY()) {
          return null; // separator is not needed without scrolling
        }
        if (myHeader == null) {
          myHeader = new JLabel();
          myHeader.setForeground(UIUtil.getTreeForeground());
          myHeader.setIconTextGap(JBUIScale.scale(ICON_GAP));
          myHeader.setBorder(JBUI.Borders.empty(2, 10 + getLeftMargin(0), 0, 0));
        }
        myHeader.setFont(myRegularGroups ? StartupUiUtil.getLabelFont() : myTree.getFont());
        myHeader.setIcon(getIcon(null, false));
        int height = myHeader.getPreferredSize().height;
        String group = findGroupNameAt(0, height + 3);
        if (group == null || !group.equals(findGroupNameAt(0, 0))) {
          return null; // do not show separator over another group
        }
        myHeader.setText(group);
        return myHeader;
      }
    });
    myScroller.setBackground(UIUtil.SIDE_PANEL_BACKGROUND);
    myScroller.getViewport().setBackground(UIUtil.SIDE_PANEL_BACKGROUND);
    myScroller.getVerticalScrollBar().setBackground(UIUtil.SIDE_PANEL_BACKGROUND);
    myScroller.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    add(myScroller);

    myTree.addComponentListener(new ComponentAdapter() {
      @Override
      public void componentResized(ComponentEvent e) {
        TreeUtil.invalidateCacheAndRepaint(myTree.getUI());
      }

      @Override
      public void componentMoved(ComponentEvent e) {
        TreeUtil.invalidateCacheAndRepaint(myTree.getUI());
      }

      @Override
      public void componentShown(ComponentEvent e) {
        TreeUtil.invalidateCacheAndRepaint(myTree.getUI());
      }
    });

    myTree.getSelectionModel().addTreeSelectionListener(event -> {
      if (IdeEventQueue.getInstance().getTrueCurrentEvent() instanceof KeyEvent) {
        myKeySelectionQueue.queue(Unit.INSTANCE);
        return;
      }
      myKeySelectionQueue.cancelPending();
      var node = extractNode(event.getNewLeadSelectionPath());
      fireSelected(node == null ? null : node.myConfigurable);
    });
    myRoot = new MyRoot(groups);
    SimpleTreeStructure.Impl structure = new SimpleTreeStructure.Impl(myRoot);

    myModel = FilteringTreeModel.createModel(structure, myFilter, this);
    myFilter.addListener((preferredSelection, adjustSelection, now) -> {
      myModel.updateTree(myTree, !myFilter.isEmptyFilter(), preferredSelection);
      return Promises.resolvedPromise();
    }, this);
    myTree.setModel(new AsyncTreeModel(myModel, this));

    myTree.getAccessibleContext().setAccessibleName(UIBundle.message("settings.tree.settings.categories.accessible.name"));
  }

  @Override
  public void updateUI() {
    super.updateUI();
    myControl = null;
  }

  @ApiStatus.Internal
  public @NotNull SimpleTree getTree() {
    return myTree;
  }

  /**
   * Shows the tree in the Settings tool window: with the tool window background, and with the groups in the regular font.
   */
  void useToolWindowStyle() {
    myRegularGroups = true;
    Color background = JBUI.CurrentTheme.ToolWindow.background();
    myTree.setBackground(background);
    myScroller.setBackground(background);
    myScroller.getViewport().setBackground(background);
    myScroller.getVerticalScrollBar().setBackground(background);
    myTree.repaint();
  }

  private Icon getIcon(@Nullable DefaultMutableTreeNode node, boolean selected) {
    if (myControl == null) myControl = new MyControl();
    if (node == null || 0 == node.getChildCount()) return myControl.empty;
    if (selected
        && !ColorUtil.isDark(JBUI.CurrentTheme.Tree.BACKGROUND)
        && !ColorUtil.isDark(RenderingUtil.getSelectionBackground(myTree))) {
      selected = false; // do not use selected icon on light theme
    }
    return myTree.isExpanded(new TreePath(node.getPath())) ? myControl.expanded.apply(selected) : myControl.collapsed.apply(selected);
  }

  private static final class MyControl {
    private final Control control = new DefaultControl();
    private final Function<Boolean, Icon> collapsed = selected -> new MyIcon(false, () -> selected);
    private final Function<Boolean, Icon> expanded = selected -> new MyIcon(true, () -> selected);
    private final Icon empty = new MyIcon(null, () -> false);

    private final class MyIcon implements Icon {
      private final Boolean expanded;
      private final Supplier<Boolean> selected;

      private MyIcon(@Nullable Boolean expanded, Supplier<Boolean> selected) {
        this.expanded = expanded;
        this.selected = selected;
      }

      @Override
      public int getIconWidth() {
        return control.getWidth();
      }

      @Override
      public int getIconHeight() {
        return control.getHeight();
      }

      @Override
      public void paintIcon(Component c, Graphics g, int x, int y) {
        if (expanded != null) control.paint(c, g, x, y, getIconWidth(), getIconHeight(), expanded, selected.get());
      }
    }
  }

  private static void setComponentPopupMenuTo(JTree tree) {
    tree.setComponentPopupMenu(new JPopupMenu() {
      private @Nullable Collection<String> names;

      @Override
      public void show(Component invoker, int x, int y) {
        names = null;

        if (invoker != tree) return;
        TreePath path = tree.getClosestPathForLocation(x, y);
        names = getPathNames(extractNode(path));
        if (names.isEmpty()) {
          return;
        }

        Rectangle bounds = tree.getPathBounds(path);
        if (bounds == null || bounds.y > y) return;
        bounds.y += bounds.height;
        if (bounds.y < y) return;

        DefaultActionGroup group = new DefaultActionGroup();
        for (Action action : CopySettingsPathAction.createSwingActions(() -> names)) {
          group.add(ActionUtil.createActionFromSwingAction(action, true));
        }

        JPopupMenu popup = ActionManager.getInstance().createActionPopupMenu("settings", group).getComponent();
        popup.show(invoker, x, bounds.y);
      }
    });
  }

  @Nullable
  Transferable createTransferable(@Nullable InputEvent event) {
    if (event instanceof MouseEvent mouse) {
      Point location = mouse.getLocationOnScreen();
      SwingUtilities.convertPointFromScreen(location, myTree);
      return createTransferable(myTree.getClosestPathForLocation(location.x, location.y));
    }
    return createTransferable(myTree.getSelectionPath());
  }

  private static @Nullable Transferable createTransferable(@Nullable TreePath path) {
    return CopySettingsPathAction.createTransferable(getPathNames(extractNode(path)));
  }

  @NotNull
  Collection<@NlsContexts.ConfigurableName String> getPathNames(Configurable configurable) {
    return getPathNames(findNode(configurable));
  }

  private static @NotNull Collection<@NlsContexts.ConfigurableName String> getPathNames(@Nullable MyNode node) {
    if (node == null) {
      return Collections.emptyList();
    }

    ArrayDeque<String> path = new ArrayDeque<>();
    while (node != null) {
      path.push(node.myDisplayName);
      SimpleNode parent = node.getParent();
      node = parent instanceof MyNode ? (MyNode)parent : null;
    }
    return path;
  }

  @ApiStatus.Internal
  public static Configurable getConfigurable(SimpleNode node) {
    return node instanceof MyNode
           ? ((MyNode)node).myConfigurable
           : null;
  }

  @Nullable
  MyNode findNode(Configurable configurable) {
    MyNode result = myConfigurableToNodeMap.get(configurable);
    if (result != null || !(configurable instanceof ConfigurableWrapper))
      return result;
    ConfigurableEP<?> ep = ((ConfigurableWrapper)configurable).getExtensionPoint();
    Configurable confKey = ContainerUtil.find(
      myConfigurableToNodeMap.keySet(),
      key -> (key instanceof ConfigurableWrapper) && ((ConfigurableWrapper)key).getExtensionPoint() == ep
    );
    if (confKey == null) {
      return null;
    }
    return myConfigurableToNodeMap.get(confKey);
  }

  @Nullable
  Project findConfigurableProject(@Nullable Configurable configurable) {
    MyNode node = findNode(configurable);
    return node == null ? null : findConfigurableProject(node);
  }

  private static @Nullable Project findConfigurableProject(@NotNull MyNode node) {
    Configurable configurable = node.myConfigurable;
    if (configurable instanceof FrameProjectConfigurable frameProject) {
      // the project of the node is the frame owner, and the page shows the selected project
      return frameProject.getProject();
    }
    Project project = node.getProject();
    // Do not instantiate a not-yet-created configurable here, as its construction may block the EDT
    // (for example, on a persistent state read over IJent/WSL).
    Configurable.VariableProjectAppLevel wrapped = ConfigurableWrapper.castIfCreated(Configurable.VariableProjectAppLevel.class, configurable);
    if (wrapped != null) return wrapped.isProjectLevel() ? project : null;
    if (configurable instanceof ConfigurableWrapper) return project;
    if (configurable instanceof SortedConfigurableGroup) return project;

    SimpleNode parent = node.getParent();
    return parent instanceof MyNode
           ? findConfigurableProject((MyNode)parent)
           : null;
  }

  @ApiStatus.Internal
  public static @Nullable Project prepareProject(@Nullable CachingSimpleNode parent,
                                                 @Nullable Configurable configurable) {
    if (configurable instanceof FrameProjectConfigurable frameProject) {
      // a node lives longer than a project of the page, and the frame owner lives as long as the tree
      return frameProject.getFrameOwner();
    }
    if (configurable instanceof ConfigurableWrapper wrapper) {
      return wrapper.getExtensionPoint().getProject();
    }
    if (configurable instanceof SortedConfigurableGroup group) {
      Configurable[] configurables = group.getConfigurables();
      if (configurables.length != 0) {
        Project project = prepareProject(parent, configurables[0]);
        if (project != null) {
          for (int i = 1; i < configurables.length; i++) {
            if (project != prepareProject(parent, configurables[i])) {
              return null;
            }
          }
        }
        return project;
      }
    }
    if (configurable instanceof ConfigurableProjectProvider) {
      return ((ConfigurableProjectProvider)configurable).getProject();
    }
    return parent == null ? null : parent.getProject();
  }

  private static int getLeftMargin(int level) {
    return 3 + level * (11 + ICON_GAP);
  }

  private @Nullable @NlsContexts.ConfigurableName String findGroupNameAt(@SuppressWarnings("SameParameterValue") int x, int y) {
    TreePath path = myTree.getClosestPathForLocation(x - myTree.getX(), y - myTree.getY());
    while (path != null) {
      MyNode node = extractNode(path);
      if (node == null) {
        return null;
      }
      if (node.getParent() instanceof MyRoot) {
        return node.myDisplayName;
      }
      path = path.getParentPath();
    }
    return null;
  }

  private static @Nullable MyNode extractNode(@Nullable Object object) {
    if (object instanceof TreePath path) {
      object = path.getLastPathComponent();
    }
    if (object instanceof DefaultMutableTreeNode node) {
      object = node.getUserObject();
    }
    if (object instanceof FilteringTreeStructure.FilteringNode node) {
      object = node.getDelegate();
    }
    return object instanceof MyNode
           ? (MyNode)object
           : null;
  }

  @Override
  public void doLayout() {
    myScroller.setBounds(0, 0, getWidth(), getHeight());
  }

  /**
   * Selects the row of {@code configurable} and makes it the current page.
   * The promise completes after the tree shows the row.
   * A page that the filter hides is not selected, and its promise does not complete.
   */
  @NotNull
  Promise<? super Object> select(@Nullable Configurable configurable) {
    AsyncPromise<? super Object> promise = new AsyncPromise<>();
    if (configurable == null) {
      fireSelected(null).processed(promise);
      return promise;
    }
    var editorUiNode = myModel.getTreeStructure().getVisibleNodeFor(findNode(configurable));
    if (editorUiNode != null) {
      myModel.select(editorUiNode, myTree, treePath -> fireSelected(configurable).processed(promise));
    }
    return promise;
  }

  /**
   * Returns the configurable of the selected row.
   * After a key move, it can differ from the current page for {@link #KEY_SELECTION_DELAY_MS}.
   */
  @Nullable
  Configurable getSelectedConfigurable() {
    var node = extractNode(myTree.getSelectionPath());
    return node == null ? null : node.myConfigurable;
  }

  private @NotNull Promise<?> fireSelected(Configurable configurable) {
    if (configurable != null && myNewBadgeState.markOpened(configurable)) {
      MyNode node = findNode(configurable);
      if (node != null) {
        node.invalidateNewOptionsCache();
      }
      myTree.repaint();
    }
    return myFilter.context.fireSelected(configurable, this);
  }

  @Override
  public void dispose() {
    // help GC and avoid leak on dynamic plugin reload (if some configurable hold language or something plugin-specific)
    myConfigurableToNodeMap.clear();
  }

  @Override
  public @NotNull Promise<? super Object> onSelected(@Nullable Configurable configurable, Configurable oldConfigurable) {
    return select(configurable);
  }

  @Override
  public @NotNull Promise<? super Object> onModifiedAdded(Configurable configurable) {
    myTree.repaint();
    return Promises.resolvedPromise();
  }

  @Override
  public @NotNull Promise<? super Object> onModifiedRemoved(Configurable configurable) {
    myTree.repaint();
    return Promises.resolvedPromise();
  }

  @Override
  public @NotNull Promise<? super Object> onErrorsChanged() {
    return Promises.resolvedPromise();
  }

  private final class MyRoot extends CachingSimpleNode {
    private final List<? extends ConfigurableGroup> myGroups;

    private MyRoot(@NotNull List<? extends ConfigurableGroup> groups) {
      super(null);
      myGroups = groups;
    }

    @Override
    protected SimpleNode[] buildChildren() {
      if (myGroups == null || myGroups.isEmpty()) {
        return NO_CHILDREN;
      }
      ArrayList<MyNode> list = new ArrayList<>();
      for (ConfigurableGroup group : myGroups) {
        Configurable[] configurables = SearchUtilKt.getConfigurablesSafely(group);
        if (configurables == null) {
          continue;
        }
        for (Configurable configurable : configurables) {
          MyNode node = createNodeSafely(this, configurable, 0);
          if (node != null) {
            list.add(node);
          }
        }
      }
      return list.toArray(new SimpleNode[0]);
    }
  }

  private final class MyNode extends CachingSimpleNode {
    private final @Nullable Configurable.Composite myComposite;
    private final @NotNull Configurable myConfigurable;
    private final @NlsContexts.ConfigurableName String myDisplayName;
    private final int myLevel;
    private ConfigurableTreeRenderer myRenderer;
    private boolean myPrepareRenderer = true;
    /** The declaration that gave {@link #myRenderer}. */
    private Configurable myRendererDeclaration;
    private Boolean myHasNewOptions;

    private MyNode(CachingSimpleNode parent, @NotNull Configurable configurable, int level) {
      super(prepareProject(parent, configurable), parent);
      myComposite = configurable instanceof Configurable.Composite ? (Configurable.Composite)configurable : null;
      myConfigurable = configurable;
      String name = configurable.getDisplayName();
      myDisplayName = name != null ? name.replace("\n", " ") : "{ " + configurable.getClass().getSimpleName() + " }";  // NON-NLS (safe)
      myLevel = level;
    }

    public @Nullable ConfigurableTreeRenderer getRenderer() {
      Configurable declared = declarationOf(myConfigurable);
      // a page of several projects gets another declaration when the project of its declaration closes
      if (myPrepareRenderer || declared != myRendererDeclaration) {
        myPrepareRenderer = false;
        myRendererDeclaration = declared;
        myRenderer = null;
        if (declared instanceof ConfigurableTreeRenderer) {
          myRenderer = (ConfigurableTreeRenderer)declared;
        }
        else if (declared instanceof ConfigurableWrapper wrapper) {
          UnnamedConfigurable configurable = wrapper.getRawConfigurable();
          if (configurable instanceof ConfigurableTreeRenderer) {
            myRenderer = (ConfigurableTreeRenderer)configurable;
          }
          else {
            myRenderer = wrapper.getExtensionPoint().createTreeRenderer();
          }
        }
      }
      return myRenderer;
    }

    @Override
    protected SimpleNode[] buildChildren() {
      myConfigurableToNodeMap.put(myConfigurable, this);
      if (myComposite == null) {
        return NO_CHILDREN;
      }
      Configurable[] configurables = SearchUtilKt.getConfigurablesSafely(myComposite);
      if (configurables == null || configurables.length == 0) {
        return NO_CHILDREN;
      }
      ArrayList<SimpleNode> result = new ArrayList<>(configurables.length);
      for (Configurable configurable : configurables) {
        MyNode node = createNodeSafely(this, configurable, myLevel + 1);
        if (node != null) {
          result.add(node);
          myFilter.context.registerKid(myConfigurable, configurable);
        }
      }
      return result.isEmpty() ? NO_CHILDREN : result.toArray(new SimpleNode[0]);
    }

    @Override
    protected void update(@NotNull PresentationData presentation) {
      super.update(presentation);
      presentation.addText(myDisplayName, getPlainAttributes());
    }

    @Override
    public boolean isAlwaysLeaf() {
      return myComposite == null;
    }

    private boolean hasNewOptions() {
      if (myHasNewOptions == null) {
        boolean result = myNewBadgeState.hasNewOptions(myConfigurable);
        if (!result) {
          // Roll the badge up over the tree nodes, which exist already, and never over the configurables,
          // because that expands a dynamic composite and builds every child of it on the EDT.
          SimpleNode[] children = getCached();
          if (children != null) {
            for (SimpleNode child : children) {
              if (child instanceof MyNode node && node.hasNewOptions()) {
                result = true;
                break;
              }
            }
          }
        }
        myHasNewOptions = result;
      }
      return myHasNewOptions;
    }

    private void invalidateNewOptionsCache() {
      MyNode node = this;
      while (node != null) {
        node.myHasNewOptions = null;
        SimpleNode parent = node.getParent();
        node = parent instanceof MyNode ? (MyNode)parent : null;
      }
    }
  }

  private final class MyRenderer extends CellRendererPanel implements TreeCellRenderer, UiInspectorTreeRendererContextProvider {
    final SimpleColoredComponent myTextLabel = new SimpleColoredComponent();
    final JLabel myNodeIcon = new JLabel();
    final JLabel myProjectIcon = new JLabel();
    Pair<Component, ConfigurableTreeRenderer.Layout> myRenderInfo;
    @NlsContexts.Label String myAccessibleBadgeText;

    MyRenderer() {
      setLayout(new BorderLayout(JBUIScale.scale(ICON_GAP - 1), 0));
      myNodeIcon.setName(NODE_ICON);
      myTextLabel.setOpaque(false);
      myTextLabel.setIpad(JBInsets.create(1, 0));
      add(BorderLayout.CENTER, myTextLabel);
      add(BorderLayout.WEST, myNodeIcon);
      add(BorderLayout.EAST, myProjectIcon);
      setBorder(JBUI.Borders.empty(2, 10));
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null) {
        accessibleContext = new MyAccessibleContext();
      }
      return accessibleContext;
    }

    // TODO: consider making MyRenderer a subclass of SimpleColoredComponent.
    // This should eliminate the need to add this accessibility stuff.
    private final class MyAccessibleContext extends JPanel.AccessibleJPanel {
      @Override
      public String getAccessibleName() {
        @NlsContexts.Label String text = myTextLabel.getCharSequence(true).toString();
        return myAccessibleBadgeText == null ? text : text + " " + myAccessibleBadgeText;
      }

      @Override
      public AccessibleRole getAccessibleRole() {
        return AccessibleRole.LABEL;
      }
    }

    @Override
    public Component getTreeCellRendererComponent(JTree tree,
                                                  Object value,
                                                  boolean selected,
                                                  boolean expanded,
                                                  boolean leaf,
                                                  int row,
                                                  boolean focused) {
      myTextLabel.clear();
      myTextLabel.setIconOnTheRight(false);
      myAccessibleBadgeText = null;
      setPreferredSize(null);

      MyNode node = extractNode(value);
      boolean isBoldGroup = !myRegularGroups && node != null && node.getParent() instanceof MyRoot;
      String name = node != null ? node.myDisplayName : String.valueOf(value);
      myTextLabel.append(name, isBoldGroup ? SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
      myTextLabel.setFont(isBoldGroup ? myTree.getFont() : StartupUiUtil.getLabelFont());

      // update font color for modified configurables
      myTextLabel.setForeground(selected ? UIUtil.getTreeSelectionForeground(true) : UIUtil.getTreeForeground());
      if (!selected && node != null) {
        Configurable configurable = node.myConfigurable;
        if (myFilter.context.getErrors().containsKey(configurable)) {
          myTextLabel.setForeground(WRONG_CONTENT);
        }
        else if (myFilter.context.getModified().contains(configurable)) {
          myTextLabel.setForeground(MODIFIED_CONTENT);
        }
      }
      // configure project icon
      Project project = node != null ? findConfigurableProject(node) : null;
      Configurable configurable = node != null ? node.myConfigurable : null;
      setProjectIcon(myProjectIcon, configurable, project, selected);
      prepareRenderer(node != null, node, configurable, selected);
      // configure node icon
      Icon nodeIcon = value instanceof DefaultMutableTreeNode ?
                      getIcon((DefaultMutableTreeNode)value, selected) :
                      null;
      myNodeIcon.setIcon(nodeIcon);

      if (configurable instanceof ConfigurableMarkerProvider) {
        String label = ((ConfigurableMarkerProvider)configurable).getMarkerText();
        if (label != null) {
          myTextLabel.append("   ", SimpleTextAttributes.REGULAR_ATTRIBUTES, false);
          myTextLabel.append(label, SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES, false);
        }
      }

      if (isBeta(configurable)) {
        setRightIcon(Badge.beta);
        myAccessibleBadgeText = IdeBundle.message("badge.text.beta");
      }

      Icon promoIcon = getPromoIcon(configurable);
      if (promoIcon != null) {
        setRightIcon(promoIcon);
      }

      if (node != null && node.hasNewOptions() && (leaf || !expanded)) {
        setRightIcon(NEW_BADGE_DOT);
        myAccessibleBadgeText = IdeBundle.message("badge.text.new");
      }

      if (node != null && UISettings.getInstance().getShowInplaceCommentsInternal()) {
        ConfigurableWrapper wrapper = configurable instanceof ConfigurableWrapper ?
                                      ((ConfigurableWrapper)configurable) :
                                      null;

        @NonNls String id = wrapper != null ? wrapper.getId() :
                            configurable instanceof SearchableConfigurable ? ((SearchableConfigurable)configurable).getId() :
                            configurable.getClass().getSimpleName();
        PluginDescriptor plugin = wrapper != null ?
                                  wrapper.getExtensionPoint().getPluginDescriptor() :
                                  null;

        PluginId pluginId = plugin == null ? null : plugin.getPluginId();
        String pluginName = pluginId == null || PluginManagerCore.CORE_ID.equals(pluginId) ? null : plugin.getName();
        myTextLabel.append("   ", SimpleTextAttributes.REGULAR_ATTRIBUTES, false);
        myTextLabel.append(pluginName == null ? id : id + " (" + pluginName + ")", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES, false);
      }
      // calculate minimum size
      if (node != null && tree.isVisible()) {
        int width = getLeftMargin(node.myLevel) + getPreferredSize().width;
        Insets insets = tree.getInsets();
        if (insets != null) {
          width += insets.left + insets.right;
        }
        JScrollBar bar = myScroller.getVerticalScrollBar();
        if (bar != null && bar.isVisible()) {
          width += bar.getWidth();
        }
        width = Math.min(width, 300); // maximal width for minimum size
        JComponent view = SettingsTreeView.this;
        Dimension size = view.getMinimumSize();
        if (size.width < width) {
          size.width = width;
          view.setMinimumSize(size);
          view.revalidate();
          view.repaint();
        }
      }

      return this;
    }

    private void setRightIcon(@NotNull Icon icon) {
      myTextLabel.setIconOnTheRight(true);
      myTextLabel.setIconTextGap(JBUIScale.scale(8));
      myTextLabel.setIcon(icon);
    }

    private void prepareRenderer(boolean visible, MyNode node, @Nullable UnnamedConfigurable configurable, boolean selected) {
      myRenderInfo = null;
      if (visible) {
        ConfigurableTreeRenderer renderer = node.getRenderer();
        if (renderer != null) {
          if (configurable instanceof FrameProjectConfigurable frameProject) {
            configurable = frameProject.getDeclaration();
          }
          if (configurable instanceof ConfigurableWrapper) {
            configurable = ((ConfigurableWrapper)configurable).getRawConfigurable();
          }
          myRenderInfo = renderer.getDecorator(myTree, configurable, selected);
        }
      }
    }

    @Override
    protected void paintChildren(Graphics g) {
      super.paintChildren(g);

      if (myRenderInfo != null) {
        Rectangle bounds = new Rectangle(0, 0, getWidth(), getHeight());
        JBInsets.removeFrom(bounds, getInsets());

        Rectangle text = myTextLabel.getBounds();
        int baseline = myTextLabel.getBaseline(text.width, text.height);

        if (myProjectIcon.getIcon() == null) {
          myProjectIcon.setIcon(AllIcons.General.ProjectConfigurable);
        }
        Dimension icon = myProjectIcon.getPreferredSize();
        Rectangle right = new Rectangle(bounds.x + bounds.width - icon.width, bounds.y, icon.width, icon.height);

        myRenderInfo.second.layoutBeforePaint(myRenderInfo.first, bounds, text, right, baseline);

        Rectangle paintBounds = myRenderInfo.first.getBounds();
        PaintUtil.use(g.create(paintBounds.x, paintBounds.y, paintBounds.width, paintBounds.height), myRenderInfo.first::paint);

        myRenderInfo = null;
      }
    }

    @Override
    public @NotNull List<PropertyBean> getUiInspectorContext(@NotNull JTree tree, @Nullable Object value, int row) {
      MyNode node = extractNode(value);
      if (node == null) return Collections.emptyList();

      Configurable wrapper = node.myConfigurable;
      UnnamedConfigurable configurable = ConfigurableWrapper.cast(UnnamedConfigurable.class, wrapper);
      if (configurable == null) return Collections.emptyList();

      List<PropertyBean> result = new ArrayList<>();
      reportConfigurable(result, configurable, wrapper, "");

      if (configurable instanceof FrameProjectConfigurable frameProject) {
        Configurable selectedWrapper = frameProject.getSelectedDelegate();
        if (selectedWrapper != null) {
          UnnamedConfigurable selectedConfigurable = ConfigurableWrapper.cast(UnnamedConfigurable.class, selectedWrapper);
          reportConfigurable(result, selectedConfigurable, selectedWrapper, "Delegate ");
        }
      }

      return result;
    }

    private static void reportConfigurable(@NotNull List<PropertyBean> result,
                                           @Nullable UnnamedConfigurable configurable,
                                           @NotNull Configurable wrapper,
                                           @NotNull String prefix) {
      result.add(new PropertyBean(prefix + "Configurable class", UiInspectorUtil.getClassPresentation(configurable), true));

      if (wrapper instanceof SearchableConfigurable searchableConfigurable) {
        String configurableId = searchableConfigurable.getId();
        result.add(new PropertyBean(prefix + "Configurable ID", configurableId, true));
        if (configurableId.startsWith(ConfigurableExtensionPointUtil.CONFIGURABLE_ID_PREFIX)) {
          String realConfigurableId = configurableId.substring(ConfigurableExtensionPointUtil.CONFIGURABLE_ID_PREFIX.length());
          result.add(new PropertyBean(prefix + "Configurable ID (groupId)", realConfigurableId, true));
        }
      }
      if (wrapper.getHelpTopic() != null) {
        result.add(new PropertyBean(prefix + "Configurable HelpTopic", wrapper.getHelpTopic(), true));
      }
      if (wrapper instanceof Weighted weightedConfigurable && weightedConfigurable.getWeight() != 0) {
        result.add(new PropertyBean(prefix + "Configurable Weight", weightedConfigurable.getWeight(), true));
      }
      if (wrapper instanceof ConfigurableMarkerProvider markerProvider && markerProvider.getMarkerText() != null) {
        result.add(new PropertyBean(prefix + "Configurable Marker", markerProvider.getMarkerText(), true));
      }
    }
  }

  /**
   * The page that holds the declaration of {@code c}: a page of several projects has the declaration of one of its pages.
   * It has none when no project has that page.
   */
  private static @Nullable Configurable declarationOf(@Nullable Configurable c) {
    return c instanceof FrameProjectConfigurable frameProject ? frameProject.getDeclaration() : c;
  }

  /**
   * The declaration is the only source of the badge, so the answer costs no class load and no construction.
   * A configurable component that carries {@code Configurable.Beta} and declares no attribute shows no badge.
   * A child that a parent page builds itself has no wrapper, so it answers through {@link BetaConfigurable}.
   */
  private static boolean isBeta(@Nullable Configurable c) {
    c = declarationOf(c);
    if (c instanceof ConfigurableWrapper wrapper) {
      return wrapper.getExtensionPoint().beta;
    }
    return c instanceof BetaConfigurable beta && beta.isBeta();
  }

  /**
   * Returns the promo badge of the configurable, or {@code null} when it advertises nothing.
   * The declaration is the only source of the badge, so the icon cannot change when the page is built later.
   * A configurable component that carries {@code Configurable.Promo} and declares no attribute shows no badge.
   */
  private static @Nullable Icon getPromoIcon(@Nullable Configurable c) {
    if (!(declarationOf(c) instanceof ConfigurableWrapper wrapper)) {
      return null;
    }
    ConfigurableEP<?> ep = wrapper.getExtensionPoint();
    Icon declared = ep.lazyPromoIcon.getValue();
    if (declared != null) {
      return declared;
    }
    return ep.promo ? AllIcons.Ultimate.Lock : null;
  }

  private static final class LargeBlueDotIcon implements Icon {
    private static final int ICON_HEIGHT = 16;
    private static final int DOT_DIAMETER = 6;

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
      PaintUtil.useCopy(g, g2 -> {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        float diameter = JBUIScale.scale((float)DOT_DIAMETER);
        float dotX = x + (getIconWidth() - diameter) / 2.0f;
        float dotY = y + (getIconHeight() - diameter) / 2.0f;

        g2.setColor(JBUI.CurrentTheme.IconBadge.INFORMATION);
        g2.fill(new Ellipse2D.Float(dotX, dotY, diameter, diameter));
      });
    }

    @Override
    public int getIconWidth() {
      return JBUIScale.scale(DOT_DIAMETER);
    }

    @Override
    public int getIconHeight() {
      return JBUIScale.scale(ICON_HEIGHT);
    }
  }

  @SuppressWarnings("unused")
  protected void setProjectIcon(JLabel projectIcon, Configurable configurable, @Nullable Project project, boolean selected) {
    if (project != null) {
      projectIcon.setIcon(AllIcons.General.ProjectConfigurable);
      projectIcon.setToolTipText(project.isDefault()
                                 ? IdeUICustomization.getInstance().projectMessage("configurable.default.project.tooltip")
                                 : IdeUICustomization.getInstance().projectMessage("configurable.current.project.tooltip"));
      projectIcon.setVisible(true);
    }
    else {
      projectIcon.setVisible(false);
    }
  }

  private final class MyTree extends SimpleTree {
    @Override
    public String getToolTipText(MouseEvent event) {
      if (event != null) {
        Component component = getDeepestRendererComponentAt(event.getX(), event.getY());
        if (component instanceof JLabel label) {
          if (label.getIcon() != null) {
            String text = label.getToolTipText();
            if (text != null) {
              return text;
            }
          }
        }
      }
      return super.getToolTipText(event);
    }

    @Override
    protected boolean paintNodes() {
      return false;
    }

    @Override
    public void setUI(TreeUI ui) {
      super.setUI(ui instanceof MyTreeUi ? ui : new MyTreeUi());
      setRowHeight(UIManager.getInt("SettingsTree.rowHeight"));
    }

    @Override
    protected void configureUiHelper(TreeUIHelper helper) {
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    protected void processMouseEvent(MouseEvent event) {
      MyTreeUi ui = (MyTreeUi)myTree.getUI();
      if (!ui.processMouseEvent(event)) {
        super.processMouseEvent(event);
      }
    }
  }

  private static final class MyTreeUi extends WideSelectionTreeUI {
    @Override
    public Rectangle getPathBounds(JTree tree, TreePath path) {
      Rectangle bounds = super.getPathBounds(tree, path);
      if (bounds != null) {
        bounds.width = Math.max(bounds.width, tree.getWidth() - bounds.x);
      }
      return bounds;
    }

    boolean processMouseEvent(MouseEvent event) {
      if (tree instanceof SimpleTree) {
        SimpleTree tree = (SimpleTree)super.tree;

        boolean toggleNow = MouseEvent.MOUSE_RELEASED == event.getID()
                            && UIUtil.isActionClick(event, MouseEvent.MOUSE_RELEASED)
                            && !isToggleEvent(event);

        if (toggleNow || MouseEvent.MOUSE_PRESSED == event.getID()) {
          Component component = tree.getDeepestRendererComponentAt(event.getX(), event.getY());
          if (component instanceof JLabel && NODE_ICON.equals(component.getName())) {
            MyControl.MyIcon icon = ObjectUtils.tryCast(((JLabel)component).getIcon(), MyControl.MyIcon.class);
            if (icon == null || icon.expanded == null) return false; // do not consume the mouse event for a leaf node
            if (toggleNow) {
              toggleExpandState(tree.getPathForLocation(event.getX(), event.getY()));
            }
            event.consume();
            return true;
          }
        }
      }
      return false;
    }

    @Override
    protected boolean shouldPaintExpandControl(TreePath path,
                                               int row,
                                               boolean isExpanded,
                                               boolean hasBeenExpanded,
                                               boolean isLeaf) {
      return false;
    }

    @Override
    protected void paintHorizontalPartOfLeg(Graphics g,
                                            Rectangle clipBounds,
                                            Insets insets,
                                            Rectangle bounds,
                                            TreePath path,
                                            int row,
                                            boolean isExpanded,
                                            boolean hasBeenExpanded,
                                            boolean isLeaf) {

    }

    @Override
    protected void paintVerticalPartOfLeg(Graphics g, Rectangle clipBounds, Insets insets, TreePath path) {
    }

    @Override
    public void paint(Graphics g, JComponent c) {
      GraphicsUtil.setupAntialiasing(g);
      super.paint(g, c);
    }

    @Override
    protected void paintRow(Graphics g,
                            Rectangle clipBounds,
                            Insets insets,
                            Rectangle bounds,
                            TreePath path,
                            int row,
                            boolean isExpanded,
                            boolean hasBeenExpanded,
                            boolean isLeaf) {
      if (tree != null) {
        bounds.width = tree.getWidth();
        JViewport viewport = ComponentUtil.getViewport(tree);
        if (viewport != null) {
          bounds.width = viewport.getWidth() - viewport.getViewPosition().x - insets.right / 2;
        }
        bounds.width -= bounds.x;
      }
      super.paintRow(g, clipBounds, insets, bounds, path, row, isExpanded, hasBeenExpanded, isLeaf);
    }

    @Override
    protected int getRowX(int row, int depth) {
      return JBUIScale.scale(getLeftMargin(depth - 1));
    }
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) {
      accessibleContext = new AccessibleSettingsTreeView();
    }
    return accessibleContext;
  }

  @ApiStatus.Internal
  protected final class AccessibleSettingsTreeView extends AccessibleJComponent {
    @Override
    public AccessibleRole getAccessibleRole() {
      return AccessibleRole.PANEL;
    }
  }

  /**
   * Triggers an async tree refilter and selects the given configurable after the tree is rebuilt.
   * Unlike {@link #select(Configurable)}, this method goes through {@link FilteringTreeModel#updateTree}
   * which atomically refilters the tree structure and adjusts the selection, avoiding race conditions
   * when the filter state has just been cleared synchronously.
   * <p>
   * The configurable must belong to this tree, because the node is found by instance identity.
   * A caller resolves its target in {@link SettingsNonModalDialog#getGroups()} of the open window.
   */
  void refilterAndSelect(@Nullable Configurable configurable) {
    myModel.updateTree(myTree, !myFilter.isEmptyFilter(), findNode(configurable));
  }

  void reloadWithSelection(@Nullable Configurable toSelect) {
    myRoot.cleanUpCache();
    myKeySelectionQueue.cancelPending();
    myConfigurableToNodeMap.clear();

    //remove expansion and selection (to avoid stuck old elements) before cleanup
    ClientProperty.put(myTree, RestoreSelectionListener.DISABLED, true);
    try {
      myTree.getSelectionModel().clearSelection();
    }
    finally {
      ClientProperty.remove(myTree, RestoreSelectionListener.DISABLED);
    }
    // The async tree model has no root before its first load, so nothing is expanded yet.
    Object root = myTree.getModel().getRoot();
    if (root != null) {
      myTree.collapsePath(new TreePath(root));
    }

    myModel.getTreeStructure().rebuild();
    myModel.getTreeStructure().refilter();
    myModel.invalidateAsync().thenRun(() -> {
      MyNode node = findNode(toSelect);
      if (node != null) {
        FilteringTreeStructure.FilteringNode filteringNode = myModel.getTreeStructure().getVisibleNodeFor(node);
        myModel.select(filteringNode, myTree, treePath -> {
        });
      }
    });
  }

  private @Nullable MyNode createNodeSafely(@NotNull CachingSimpleNode parent, @NotNull Configurable configurable, int level) {
    try {
      return new MyNode(parent, configurable, level);
    }
    catch (CancellationException e) {
      throw e;
    }
    catch (Throwable e) {
      LOG.error("Failed to load configurable " + configurable.getClass().getName(), e);
      return null;
    }
  }

}

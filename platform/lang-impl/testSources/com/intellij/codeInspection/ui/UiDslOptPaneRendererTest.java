// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ui;

import com.intellij.codeInsight.generation.ClassMember;
import com.intellij.codeInsight.generation.MemberChooserObject;
import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.options.CustomComponentExtension;
import com.intellij.codeInspection.options.LocMessage;
import com.intellij.codeInspection.options.OptCustom;
import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptionController;
import com.intellij.codeInspection.options.PlainMessage;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.ComponentValidator;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Ref;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.ui.ContextHelpLabel;
import com.intellij.ui.GroupHeaderSeparator;
import com.intellij.ui.SeparatorComponent;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.components.fields.ExpandableTextField;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.ListModel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Point;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static com.intellij.codeInspection.options.OptPane.checkbox;
import static com.intellij.codeInspection.options.OptPane.dropdown;
import static com.intellij.codeInspection.options.OptPane.expandableString;
import static com.intellij.codeInspection.options.OptPane.group;
import static com.intellij.codeInspection.options.OptPane.horizontalStack;
import static com.intellij.codeInspection.options.OptPane.multiSelector;
import static com.intellij.codeInspection.options.OptPane.number;
import static com.intellij.codeInspection.options.OptPane.pane;
import static com.intellij.codeInspection.options.OptPane.separator;
import static com.intellij.codeInspection.options.OptPane.string;
import static com.intellij.codeInspection.options.OptPane.tab;
import static com.intellij.codeInspection.options.OptPane.tabs;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class UiDslOptPaneRendererTest {
  @TestDisposable
  public Disposable myDisposable;

  private static class MyInspection extends LocalInspectionTool {
    public int myInt = 7;
    public double myDouble = 2.5;
    public int myNegativeInt = -1;
    public String myString = "default 1";
    public boolean myBoolean = false;
    public String myOption = "o1";

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        number("myInt", "before|after", 0, 10),
        number("myDouble", "", 0, 10),
        string("myString", "before|after"),
        dropdown("myOption", "before|after",
                 new OptDropdown.Option("o1", new PlainMessage("option 1")),
                 new OptDropdown.Option("o2", new PlainMessage("option 2"))
        ),
        separator(),
        checkbox("myBoolean", "")
          .description("description"),
        number("myNegativeInt", "", -1000, -1)
      );
    }
  }

  @Test
  public void testControls() {
    MyInspection inspection = new MyInspection();
    JComponent component = render(inspection);

    var textFields = UIUtil.findComponentsOfType(component, JBTextField.class);
    var checkBox = UIUtil.findComponentOfType(component, JCheckBox.class);
    var dropDown = UIUtil.findComponentOfType(component, ComboBox.class);

    assertEquals("7", textFields.get(0).getText());
    assertEquals("2.5", textFields.get(1).getText());
    assertEquals("default 1", textFields.get(2).getText());
    assertEquals("-1", textFields.get(3).getText());
    assertFalse(checkBox.isSelected());
    assertEquals("o1", ((OptDropdown.Option)dropDown.getSelectedItem()).key());
  }

  @Test
  public void testSplitLabel() {
    MyInspection inspection = new MyInspection();
    JComponent component = render(inspection);

    var labels = UIUtil.findComponentsOfType(component, JLabel.class);

    // Number splitLabel
    assertEquals("before", labels.get(0).getText());
    assertEquals("after", labels.get(1).getText());

    // String splitLabel
    assertEquals("before", labels.get(2).getText());
    assertEquals("after", labels.get(3).getText());

    // Dropdown splitLabel
    assertEquals("before", labels.get(4).getText());
    assertEquals("after", labels.get(5).getText());
  }

  @Test
  public void testListeners() {
    MyInspection inspection = new MyInspection();
    JComponent component = render(inspection);

    // Number
    var textFields = UIUtil.findComponentsOfType(component, JBTextField.class);
    textFields.get(0).setText("2");
    assertEquals(2, inspection.myInt);

    textFields.get(1).setText("1.25");
    assertEquals(1.25, inspection.myDouble);

    // String
    textFields.get(2).setText("foo");
    assertEquals("foo", inspection.myString);

    // CheckBox
    var checkBox = UIUtil.findComponentOfType(component, JCheckBox.class);
    checkBox.setSelected(true);
    assertTrue(inspection.myBoolean);

    // Dropdown
    var dropDown = UIUtil.findComponentOfType(component, ComboBox.class);
    dropDown.getModel().setSelectedItem("o2");
    assertEquals("o2", inspection.myOption);
  }

  @Test
  public void testSeparator() {
    MyInspection inspection = new MyInspection();
    JComponent component = render(inspection);
    var separator = UIUtil.findComponentOfType(component, SeparatorComponent.class);
    assertNotNull(separator);
  }

  @Test
  public void testDescription() {
    MyInspection inspection = new MyInspection();
    JComponent component = render(inspection);
    var contextHelp = UIUtil.findComponentOfType(component, ContextHelpLabel.class);
    assertNotNull(contextHelp);
  }

  private static class MyNestedControlsInspection extends LocalInspectionTool {
    public boolean myBoolean = false;
    public boolean myNestedBoolean = true;
    public int myInt1 = 0;
    public int myInt2 = 0;
    public int myInt3 = 0;
    public int myInt4 = 0;

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        checkbox("myBoolean", "", checkbox("myNestedBoolean", "")),
        group("Group Header",
              number("myInt1", "", 0, 0),
              number("myInt2", "", 0, 10),
              number("myInt3", "", 0, 10),
              number("myInt4", "", 0, 10)
        )
      );
    }
  }

  @Test
  public void testNestedControls() {
    MyNestedControlsInspection inspection = new MyNestedControlsInspection();
    JComponent component = render(inspection);

    // Checkbox nested controls
    var checkBoxes = UIUtil.findComponentsOfType(component, JCheckBox.class);
    assertEquals(2, checkBoxes.size());
    assertFalse(checkBoxes.get(1).isEnabled(), "Nested checkbox controls should be disabled if the checkbox is disabled.");

    // Group nested controls
    var integerFields = UIUtil.findComponentsOfType(component, JBTextField.class);
    assertEquals(4, integerFields.size());
  }

  private static class MyCheckboxListInspection extends LocalInspectionTool {
    public boolean foo = false;
    public boolean makeAbstract = false;
    public boolean bar = true;
    public boolean useGetters = false;
    public String prefix = "my";

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        group("Members", checkbox("foo", "foo()", checkbox("makeAbstract", "Make abstract")), checkbox("bar", "bar()")),
        group("Options", checkbox("useGetters", "Use getters"), string("prefix", "Prefix:"))
      );
    }
  }

  @Test
  public void testSelectAllButtonsUnderListOfCheckboxes() {
    MyCheckboxListInspection inspection = new MyCheckboxListInspection();
    JComponent component = new UiDslOptPaneRenderer().render(inspection.getOptionController(), inspection::getOptionsPane, myDisposable,
                                                             ProjectManager.getInstance().getDefaultProject(),
                                                             OptionPaneRendererSettings.DEFAULT.withSelectAllButtons());
    List<JButton> buttons = UIUtil.findComponentsOfType(component, JButton.class);
    assertEquals(List.of("Select all", "Unselect all"), ContainerUtil.map(buttons, JButton::getText));

    buttons.get(0).doClick();
    assertEquals("foo=true, makeAbstract=false, bar=true, useGetters=false", checkboxValues(inspection));
    buttons.get(1).doClick();
    assertEquals("foo=false, makeAbstract=false, bar=false, useGetters=false", checkboxValues(inspection));
  }

  @Test
  public void testNoSelectAllButtonsInInspectionSettings() {
    JComponent component = render(new MyCheckboxListInspection());
    assertEquals(List.of(), UIUtil.findComponentsOfType(component, JButton.class));
  }

  private static @NotNull String checkboxValues(@NotNull MyCheckboxListInspection inspection) {
    return "foo=" + inspection.foo + ", makeAbstract=" + inspection.makeAbstract + ", bar=" + inspection.bar +
           ", useGetters=" + inspection.useGetters;
  }

  private @NotNull JComponent render(InspectionProfileEntry inspection) {
    return new UiDslOptPaneRenderer().render(inspection.getOptionController(), inspection.getOptionsPane(),
                                             myDisposable, ProjectManager.getInstance().getDefaultProject());
  }

  private static class MyTabsInspection extends LocalInspectionTool {
    public boolean myBoolean = false;
    public int myInt = 0;

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        tabs(
          tab("Tab 1",
              checkbox("myBoolean", "")
          ), tab("Tab 2",
                 number("myInt", "", 0, 10)
          )
        )
      );
    }
  }

  @Test
  public void testTabs() {
    MyTabsInspection inspection = new MyTabsInspection();
    JComponent component = render(inspection);

    // Tabs
    var labels = UIUtil.findComponentsOfType(component, JLabel.class);
    assertTrue(ContainerUtil.exists(labels, label -> "Tab 1".equals(label.getText())));
    assertTrue(ContainerUtil.exists(labels, label -> "Tab 2".equals(label.getText())));

    // Controls inside tab panels
    var checkBoxes = UIUtil.findComponentsOfType(component, JCheckBox.class);
    assertEquals(1, checkBoxes.size());
    var integerFields = UIUtil.findComponentsOfType(component, JBTextField.class);
    assertEquals(1, integerFields.size());
  }

  private static class MyHorizontalStackInspection extends LocalInspectionTool {
    public boolean myBoolean = false;
    public int myInt = 0;

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        horizontalStack(
        checkbox("myBoolean", "Label"),
              number("myInt", "Split|Label", 0, 0)
        )
      );
    }
  }

  @Test
  public void testHorizontalStack() {
    MyHorizontalStackInspection inspection = new MyHorizontalStackInspection();
    JComponent component = render(inspection);

    var checkBoxes = UIUtil.findComponentsOfType(component, JCheckBox.class);
    assertEquals(1, checkBoxes.size());

    var integerFields = UIUtil.findComponentsOfType(component, JBTextField.class);
    assertEquals(1, integerFields.size());

    // Split label support
    var labels = UIUtil.findComponentsOfType(component, JLabel.class);
    assertEquals(2, labels.size());
  }

  private static class MyExpandableFieldInspection extends LocalInspectionTool {
    public String str = "hello,world";

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(expandableString("str", "Enter str", ","));
    }
  }
  
  @Test
  public void testExpandableField() {
    MyExpandableFieldInspection inspection = new MyExpandableFieldInspection();
    JComponent component = render(inspection);
    ExpandableTextField field = UIUtil.findComponentOfType(component, ExpandableTextField.class);
    String text = field.getText();
    assertEquals("hello,world", text);
  }

  private static class StringElement implements OptMultiSelector.OptElement {
    private final String s;

    private StringElement(String s) { this.s = s; }

    @Override
    public @NotNull String getText() { return s; }
  }

  private static class MyMultiSelectorInspection extends LocalInspectionTool {
    public List<StringElement> elements = List.of(new StringElement("String"), new StringElement("Integer"), new StringElement("Double"));
    public List<StringElement> chosen = List.of(elements.get(0));

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        multiSelector("chosen", elements, OptMultiSelector.SelectionMode.SINGLE)
      );
    }
  }

  @Test
  public void testMultiSelectorControl1() {
    MyMultiSelectorInspection inspection = new MyMultiSelectorInspection();
    JComponent component = render(inspection);
    //noinspection unchecked
    JBList<OptMultiSelector.OptElement> list = UIUtil.findComponentOfType(component, JBList.class);
    assertEquals(inspection.chosen, list.getSelectedValuesList());
    ApplicationManager.getApplication().invokeAndWait(() -> {
      list.setSelectedIndex(1);
    });
    assertEquals("Integer", list.getSelectedValue().getText());
    assertEquals("Integer", inspection.chosen.get(0).getText());
    ApplicationManager.getApplication().invokeAndWait(() -> {
      list.setSelectedIndices(new int[]{0, 2});
    });
    assertEquals(1, list.getSelectedValuesList().size());
  }

  private static class MyMultiSelectorInspection2 extends LocalInspectionTool {
    public List<StringElement> elements = List.of(new StringElement("String"), new StringElement("Integer"), new StringElement("Double"));
    public List<StringElement> chosen = List.of();

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        multiSelector("chosen", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)
      );
    }
  }

  @Test
  public void testMultiSelectorControl2() {
    MyMultiSelectorInspection2 inspection = new MyMultiSelectorInspection2();
    JComponent component = render(inspection);
    //noinspection unchecked
    JBList<OptMultiSelector.OptElement> list = UIUtil.findComponentOfType(component, JBList.class);
    assertEquals(inspection.chosen, list.getSelectedValuesList());
    ApplicationManager.getApplication().invokeAndWait(() -> {
      list.setSelectedIndices(new int[]{0, 2});
    });
    assertEquals("String", list.getSelectedValuesList().get(0).getText());
    assertEquals("Double", list.getSelectedValuesList().get(1).getText());
    assertEquals(inspection.chosen, list.getSelectedValuesList());
  }

  private static class MyLabeledMultiSelectorInspection extends LocalInspectionTool {
    public List<StringElement> elements = List.of(new StringElement("String"), new StringElement("Integer"));
    public List<StringElement> chosen = List.of();
    private final boolean myInGroup;

    private MyLabeledMultiSelectorInspection(boolean inGroup) { myInGroup = inGroup; }

    @Override
    public @NotNull OptPane getOptionsPane() {
      return myInGroup
             ? pane(group("Types:", multiSelector("chosen", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)))
             : pane(multiSelector("chosen", "Types:", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY));
    }
  }

  @Test
  public void testMultiSelectorLabelIsAboveTheListWithoutIndent() {
    int labeledIndent = getListIndentFromLabel(new MyLabeledMultiSelectorInspection(false));
    int groupIndent = getListIndentFromLabel(new MyLabeledMultiSelectorInspection(true));
    assertTrue(labeledIndent < groupIndent, "the list of a labeled selector: " + labeledIndent + ", in a group: " + groupIndent);
  }

  /**
   * @return the distance from the left edge of the label "Types:" to the left edge of the list of the selector
   */
  private int getListIndentFromLabel(@NotNull InspectionProfileEntry inspection) {
    JComponent component = render(inspection);
    JLabel label = ContainerUtil.find(UIUtil.findComponentsOfType(component, JLabel.class), l -> "Types:".equals(l.getText()));
    assertNotNull(label);
    JBScrollPane scroll = UIUtil.findComponentOfType(component, JBScrollPane.class);
    assertNotNull(scroll);
    Ref<Point> labelLocation = new Ref<>();
    Ref<Point> scrollLocation = new Ref<>();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      component.setSize(600, 400);
      UIUtil.uiTraverser(component).forEach(Component::doLayout);
      labelLocation.set(SwingUtilities.convertPoint(label, 0, 0, component));
      scrollLocation.set(SwingUtilities.convertPoint(scroll, 0, 0, component));
    });
    assertTrue(labelLocation.get().y < scrollLocation.get().y);
    return scrollLocation.get().x - labelLocation.get().x;
  }

  private record ParentElement(@NotNull String getText) implements MemberChooserObject {
    @Override
    public void renderTreeNode(SimpleColoredComponent component, JTree tree) { }
  }

  private record ChildElement(@NotNull String getText, @NotNull ParentElement getParentNodeDelegate) implements ClassMember {
    @Override
    public void renderTreeNode(SimpleColoredComponent component, JTree tree) { }
  }

  private static class MyValidatedMultiSelectorInspection extends LocalInspectionTool {
    public List<StringElement> elements = List.of(new StringElement("String"), new StringElement("Integer"));
    public List<StringElement> first = new ArrayList<>(elements);
    public List<StringElement> second = List.of();

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        multiSelector("first", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY),
        multiSelector("second", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)
          .validator(selection -> first.containsAll(selection) ? null : "not in first")
      );
    }
  }

  @Test
  public void testMultiSelectorValidatorReadsAnotherSelector() {
    MyValidatedMultiSelectorInspection inspection = new MyValidatedMultiSelectorInspection();
    JComponent component = render(inspection);
    //noinspection rawtypes
    List<JBList> lists = UIUtil.findComponentsOfType(component, JBList.class);
    JBScrollPane secondScroll = Objects.requireNonNull(UIUtil.getParentOfType(JBScrollPane.class, lists.get(1)));
    ApplicationManager.getApplication().invokeAndWait(() -> {
      lists.get(1).setSelectedIndices(new int[]{0, 1});
      assertNull(findValidationMessage(secondScroll));
      lists.get(0).setSelectedIndices(new int[]{0});
      assertEquals("not in first", findValidationMessage(secondScroll));
      lists.get(1).setSelectedIndices(new int[]{0});
      assertNull(findValidationMessage(secondScroll));
    });
  }

  private static @Nullable String findValidationMessage(@NotNull JComponent component) {
    ValidationInfo info = ComponentValidator.getInstance(component).orElseThrow().getValidationInfo();
    return info == null ? null : info.message;
  }

  private static class MyGroupedMultiSelectorInspection extends LocalInspectionTool {
    private static final ParentElement CHILD_CLASS = new ParentElement("Child");
    private static final ParentElement PARENT_CLASS = new ParentElement("Parent");

    public List<ChildElement> elements = List.of(new ChildElement("a", CHILD_CLASS), new ChildElement("x", PARENT_CLASS),
                                                 new ChildElement("b", CHILD_CLASS), new ChildElement("y", PARENT_CLASS));
    public List<ChildElement> chosen = List.of(elements.get(2), elements.get(1));

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        multiSelector("chosen", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)
      );
    }
  }

  @Test
  public void testMultiSelectorGroupedByParent() {
    MyGroupedMultiSelectorInspection inspection = new MyGroupedMultiSelectorInspection();
    JComponent component = render(inspection);
    //noinspection unchecked
    JBList<OptMultiSelector.OptElement> list = UIUtil.findComponentOfType(component, JBList.class);
    assertEquals(List.of("a", "b", "x", "y"), getTexts(list));
    assertEquals(List.of("b", "x"), ContainerUtil.map(list.getSelectedValuesList(), OptMultiSelector.OptElement::getText));
    assertEquals(Arrays.asList("Child", null, "Parent", null), getSeparatorCaptions(list));
  }

  private static class MySameParentMultiSelectorInspection extends LocalInspectionTool {
    private static final ParentElement PARENT_CLASS = new ParentElement("Parent");

    public List<ChildElement> elements = List.of(new ChildElement("b", PARENT_CLASS), new ChildElement("a", PARENT_CLASS));
    public List<ChildElement> chosen = List.of();

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        multiSelector("chosen", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)
      );
    }
  }

  @Test
  public void testMultiSelectorWithOneParentHasNoSeparator() {
    MySameParentMultiSelectorInspection inspection = new MySameParentMultiSelectorInspection();
    JComponent component = render(inspection);
    //noinspection unchecked
    JBList<OptMultiSelector.OptElement> list = UIUtil.findComponentOfType(component, JBList.class);
    assertEquals(List.of("b", "a"), getTexts(list));
    assertEquals(Arrays.asList(null, null), getSeparatorCaptions(list));
  }

  private record GroupedElement(@NotNull String getText, @Nullable String getGroupName) implements OptMultiSelector.OptElement {
  }

  private static class MyPartlyGroupedMultiSelectorInspection extends LocalInspectionTool {
    public List<GroupedElement> elements = List.of(new GroupedElement("a", null), new GroupedElement("x", "Group"),
                                                   new GroupedElement("b", null), new GroupedElement("y", "Group"));
    public List<GroupedElement> chosen = List.of(elements.get(3));

    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        multiSelector("chosen", elements, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)
      );
    }
  }

  @Test
  public void testMultiSelectorElementsWithoutGroupHaveNoSeparator() {
    MyPartlyGroupedMultiSelectorInspection inspection = new MyPartlyGroupedMultiSelectorInspection();
    JComponent component = render(inspection);
    //noinspection unchecked
    JBList<OptMultiSelector.OptElement> list = UIUtil.findComponentOfType(component, JBList.class);
    assertEquals(List.of("a", "b", "x", "y"), getTexts(list));
    assertEquals(List.of("y"), ContainerUtil.map(list.getSelectedValuesList(), OptMultiSelector.OptElement::getText));
    assertEquals(Arrays.asList(null, null, "Group", null), getSeparatorCaptions(list));
  }

  private static @NotNull List<String> getTexts(@NotNull JBList<OptMultiSelector.OptElement> list) {
    ListModel<OptMultiSelector.OptElement> model = list.getModel();
    List<String> texts = new ArrayList<>();
    for (int i = 0; i < model.getSize(); i++) {
      texts.add(model.getElementAt(i).getText());
    }
    return texts;
  }

  /**
   * @return the caption of the visible separator above each element of the list, or null for an element without a separator
   */
  private static @NotNull List<String> getSeparatorCaptions(@NotNull JBList<OptMultiSelector.OptElement> list) {
    List<String> captions = new ArrayList<>();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      ListModel<OptMultiSelector.OptElement> model = list.getModel();
      for (int i = 0; i < model.getSize(); i++) {
        Component cell = list.getCellRenderer().getListCellRendererComponent(list, model.getElementAt(i), i, false, false);
        GroupHeaderSeparator separator = UIUtil.findComponentOfType((JComponent)cell, GroupHeaderSeparator.class);
        captions.add(separator != null && separator.isVisible() ? separator.getCaption() : null);
      }
    });
    return captions;
  }

  @Test
  public void testCustomControlWithLabel() {
    CustomComponentExtension.EP_NAME.getPoint().registerExtension(
      new CustomComponentExtensionWithSwingRenderer<String>("labeled") {
        @Override
        public @NotNull String serializeData(String s) {
          return s;
        }

        @Override
        public String deserializeData(@NotNull String data) {
          return data;
        }

        @Override
        public @NotNull JComponent render(String data, @NotNull OptionController controller, @NotNull Project project,
                                          @NotNull Runnable refreshPane) {
          return new JComboBox<>();
        }
      }, myDisposable);

    final String expectedLabel = "MyLabel";
    var inspection = new LocalInspectionTool() {
      @Override
      public @NotNull OptPane getOptionsPane() {
        return pane(new OptCustom("labeled", "bindId", new PlainMessage(expectedLabel)));
      }
    };

    final JComponent component = render(inspection);

    final JLabel label = UIUtil.findComponentOfType(component, JLabel.class);
    assertNotNull(label);
    assertEquals(expectedLabel, label.getText());
  }

  @Test
  public void testCustomControlWithController() {
    CustomComponentExtension.EP_NAME.getPoint().registerExtension(
      new CustomComponentExtensionWithSwingRenderer<String>("controlled") {
        @Override
        public @NotNull String serializeData(String s) {
          return s;
        }

        @Override
        public String deserializeData(@NotNull String data) {
          return data;
        }

        @Override
        public @NotNull JComponent render(String data, @NotNull OptionController controller, @NotNull Project project,
                                          @NotNull Runnable refreshPane) {
          return new JLabel("val:" + controller.getOption(data));
        }
      }, myDisposable);

    var inspection = new LocalInspectionTool() {
      public static final String myOption = "initial";

      @Override
      public @NotNull OptPane getOptionsPane() {
        return pane(new OptCustom("controlled", "myOption", LocMessage.empty()));
      }
    };

    final JComponent component = render(inspection);

    final JLabel label = UIUtil.findComponentOfType(component, JLabel.class);
    assertNotNull(label);
    assertEquals("val:" + inspection.myOption, label.getText());
  }

  @Test
  public void testCustomControlRefreshesPane() {
    CustomComponentExtension.EP_NAME.getPoint().registerExtension(
      new CustomComponentExtensionWithSwingRenderer<String>("refreshing") {
        @Override
        public @NotNull String serializeData(String s) {
          return s;
        }

        @Override
        public String deserializeData(@NotNull String data) {
          return data;
        }

        @Override
        public @NotNull JComponent render(String data, @NotNull OptionController controller, @NotNull Project project,
                                          @NotNull Runnable refreshPane) {
          JButton button = new JButton("refresh");
          button.addActionListener(_ -> refreshPane.run());
          return button;
        }
      }, myDisposable);

    List<OptDropdown.Option> options = new ArrayList<>(List.of(new OptDropdown.Option("o1", new PlainMessage("option 1"))));
    var inspection = new LocalInspectionTool() {
      public String myOption = "o1";

      @Override
      public @NotNull OptPane getOptionsPane() {
        return pane(horizontalStack(dropdown("myOption", "", options.toArray(OptDropdown.Option[]::new)),
                                    new OptCustom("refreshing", "", LocMessage.empty())));
      }
    };
    Project project = ProjectManager.getInstance().getDefaultProject();
    JComponent component = new UiDslOptPaneRenderer().render(inspection.getOptionController(), inspection::getOptionsPane,
                                                             myDisposable, project);
    assertEquals(1, UIUtil.findComponentOfType(component, JComboBox.class).getItemCount());

    options.add(new OptDropdown.Option("o2", new PlainMessage("option 2")));
    inspection.myOption = "o2";
    ContainerUtil.find(UIUtil.findComponentsOfType(component, JButton.class), button -> "refresh".equals(button.getText())).doClick();

    JComboBox<?> comboBox = UIUtil.findComponentOfType(component, JComboBox.class);
    assertEquals(2, comboBox.getItemCount());
    assertEquals("o2", ((OptDropdown.Option)comboBox.getSelectedItem()).key());
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.generation;

import com.intellij.codeInsight.options.JavaConfigurationDialogKind;
import com.intellij.codeInspection.options.OptDropdown;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptRegularComponent;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.java.JavaBundle;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModEditOptions;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.DumbModeAccessType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;
import org.jetbrains.java.generate.exception.GenerateCodeException;
import org.jetbrains.java.generate.template.TemplatesManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Generates getters, setters, or both, with a {@link ModEditOptions} form instead of the Swing dialog of {@link GenerateGetterSetterHandlerBase}.
 * Thus, the action works in each client that shows a {@link ModEditOptions} form, for example, in LSP.
 * <p>
 * The form has a field selector, a template drop-down with the button to edit the templates for each kind of accessor,
 * and the "Copy all annotations" checkbox.
 * The field selector of the setters has only the fields that can have a setter, thus it has no final field.
 * As the dialog, the action makes the selected templates the default ones and stores the checkbox.
 */
public final class GenerateGetterSetterModCommandAction implements ModCommandAction {
  private final @NotNull Mode myMode;

  private GenerateGetterSetterModCommandAction(@NotNull Mode mode) {
    myMode = mode;
  }

  /** @return the action that generates getters */
  public static @NotNull ModCommandAction getters() {
    return new GenerateGetterSetterModCommandAction(Mode.GETTERS);
  }

  /** @return the action that generates setters */
  public static @NotNull ModCommandAction setters() {
    return new GenerateGetterSetterModCommandAction(Mode.SETTERS);
  }

  /** @return the action that generates getters and setters */
  public static @NotNull ModCommandAction gettersAndSetters() {
    return new GenerateGetterSetterModCommandAction(Mode.GETTERS_AND_SETTERS);
  }

  @Override
  public @NotNull String getFamilyName() {
    return JavaBundle.message(myMode.myNameKey);
  }

  @Override
  public @Nullable Presentation getPresentation(@NotNull ActionContext context) {
    return findTargetClass(context) == null ? null : Presentation.of(getFamilyName());
  }

  @Override
  public @NotNull ModCommand perform(@NotNull ActionContext context) {
    PsiClass aClass = findTargetClass(context);
    if (aClass == null) return ModCommand.nop();
    GenerateGetterSetterHandlerBase handler = myMode.createHandler();
    ClassMember[] allMembers = handler.getAllOriginalMembers(aClass);
    if (allMembers == null) return ModCommand.error(handler.getNothingFoundMessage());
    if (allMembers.length == 0) return ModCommand.error(handler.getNothingAcceptedMessage());

    List<FieldElement> members = ContainerUtil.map(allMembers, FieldElement::new);
    // The Swing dialog selects the field at the caret, or else the first field.
    FieldElement preselection = Objects.requireNonNullElse(
      ContainerUtil.find(members, member -> member.contains(context.offset())), members.getFirst());

    boolean annotationsAvailable = aClass.getLanguage() == JavaLanguage.INSTANCE;
    boolean copyAllAnnotations = annotationsAvailable && JavaRefactoringSettings.getInstance().GENERATE_ALL_ANNOTATIONS;
    String getterTemplate = myMode.myGetters ? GetterTemplatesManager.getInstance().getDefaultTemplate().getName() : null;
    String setterTemplate = myMode.mySetters ? SetterTemplatesManager.getInstance().getDefaultTemplate().getName() : null;

    int offset = context.offset();
    return ModCommand.editOptions(aClass,
                                  JavaBundle.message(myMode.myTitleKey),
                                  () -> new AccessorOptions(myMode, members, annotationsAvailable, List.of(preselection),
                                                            getterTemplate, setterTemplate, copyAllAnnotations),
                                  true,
                                  (cls, options) -> storeOptions(cls, options).andThen(generate(cls, offset, members, options)));
  }

  /**
   * Makes the selected templates the default ones and stores the checkbox, as the Swing dialog does.
   */
  private static @NotNull ModCommand storeOptions(@NotNull PsiClass aClass, @NotNull AccessorOptions options) {
    ModCommand command = ModCommand.nop();
    if (options.getterTemplate != null) {
      command = command.andThen(GetterTemplatesManager.getInstance().updateDefaultTemplate(aClass, options.getterTemplate));
    }
    if (options.setterTemplate != null) {
      command = command.andThen(SetterTemplatesManager.getInstance().updateDefaultTemplate(aClass, options.setterTemplate));
    }
    if (options.myAnnotationsAvailable && options.copyAllAnnotations != JavaRefactoringSettings.getInstance().GENERATE_ALL_ANNOTATIONS) {
      command = command.andThen(ModCommand.updateOption(aClass, "JavaRefactoringSettings.GENERATE_ALL_ANNOTATIONS", options.copyAllAnnotations));
    }
    return command;
  }

  /**
   * @return the class at the caret, like {@link GenerateMembersHandlerBase} finds it,
   * or null when the class is an interface or has no field for the accessors of the mode
   */
  private @Nullable PsiClass findTargetClass(@NotNull ActionContext context) {
    if (!(context.file() instanceof PsiJavaFile file) || file instanceof PsiCompiledElement) return null;
    PsiClass aClass = OverrideImplementUtil.getContextClass(file, context.offset(), false);
    if (aClass == null || aClass.isInterface() || aClass instanceof SyntheticElement) return null;
    return myMode.createHandler().hasMembers(aClass) ? aClass : null;
  }

  private @NotNull ModCommand generate(@NotNull PsiClass aClass,
                                       int offset,
                                       @NotNull List<FieldElement> allMembers,
                                       @NotNull AccessorOptions options) {
    GetterSetterGenerationOptions generationOptions =
      new GetterSetterGenerationOptions(options.copyAllAnnotations, options.getterTemplate, options.setterTemplate);
    // The order of the field selector, not the order of the selection.
    List<ClassMember> selected = ContainerUtil.map(ContainerUtil.filter(allMembers, options.members::contains), FieldElement::member);
    List<GenerationInfo> prototypes = new ArrayList<>();
    try {
      DumbModeAccessType.RELIABLE_DATA_ONLY.ignoreDumbMode(() -> {
        for (ClassMember member : selected) {
          if (myMode.myGetters) {
            ContainerUtil.addAll(prototypes, GenerateGetterHandler.generateGetters(aClass, member, generationOptions));
          }
          if (myMode.mySetters) {
            ContainerUtil.addAll(prototypes, GenerateSetterHandler.generateSetters(aClass, member, generationOptions));
          }
        }
      });
    }
    catch (GenerateCodeException e) {
      return ModCommand.error(Objects.requireNonNullElse(e.getMessage(), myMode.createHandler().getNothingFoundMessage()));
    }
    if (prototypes.isEmpty()) {
      return ModCommand.error(myMode.createHandler().getNothingFoundMessage());
    }

    ModCommand command = ModCommand.psiUpdate(aClass, (cls, updater) -> insert(cls, offset, prototypes, updater));
    if (myMode == Mode.GETTERS_AND_SETTERS && ContainerUtil.exists(selected, member -> member instanceof PsiFieldMember fieldMember &&
                                                                                       GetterSetterPrototypeProvider.isReadOnlyProperty(fieldMember.getElement()))) {
      command = command.andThen(ModCommand.info(JavaBundle.message("generate.getter.and.setter.error.setters.for.read.only.not.generated")));
    }
    return command;
  }

  /**
   * Inserts the prototypes into the writable copy of the class, like {@link GenerateMembersHandlerBase} does,
   * runs the code cleanup on them, and puts the caret into the first generated method.
   */
  private static void insert(@NotNull PsiClass aClass, int offset, @NotNull List<GenerationInfo> prototypes, @NotNull ModPsiUpdater updater) {
    List<GenerationInfo> inserted = GenerateMembersUtil.insertMembersAtOffset(aClass, offset, prototypes);
    CodeStyleManager manager = CodeStyleManager.getInstance(aClass.getProject());
    for (GenerationInfo info : inserted) {
      PsiMember member = info.getPsiMember();
      if (member != null) {
        manager.reformat(member);
      }
    }
    GenerateMembersUtil.cleanupAndPositionCaret(inserted, updater, false);
  }

  private enum Mode {
    GETTERS("generate.getter.action.name", "generate.getter.fields.chooser.title", "Generate_Getter_Dialog", true, false),
    SETTERS("generate.setter.action.name", "generate.setter.fields.chooser.title", "Generate_Setter_Dialog", false, true),
    GETTERS_AND_SETTERS("generate.getter.setter.action.name", "generate.getter.setter.title", "Getter_and_Setter_Templates_Dialog",
                        true, true);

    private final @PropertyKey(resourceBundle = JavaBundle.BUNDLE) String myNameKey;
    private final @PropertyKey(resourceBundle = JavaBundle.BUNDLE) String myTitleKey;
    private final @NotNull String myHelpId;
    private final boolean myGetters;
    private final boolean mySetters;

    Mode(@PropertyKey(resourceBundle = JavaBundle.BUNDLE) String nameKey,
         @PropertyKey(resourceBundle = JavaBundle.BUNDLE) String titleKey,
         @NotNull String helpId,
         boolean getters,
         boolean setters) {
      myNameKey = nameKey;
      myTitleKey = titleKey;
      myHelpId = helpId;
      myGetters = getters;
      mySetters = setters;
    }

    /**
     * @return a new handler. A handler has the state of its dialog, thus the action does not keep one.
     */
    @NotNull GenerateGetterSetterHandlerBase createHandler() {
      return switch (this) {
        case GETTERS -> new GenerateGetterHandler();
        case SETTERS -> new GenerateSetterHandler();
        case GETTERS_AND_SETTERS -> new GenerateGetterAndSetterHandler();
      };
    }

    /**
     * @return the label of the template drop-down. The Swing dialog names the kind of accessor only when it has two drop-downs.
     */
    @NotNull @NlsContexts.Label String templateLabel(boolean getter) {
      if (this != GETTERS_AND_SETTERS) return JavaBundle.message("generate.equals.hashcode.template");
      return JavaBundle.message(getter ? "generate.getter.template" : "generate.setter.template");
    }
  }

  /**
   * Adds the template drop-down with the button to edit the templates.
   * The key and the label of an option are the name of the template.
   *
   * @param template        the name of the selected template
   * @param defaultTemplate the name of the default template when the pane was built last time
   * @return the name of the selected template, or of the default template when the manager has no template with this name anymore
   * or the default template has changed. The dialog of the button makes its selected template the default one, and the Swing dialog
   * selects it then.
   */
  private static @NotNull String addTemplateDropdown(@NotNull List<OptRegularComponent> components,
                                                     @NotNull String bindId,
                                                     @NotNull @NlsContexts.Label String label,
                                                     @NotNull TemplatesManager manager,
                                                     @NotNull JavaConfigurationDialogKind settingsKind,
                                                     @NotNull String template,
                                                     @NotNull String defaultTemplate) {
    List<OptDropdown.Option> options = ContainerUtil.map(manager.getAllTemplates(), t -> OptPane.option(t.getName(), t.getName()));
    components.add(OptPane.horizontalStack(OptPane.dropdown(bindId, label, options.toArray(OptDropdown.Option[]::new)),
                                           settingsKind.button()));
    String currentDefault = manager.getDefaultTemplate().getName();
    if (!currentDefault.equals(defaultTemplate)) return currentDefault;
    return ContainerUtil.exists(options, option -> option.key().equals(template)) ? template : currentDefault;
  }

  /**
   * An element of the field selector.
   */
  private record FieldElement(@NotNull ClassMember member) implements OptMultiSelector.OptElement {
    @Override
    public @NotNull String getText() {
      return member.getText();
    }

    boolean contains(int offset) {
      if (!(member instanceof PsiElementClassMember<?> elementMember)) return false;
      TextRange range = elementMember.getElement().getTextRange();
      return range != null && range.contains(offset);
    }
  }

  /**
   * The state of the form. The default option controller binds a control to the field with the name of its bind ID.
   * <p>
   * The constructor gets the fields from a read action.
   * {@link #getOptionsPane()} reads the current templates. Thus, the drop-downs show the changes of the template settings
   * after the renderer refreshes the pane. It needs no PSI access, and the IDE can call it on the EDT.
   */
  private static final class AccessorOptions implements OptionContainer {
    private final @NotNull Mode myMode;
    private final @NotNull List<FieldElement> myAllMembers;
    private final boolean myAnnotationsAvailable;

    @SuppressWarnings("FieldMayBeFinal") private @NotNull List<FieldElement> members;
    private @Nullable String getterTemplate;
    private @Nullable String setterTemplate;
    private @Nullable String myGetterDefault;
    private @Nullable String mySetterDefault;
    @SuppressWarnings("FieldMayBeFinal") private boolean copyAllAnnotations;

    /**
     * @param getterTemplate the name of the initial getter template, or null when the mode has no getters
     * @param setterTemplate the name of the initial setter template, or null when the mode has no setters
     */
    private AccessorOptions(@NotNull Mode mode,
                            @NotNull List<FieldElement> allMembers,
                            boolean annotationsAvailable,
                            @NotNull List<FieldElement> members,
                            @Nullable String getterTemplate,
                            @Nullable String setterTemplate,
                            boolean copyAllAnnotations) {
      myMode = mode;
      myAllMembers = allMembers;
      myAnnotationsAvailable = annotationsAvailable;
      this.members = new ArrayList<>(members);
      this.getterTemplate = getterTemplate;
      this.setterTemplate = setterTemplate;
      myGetterDefault = getterTemplate;
      mySetterDefault = setterTemplate;
      this.copyAllAnnotations = copyAllAnnotations;
    }

    @Override
    public @NotNull OptPane getOptionsPane() {
      List<OptRegularComponent> components = new ArrayList<>();
      components.add(OptPane.multiSelector("members", myAllMembers, OptMultiSelector.SelectionMode.MULTIPLE));
      if (getterTemplate != null && myGetterDefault != null) {
        TemplatesManager manager = GetterTemplatesManager.getInstance();
        getterTemplate = addTemplateDropdown(components, "getterTemplate", myMode.templateLabel(true), manager,
                                             JavaConfigurationDialogKind.GETTER_TEMPLATES, getterTemplate, myGetterDefault);
        myGetterDefault = manager.getDefaultTemplate().getName();
      }
      if (setterTemplate != null && mySetterDefault != null) {
        TemplatesManager manager = SetterTemplatesManager.getInstance();
        setterTemplate = addTemplateDropdown(components, "setterTemplate", myMode.templateLabel(false), manager,
                                             JavaConfigurationDialogKind.SETTER_TEMPLATES, setterTemplate, mySetterDefault);
        mySetterDefault = manager.getDefaultTemplate().getName();
      }
      if (myAnnotationsAvailable) {
        components.add(OptPane.checkbox("copyAllAnnotations", JavaBundle.message("generate.getter.setter.generate.all.annotations"))
                         .description(JavaBundle.message("generate.getter.setter.generate.all.annotations.tooltip")));
      }
      return new OptPane(components, myMode.myHelpId);
    }
  }
}

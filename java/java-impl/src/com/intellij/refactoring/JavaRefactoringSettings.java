// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring;

import com.intellij.codeInspection.options.OptionController;
import com.intellij.codeInspection.options.OptionControllerProvider;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.SettingsCategory;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiModifier;
import com.intellij.util.xmlb.XmlSerializerUtil;
import org.jetbrains.annotations.NotNull;

@State(name = "RefactoringSettings", storages = @Storage("baseRefactoring.xml"), category = SettingsCategory.CODE)
public class JavaRefactoringSettings implements PersistentStateComponent<JavaRefactoringSettings> {
  // properties should be public in order to get saved by DefaultExternalizable implementation

  public boolean RENAME_SEARCH_IN_COMMENTS_FOR_PACKAGE = false;
  public boolean RENAME_SEARCH_IN_COMMENTS_FOR_CLASS = false;
  public boolean RENAME_SEARCH_IN_COMMENTS_FOR_METHOD = false;
  public boolean RENAME_SEARCH_IN_COMMENTS_FOR_FIELD = false;
  public boolean RENAME_SEARCH_IN_COMMENTS_FOR_VARIABLE = true;

  public boolean RENAME_SEARCH_FOR_TEXT_FOR_PACKAGE = true;
  public boolean RENAME_SEARCH_FOR_TEXT_FOR_CLASS = true;
  public boolean RENAME_SEARCH_FOR_TEXT_FOR_METHOD = false;
  public boolean RENAME_SEARCH_FOR_TEXT_FOR_FIELD = false;
  public boolean RENAME_SEARCH_FOR_TEXT_FOR_VARIABLE = true;

  public boolean ENCAPSULATE_FIELDS_USE_ACCESSORS_WHEN_ACCESSIBLE = true;

  public boolean EXTRACT_INTERFACE_PREVIEW_USAGES = true;

  public boolean MOVE_SEARCH_IN_COMMENTS = true;
  public boolean MOVE_SEARCH_FOR_TEXT = true;

  public boolean TYPE_COOK_DROP_CASTS = true;
  public boolean TYPE_COOK_PRESERVE_RAW_ARRAYS = true;
  public boolean TYPE_COOK_LEAVE_OBJECT_PARAMETERIZED_TYPES_RAW = true;
  public boolean TYPE_COOK_EXHAUSTIVE;
  public boolean TYPE_COOK_COOK_OBJECTS;
  public boolean TYPE_COOK_PRODUCE_WILDCARDS;

  public int INTRODUCE_PARAMETER_REPLACE_FIELDS_WITH_GETTERS;
  public int EXTRACT_INTERFACE_JAVADOC;
  public int EXTRACT_SUPERCLASS_JAVADOC;

  public boolean INTRODUCE_PARAMETER_DELETE_LOCAL_VARIABLE;
  public boolean INTRODUCE_PARAMETER_USE_INITIALIZER;

  public String INTRODUCE_FIELD_VISIBILITY;
  public int PULL_UP_MEMBERS_JAVADOC;

  public boolean INLINE_METHOD_THIS;
  public boolean INLINE_METHOD_KEEP;
  public boolean INLINE_SUPER_CLASS_THIS;
  public boolean INLINE_FIELD_THIS;
  public boolean INLINE_FIELD_KEEP;
  public boolean INLINE_LOCAL_THIS;
  public boolean INHERITANCE_TO_DELEGATION_DELEGATE_OTHER;

  @PsiModifier.ModifierConstant
  public String INTRODUCE_CONSTANT_VISIBILITY;

  public Boolean INTRODUCE_LOCAL_CREATE_FINALS;
  public Boolean INTRODUCE_LOCAL_CREATE_VAR_TYPE = false;
  public Boolean INTRODUCE_PARAMETER_CREATE_FINALS;
  public Boolean INTRODUCE_CONSTANT_REPLACE_ALL = false;

  public boolean INLINE_CLASS_SEARCH_IN_COMMENTS = true;
  public boolean INLINE_CLASS_SEARCH_IN_NON_JAVA = true;

  @SuppressWarnings({"WeakerAccess"}) public boolean RENAME_INHERITORS = true;
  @SuppressWarnings({"WeakerAccess"}) public boolean RENAME_PARAMETER_IN_HIERARCHY = true;
  @SuppressWarnings({"WeakerAccess"}) public boolean RENAME_VARIABLES = true;
  @SuppressWarnings({"WeakerAccess"}) public boolean RENAME_ACCESSORS = true;
  @SuppressWarnings({"WeakerAccess"}) public boolean RENAME_TESTS = true;
  @SuppressWarnings({"WeakerAccess"}) public boolean RENAME_OVERLOADS = true;

  public boolean RENAME_TEST_METHODS = false; // not enabled by default because it worsens rename performance
  public boolean EXTRACT_STATIC_METHOD = true;
  public boolean EXTRACT_STATIC_METHOD_AND_PASS_FIELDS = false;

  public boolean GENERATE_ALL_ANNOTATIONS = false;

  public static JavaRefactoringSettings getInstance() {
    return ApplicationManager.getApplication().getService(JavaRefactoringSettings.class);
  }

  public boolean isToRenameInheritors() {
    return RENAME_INHERITORS;
  }

  public boolean isToRenameVariables() {
    return RENAME_VARIABLES;
  }

  public boolean isToRenameAccessors() {
    return RENAME_ACCESSORS;
  }

  public void setRenameAccessors(boolean renameAccessors) {
    RENAME_ACCESSORS = renameAccessors;
  }

  public void setRenameInheritors(final boolean RENAME_INHERITORS) {
    this.RENAME_INHERITORS = RENAME_INHERITORS;
  }

  public void setRenameVariables(final boolean RENAME_VARIABLES) {
    this.RENAME_VARIABLES = RENAME_VARIABLES;
  }

  public boolean isRenameParameterInHierarchy() {
    return RENAME_PARAMETER_IN_HIERARCHY;
  }

  public void setRenameParameterInHierarchy(boolean rename) {
    this.RENAME_PARAMETER_IN_HIERARCHY = rename;
  }

  @Override
  public JavaRefactoringSettings getState() {
    return this;
  }

  @Override
  public void loadState(@NotNull JavaRefactoringSettings state) {
    XmlSerializerUtil.copyBean(state, this);
  }

  public boolean isToRenameTests() {
    return RENAME_TESTS;
  }

  public void setRenameTests(boolean renameTests) {
    this.RENAME_TESTS = renameTests;
  }

  public void setRenameOverloads(boolean renameOverloads) {
    RENAME_OVERLOADS = renameOverloads;
  }

  public boolean isRenameOverloads() {
    return RENAME_OVERLOADS;
  }

  public boolean isRenameTestMethods() {
    return RENAME_TEST_METHODS;
  }

  public void setRenameTestMethods(boolean renameTestMethods) {
    RENAME_TEST_METHODS = renameTestMethods;
  }

  /**
   * Provides the bindId {@code JavaRefactoringSettings.GENERATE_ALL_ANNOTATIONS}.
   * Thus, a {@link com.intellij.modcommand.ModCommand} action can store the "Copy all annotations" checkbox of its form.
   */
  public static final class Provider implements OptionControllerProvider {
    @Override
    public @NotNull OptionController forContext(@NotNull PsiElement context) {
      JavaRefactoringSettings settings = getInstance();
      return OptionController.empty().onValue("GENERATE_ALL_ANNOTATIONS", () -> settings.GENERATE_ALL_ANNOTATIONS,
                                              (Boolean value) -> settings.GENERATE_ALL_ANNOTATIONS = value);
    }

    @Override
    public @NotNull String name() {
      return "JavaRefactoringSettings";
    }
  }
}
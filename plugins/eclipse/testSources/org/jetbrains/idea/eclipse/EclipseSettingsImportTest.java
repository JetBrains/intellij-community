package org.jetbrains.idea.eclipse;

import com.intellij.application.options.CodeStyle;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable;
import com.intellij.openapi.options.SchemeImportException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.eclipse.importer.EclipseCodeStylePropertiesImporter;
import org.jetbrains.idea.eclipse.importer.EclipseCodeStyleSchemeImporter;
import org.jetbrains.idea.eclipse.importer.colors.EclipseColorSchemeImporter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.jetbrains.idea.eclipse.importer.EclipseProjectCodeStyleData.CORE_PREFS_FILE_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class EclipseSettingsImportTest {
  private static final TestFixture<Project> projectFixture = projectFixture();
  
  private static String getTestDataPath() {
    return PluginPathManager.getPluginHomePath("eclipse") + "/testData/import/settings/";
  }

  private static @NotNull VirtualFile findTestInputFile(@NotNull String filename) {
    Path path = Path.of(getTestDataPath(), filename);
    VirtualFile found = VfsUtil.findFile(path, false);
    if (found == null) fail("File '" + path + "' not found." );
    return found;
  }

  @Test
  public void testImportCodeStyleSettingsFromXmlProfile() throws Exception {
    VirtualFile input = findTestInputFile("eclipse_exported.xml");
    CodeStyleSettings settings = CodeStyle.createTestSettings();
    
    CommonCodeStyleSettings javaSettings = settings.getCommonSettings("Java");
    CommonCodeStyleSettings.IndentOptions indentOptions = javaSettings.getIndentOptions();
    JavaCodeStyleSettings javaCustomSettings = settings.getCustomSettings(JavaCodeStyleSettings.class);
    assertNotNull(indentOptions);
    javaSettings.SPACE_AFTER_COMMA_IN_TYPE_ARGUMENTS = false;
    javaSettings.SPACE_WITHIN_ARRAY_INITIALIZER_BRACES = false;
    javaSettings.ARRAY_INITIALIZER_RBRACE_ON_NEXT_LINE = true;
    javaSettings.SPACE_WITHIN_ANNOTATION_PARENTHESES = true;
    javaSettings.BLANK_LINES_AROUND_FIELD = -1;
    javaSettings.SPACE_WITHIN_WHILE_PARENTHESES = true;
    javaSettings.ELSE_ON_NEW_LINE = true;
    javaSettings.ALIGN_GROUP_FIELD_DECLARATIONS = true;
    javaSettings.SPACE_BEFORE_FOR_PARENTHESES = false;
    javaSettings.SPACE_AROUND_ADDITIVE_OPERATORS = false;
    javaSettings.SPACE_AROUND_BITWISE_OPERATORS = false;
    javaSettings.SPACE_AROUND_EQUALITY_OPERATORS = false;
    javaSettings.SPACE_AROUND_LOGICAL_OPERATORS = false;
    javaSettings.FINALLY_ON_NEW_LINE = true;
    javaSettings.CATCH_ON_NEW_LINE = true;
    javaSettings.SPACE_BEFORE_WHILE_PARENTHESES = false;
    javaSettings.BLANK_LINES_AFTER_PACKAGE = -1;
    indentOptions.CONTINUATION_INDENT_SIZE = 0;
    javaSettings.ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
    javaSettings.BLANK_LINES_BEFORE_PACKAGE = -1;
    javaSettings.SPACE_WITHIN_FOR_PARENTHESES = true;
    javaSettings.ALIGN_MULTILINE_ASSIGNMENT = true;
    javaSettings.SPACE_BEFORE_METHOD_PARENTHESES = true;
    javaSettings.SPACE_WITHIN_CATCH_PARENTHESES = true;
    javaSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES = true;
    javaSettings.SPACE_WITHIN_CAST_PARENTHESES = true;
    javaSettings.SPACE_AROUND_UNARY_OPERATOR = true;
    javaSettings.KEEP_SIMPLE_BLOCKS_IN_ONE_LINE = false;
    EditorSettingsExternalizable editorSettings = EditorSettingsExternalizable.getInstance();
    boolean currAddLineFeed = editorSettings.isEnsureNewLineAtEOF();
    editorSettings.setEnsureNewLineAtEOF(true);
    javaSettings.SPACE_WITHIN_TRY_PARENTHESES = true;
    javaSettings.SPACE_WITHIN_EMPTY_METHOD_CALL_PARENTHESES = true;
    javaSettings.WHILE_ON_NEW_LINE = true;
    javaCustomSettings.ENABLE_JAVADOC_FORMATTING = false;
    javaSettings.SPACE_BEFORE_SEMICOLON = true;
    javaSettings.BLANK_LINES_BEFORE_METHOD_BODY = -1;
    javaSettings.SPACE_BEFORE_COLON = false;
    javaSettings.DO_NOT_INDENT_TOP_LEVEL_CLASS_MEMBERS = true;
    javaSettings.BINARY_OPERATION_SIGN_ON_NEXT_LINE = false;
    javaSettings.SPACE_WITHIN_SYNCHRONIZED_PARENTHESES = true;
    javaSettings.SPACE_BEFORE_QUEST = false;
    javaSettings.BLANK_LINES_BEFORE_IMPORTS = 0;
    javaSettings.SPACE_AFTER_COLON = false;
    javaSettings.SPACE_WITHIN_FOR_PARENTHESES = true;
    javaSettings.SPACE_BEFORE_SYNCHRONIZED_PARENTHESES = false;
    javaSettings.SPACE_BEFORE_SWITCH_PARENTHESES = false;
    javaSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES = true;
    javaSettings.CLASS_BRACE_STYLE = CommonCodeStyleSettings.NEXT_LINE;
    javaSettings.SPACE_BEFORE_ARRAY_INITIALIZER_LBRACE = false;
    javaSettings.SPACE_WITHIN_METHOD_PARENTHESES = true;
    javaSettings.SPACE_BEFORE_CATCH_PARENTHESES = false;
    javaSettings.SPACE_WITHIN_ANNOTATION_PARENTHESES = true;
    javaSettings.BLANK_LINES_AFTER_IMPORTS = -1;
    javaSettings.KEEP_FIRST_COLUMN_COMMENT = true;
    javaSettings.KEEP_CONTROL_STATEMENT_IN_ONE_LINE = true;
    javaSettings.FIELD_ANNOTATION_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.METHOD_ANNOTATION_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.PARAMETER_ANNOTATION_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.VARIABLE_ANNOTATION_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.CLASS_ANNOTATION_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ALIGN_MULTILINE_ARRAY_INITIALIZER_EXPRESSION = false;
    javaSettings.ARRAY_INITIALIZER_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
    javaSettings.ARRAY_INITIALIZER_LBRACE_ON_NEXT_LINE = false;
    javaSettings.ALIGN_MULTILINE_PARAMETERS_IN_CALLS = true;
    javaSettings.CALL_PARAMETERS_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.CALL_PARAMETERS_LPAREN_ON_NEXT_LINE = false;
    javaSettings.ALIGN_MULTILINE_EXTENDS_LIST = false;
    javaSettings.EXTENDS_KEYWORD_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.EXTENDS_LIST_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ALIGN_MULTILINE_ASSIGNMENT = false;
    javaSettings.ASSIGNMENT_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ALIGN_MULTILINE_PARAMETERS = true;
    javaSettings.METHOD_PARAMETERS_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.METHOD_PARAMETERS_LPAREN_ON_NEXT_LINE = false;
    javaSettings.ALIGN_MULTILINE_BINARY_OPERATION = false;
    javaSettings.BINARY_OPERATION_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ALIGN_MULTILINE_THROWS_LIST = false;
    javaSettings.THROWS_KEYWORD_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
    javaSettings.THROWS_LIST_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ALIGN_MULTILINE_RESOURCES = true;
    javaSettings.RESOURCE_LIST_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.RESOURCE_LIST_LPAREN_ON_NEXT_LINE = false;
    javaSettings.METHOD_CALL_CHAIN_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ALIGN_MULTILINE_CHAINED_METHODS = false;
    javaSettings.TERNARY_OPERATION_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ALIGN_MULTILINE_TERNARY_OPERATION = true;
    javaSettings.BLANK_LINES_AFTER_CLASS_HEADER = -1;
    javaSettings.BLANK_LINES_AFTER_ANONYMOUS_CLASS_HEADER = -1;
    javaSettings.BLANK_LINES_AROUND_CLASS = -1;
    javaSettings.KEEP_BLANK_LINES_IN_CODE = -1;
    javaSettings.KEEP_BLANK_LINES_BEFORE_RBRACE = -1;
    javaSettings.KEEP_BLANK_LINES_IN_DECLARATIONS = -1;
    indentOptions.USE_TAB_CHARACTER = false;
    indentOptions.SMART_TABS = false;
    indentOptions.TAB_SIZE = 3;
    settings.FORMATTER_TAGS_ENABLED = false;
    javaSettings.SPACE_BEFORE_ELSE_KEYWORD = false;
    javaSettings.SPACE_BEFORE_FINALLY_KEYWORD = false;
    javaSettings.SPACE_BEFORE_CATCH_KEYWORD = false;
    javaSettings.SPACE_BEFORE_IF_LBRACE = false;
    javaSettings.SPACE_BEFORE_FOR_LBRACE = false;
    javaSettings.SPACE_BEFORE_WHILE_LBRACE = false;
    javaSettings.SPACE_BEFORE_DO_LBRACE = false;
    javaSettings.SPACE_BEFORE_TRY_LBRACE = false;
    javaSettings.SPACE_BEFORE_CATCH_LBRACE = false;
    javaSettings.SPACE_BEFORE_FINALLY_LBRACE = false;
    javaSettings.SPACE_BEFORE_SYNCHRONIZED_LBRACE = false;
    javaSettings.SPACE_BEFORE_METHOD_LBRACE = false;
    javaSettings.SPACE_BEFORE_CLASS_LBRACE = false;
    javaSettings.SPACE_BEFORE_ANOTATION_PARAMETER_LIST = true;
    javaSettings.KEEP_LINE_BREAKS = true;
    javaSettings.ALIGN_CONSECUTIVE_ASSIGNMENTS = false;
    javaSettings.ALIGN_CONSECUTIVE_VARIABLE_DECLARATIONS = false;
    javaCustomSettings.ALIGN_MULTILINE_ANNOTATION_PARAMETERS = false;
    javaSettings.ALIGN_MULTILINE_FOR = true;
    javaCustomSettings.ALIGN_MULTILINE_RECORDS = true;
    javaCustomSettings.ALIGN_MULTILINE_TEXT_BLOCKS = true;
    javaSettings.ALIGN_THROWS_KEYWORD = true;
    javaCustomSettings.ALIGN_TYPES_IN_MULTI_CATCH = true;
    javaCustomSettings.ANNOTATION_PARAMETER_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.ASSERT_STATEMENT_COLON_ON_NEXT_LINE = false;
    javaSettings.ASSERT_STATEMENT_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
    javaSettings.BLANK_LINES_AROUND_FIELD_IN_INTERFACE = 2;
    javaCustomSettings.BLANK_LINES_AROUND_INITIALIZER = 0;
    javaSettings.BLANK_LINES_AROUND_METHOD = 2;
    javaSettings.BLANK_LINES_AROUND_METHOD_IN_INTERFACE = 2;
    javaSettings.BLANK_LINES_BEFORE_CLASS_END = 1;
    javaSettings.BRACE_STYLE = CommonCodeStyleSettings.END_OF_LINE;
    javaSettings.CALL_PARAMETERS_RPAREN_ON_NEXT_LINE = false;
    javaSettings.ENUM_CONSTANTS_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
    settings.FORMATTER_TAGS_ACCEPT_REGEXP = true;
    javaSettings.FOR_STATEMENT_LPAREN_ON_NEXT_LINE = true;
    javaSettings.FOR_STATEMENT_RPAREN_ON_NEXT_LINE = true;
    javaSettings.FOR_STATEMENT_WRAP = CommonCodeStyleSettings.WRAP_ALWAYS;
    javaSettings.INDENT_CASE_FROM_SWITCH = true;
    indentOptions.INDENT_SIZE = 2;
    javaCustomSettings.JD_ADD_BLANK_AFTER_DESCRIPTION = false;
    javaCustomSettings.JD_ADD_BLANK_AFTER_PARM_COMMENTS = true;
    javaCustomSettings.JD_ADD_BLANK_AFTER_RETURN = true;
    javaCustomSettings.JD_ALIGN_EXCEPTION_COMMENTS = true;
    javaCustomSettings.JD_ALIGN_PARAM_COMMENTS = true;
    javaCustomSettings.JD_DO_NOT_WRAP_ONE_LINE_COMMENTS = false;
    javaCustomSettings.JD_INDENT_ON_CONTINUATION = false;
    javaCustomSettings.JD_KEEP_EMPTY_LINES = false;
    javaCustomSettings.JD_LEADING_ASTERISKS_ARE_ENABLED = false;
    javaCustomSettings.JD_PARAM_DESCRIPTION_ON_NEW_LINE = false;
    javaCustomSettings.JD_P_AT_EMPTY_LINES = true;
    javaSettings.KEEP_BLANK_LINES_BETWEEN_PACKAGE_DECLARATION_AND_HEADER = 1;
    indentOptions.KEEP_INDENTS_ON_EMPTY_LINES = true;
    javaSettings.KEEP_SIMPLE_CLASSES_IN_ONE_LINE = true;
    javaSettings.KEEP_SIMPLE_LAMBDAS_IN_ONE_LINE = true;
    javaSettings.KEEP_SIMPLE_METHODS_IN_ONE_LINE = true;
    indentOptions.LABEL_INDENT_ABSOLUTE = true;
    indentOptions.LABEL_INDENT_SIZE = 4;
    javaSettings.LAMBDA_BRACE_STYLE = CommonCodeStyleSettings.NEXT_LINE;
    javaSettings.METHOD_BRACE_STYLE = CommonCodeStyleSettings.END_OF_LINE;
    javaSettings.METHOD_PARAMETERS_RPAREN_ON_NEXT_LINE = true;
    javaSettings.MODIFIER_LIST_WRAP = true;
    javaCustomSettings.MULTI_CATCH_TYPES_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaCustomSettings.NEW_LINE_AFTER_LPAREN_IN_ANNOTATION = false;
    javaCustomSettings.NEW_LINE_AFTER_LPAREN_IN_RECORD_HEADER = false;
    javaSettings.PLACE_ASSIGNMENT_SIGN_ON_NEXT_LINE = true;
    javaCustomSettings.RECORD_COMPONENTS_WRAP = CommonCodeStyleSettings.DO_NOT_WRAP;
    javaSettings.RESOURCE_LIST_RPAREN_ON_NEXT_LINE = false;
    javaCustomSettings.RPAREN_ON_NEW_LINE_IN_ANNOTATION = false;
    javaCustomSettings.RPAREN_ON_NEW_LINE_IN_RECORD_HEADER = false;
    javaCustomSettings.SPACES_WITHIN_ANGLE_BRACKETS = true;
    javaCustomSettings.SPACE_AFTER_CLOSING_ANGLE_BRACKET_IN_TYPE_ARGUMENT = false;
    javaSettings.SPACE_AFTER_COMMA = false;
    javaSettings.SPACE_AFTER_QUEST = false;
    javaSettings.SPACE_AFTER_SEMICOLON = false;
    javaSettings.SPACE_AFTER_TYPE_CAST = false;
    javaSettings.SPACE_AROUND_ASSIGNMENT_OPERATORS = false;
    javaSettings.SPACE_AROUND_LAMBDA_ARROW = false;
    javaSettings.SPACE_AROUND_MULTIPLICATIVE_OPERATORS = true;
    javaSettings.SPACE_AROUND_RELATIONAL_OPERATORS = false;
    javaSettings.SPACE_AROUND_SHIFT_OPERATORS = false;
    javaCustomSettings.SPACE_AROUND_TYPE_BOUNDS_IN_TYPE_PARAMETERS = false;
    javaCustomSettings.SPACE_BEFORE_COLON_IN_FOREACH = false;
    javaSettings.SPACE_BEFORE_COMMA = true;
    javaSettings.SPACE_BEFORE_ELSE_LBRACE = false;
    javaSettings.SPACE_BEFORE_IF_PARENTHESES = false;
    javaCustomSettings.SPACE_BEFORE_OPENING_ANGLE_BRACKET_IN_TYPE_PARAMETER = true;
    javaSettings.SPACE_BEFORE_SWITCH_LBRACE = false;
    javaSettings.SPACE_BEFORE_TRY_PARENTHESES = false;
    javaSettings.SPACE_BEFORE_TYPE_PARAMETER_LIST = true;
    javaSettings.SPACE_BEFORE_WHILE_KEYWORD = false;
    javaSettings.SPACE_WITHIN_BRACKETS = true;
    javaSettings.SPACE_WITHIN_EMPTY_ARRAY_INITIALIZER_BRACES = true;
    javaSettings.SPACE_WITHIN_EMPTY_METHOD_PARENTHESES = true;
    javaSettings.SPACE_WITHIN_IF_PARENTHESES = true;
    javaSettings.SPACE_WITHIN_PARENTHESES = true;
    javaCustomSettings.SPACE_WITHIN_RECORD_HEADER = false;
    javaSettings.SPACE_WITHIN_SWITCH_PARENTHESES = true;
    javaSettings.SPECIAL_ELSE_IF_TREATMENT = false;
    javaSettings.TERNARY_OPERATION_SIGNS_ON_NEXT_LINE = false;
    indentOptions.USE_RELATIVE_INDENTS = true;
    javaSettings.WRAP_COMMENTS = false;
    javaSettings.WRAP_FIRST_METHOD_IN_CALL_CHAIN = false;
    javaSettings.RIGHT_MARGIN = 120;

    try {
      EclipseCodeStyleSchemeImporter.importCodeStyleSettings(input, null, settings);

      assertTrue(javaSettings.SPACE_AFTER_COMMA_IN_TYPE_ARGUMENTS);
      assertTrue(javaSettings.SPACE_WITHIN_ARRAY_INITIALIZER_BRACES);
      assertFalse(javaSettings.ARRAY_INITIALIZER_RBRACE_ON_NEXT_LINE);
      assertFalse(javaSettings.SPACE_WITHIN_ANNOTATION_PARENTHESES);
      assertEquals(0, javaSettings.BLANK_LINES_AROUND_FIELD);
      assertFalse(javaSettings.SPACE_WITHIN_WHILE_PARENTHESES);
      assertFalse(javaSettings.ELSE_ON_NEW_LINE);
      assertFalse(javaSettings.ALIGN_GROUP_FIELD_DECLARATIONS);
      assertTrue(javaSettings.SPACE_BEFORE_FOR_PARENTHESES);
      assertTrue(javaSettings.SPACE_AROUND_ADDITIVE_OPERATORS);
      assertTrue(javaSettings.SPACE_AROUND_BITWISE_OPERATORS);
      assertTrue(javaSettings.SPACE_AROUND_EQUALITY_OPERATORS);
      assertTrue(javaSettings.SPACE_AROUND_LOGICAL_OPERATORS);
      assertFalse(javaSettings.FINALLY_ON_NEW_LINE);
      assertFalse(javaSettings.CATCH_ON_NEW_LINE);
      assertTrue(javaSettings.SPACE_BEFORE_WHILE_PARENTHESES);
      assertEquals(1, javaSettings.BLANK_LINES_AFTER_PACKAGE);
      assertEquals(8, indentOptions.CONTINUATION_INDENT_SIZE);
      assertFalse(javaSettings.ALIGN_MULTILINE_PARAMETERS_IN_CALLS);
      assertEquals(0, javaSettings.BLANK_LINES_BEFORE_PACKAGE);
      assertFalse(javaSettings.SPACE_WITHIN_FOR_PARENTHESES);
      assertFalse(javaSettings.SPACE_BEFORE_METHOD_PARENTHESES);
      assertFalse(javaSettings.SPACE_WITHIN_CATCH_PARENTHESES);
      assertFalse(javaSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES);
      assertFalse(javaSettings.SPACE_WITHIN_CAST_PARENTHESES);
      assertFalse(javaSettings.SPACE_AROUND_UNARY_OPERATOR);
      assertTrue(javaSettings.KEEP_SIMPLE_BLOCKS_IN_ONE_LINE);
      assertFalse(editorSettings.isEnsureNewLineAtEOF());
      assertFalse(javaSettings.SPACE_WITHIN_TRY_PARENTHESES);
      assertFalse(javaSettings.SPACE_WITHIN_EMPTY_METHOD_CALL_PARENTHESES);
      assertFalse(javaSettings.WHILE_ON_NEW_LINE);
      assertTrue(javaCustomSettings.ENABLE_JAVADOC_FORMATTING);
      assertFalse(javaSettings.SPACE_BEFORE_SEMICOLON);
      assertEquals(0, javaSettings.BLANK_LINES_BEFORE_METHOD_BODY);
      assertTrue(javaSettings.SPACE_BEFORE_COLON);
      assertFalse(javaSettings.DO_NOT_INDENT_TOP_LEVEL_CLASS_MEMBERS);
      assertTrue(javaSettings.BINARY_OPERATION_SIGN_ON_NEXT_LINE);
      assertFalse(javaSettings.SPACE_WITHIN_SYNCHRONIZED_PARENTHESES);
      assertTrue(javaSettings.SPACE_BEFORE_QUEST);
      assertEquals(1, javaSettings.BLANK_LINES_BEFORE_IMPORTS);
      assertTrue(javaSettings.SPACE_AFTER_COLON);
      assertFalse(javaSettings.SPACE_WITHIN_FOR_PARENTHESES);
      assertTrue(javaSettings.SPACE_BEFORE_SYNCHRONIZED_PARENTHESES);
      assertTrue(javaSettings.SPACE_BEFORE_SWITCH_PARENTHESES);
      assertFalse(javaSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES);
      assertEquals(CommonCodeStyleSettings.END_OF_LINE, javaSettings.CLASS_BRACE_STYLE);
      assertTrue(javaSettings.SPACE_BEFORE_ARRAY_INITIALIZER_LBRACE);
      assertFalse(javaSettings.SPACE_WITHIN_METHOD_PARENTHESES);
      assertTrue(javaSettings.SPACE_BEFORE_CATCH_PARENTHESES);
      assertFalse(javaSettings.SPACE_WITHIN_ANNOTATION_PARENTHESES);
      assertEquals(1, javaSettings.BLANK_LINES_AFTER_IMPORTS);
      assertFalse(javaSettings.KEEP_FIRST_COLUMN_COMMENT);
      assertFalse(javaSettings.KEEP_CONTROL_STATEMENT_IN_ONE_LINE);
      assertTrue(indentOptions.USE_TAB_CHARACTER);
      assertEquals(4, indentOptions.TAB_SIZE);
      assertTrue(indentOptions.SMART_TABS);
      assertTrue(settings.FORMATTER_TAGS_ENABLED);
      assertEquals("@off_tag", settings.FORMATTER_OFF_TAG);
      assertEquals("@on_tag", settings.FORMATTER_ON_TAG);
      assertEquals(CommonCodeStyleSettings.WRAP_ALWAYS, javaSettings.FIELD_ANNOTATION_WRAP);
      assertEquals(CommonCodeStyleSettings.WRAP_ALWAYS, javaSettings.METHOD_ANNOTATION_WRAP);
      assertEquals(CommonCodeStyleSettings.WRAP_ALWAYS, javaSettings.VARIABLE_ANNOTATION_WRAP);
      assertEquals(CommonCodeStyleSettings.DO_NOT_WRAP, javaSettings.PARAMETER_ANNOTATION_WRAP);
      assertEquals(CommonCodeStyleSettings.WRAP_ALWAYS, javaSettings.CLASS_ANNOTATION_WRAP);
      assertTrue(javaSettings.ALIGN_MULTILINE_ARRAY_INITIALIZER_EXPRESSION);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.ARRAY_INITIALIZER_WRAP);
      assertTrue(javaSettings.ARRAY_INITIALIZER_LBRACE_ON_NEXT_LINE);
      assertFalse(javaSettings.ALIGN_MULTILINE_PARAMETERS_IN_CALLS);
      assertEquals(CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM | CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.CALL_PARAMETERS_WRAP);
      assertTrue(javaSettings.CALL_PARAMETERS_LPAREN_ON_NEXT_LINE);
      assertTrue(javaSettings.ALIGN_MULTILINE_EXTENDS_LIST);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.EXTENDS_KEYWORD_WRAP);
      assertEquals(CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM | CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.EXTENDS_LIST_WRAP);
      assertTrue(javaSettings.ALIGN_MULTILINE_ASSIGNMENT);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.ASSIGNMENT_WRAP);
      assertFalse(javaSettings.ALIGN_MULTILINE_PARAMETERS);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.METHOD_PARAMETERS_WRAP);
      assertTrue(javaSettings.METHOD_PARAMETERS_LPAREN_ON_NEXT_LINE);
      assertTrue(javaSettings.ALIGN_MULTILINE_BINARY_OPERATION);
      assertEquals(CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM | CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.BINARY_OPERATION_WRAP);
      assertTrue(javaSettings.ALIGN_MULTILINE_THROWS_LIST);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.THROWS_KEYWORD_WRAP);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.THROWS_LIST_WRAP);
      assertFalse(javaSettings.ALIGN_MULTILINE_RESOURCES);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.RESOURCE_LIST_WRAP);
      assertTrue(javaSettings.RESOURCE_LIST_LPAREN_ON_NEXT_LINE);
      assertEquals(CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM | CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.METHOD_CALL_CHAIN_WRAP);
      assertTrue(javaSettings.ALIGN_MULTILINE_CHAINED_METHODS);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaSettings.TERNARY_OPERATION_WRAP);
      assertFalse(javaSettings.ALIGN_MULTILINE_TERNARY_OPERATION);
      assertEquals(2, javaSettings.BLANK_LINES_AFTER_CLASS_HEADER);
      assertEquals(2, javaSettings.BLANK_LINES_AFTER_ANONYMOUS_CLASS_HEADER);
      assertEquals(3, javaSettings.BLANK_LINES_AROUND_CLASS);
      assertEquals(5, javaSettings.KEEP_BLANK_LINES_IN_CODE);
      assertEquals(5, javaSettings.KEEP_BLANK_LINES_IN_DECLARATIONS);
      assertEquals(5, javaSettings.KEEP_BLANK_LINES_BEFORE_RBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_ELSE_KEYWORD);
      assertTrue(javaSettings.SPACE_BEFORE_FINALLY_KEYWORD);
      assertTrue(javaSettings.SPACE_BEFORE_CATCH_KEYWORD);
      assertTrue(javaSettings.SPACE_BEFORE_IF_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_FOR_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_WHILE_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_DO_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_TRY_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_CATCH_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_FINALLY_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_SYNCHRONIZED_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_METHOD_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_CLASS_LBRACE);
      assertFalse(javaSettings.SPACE_BEFORE_ANOTATION_PARAMETER_LIST);
      assertFalse(javaSettings.KEEP_LINE_BREAKS);
      assertTrue(javaSettings.ALIGN_CONSECUTIVE_ASSIGNMENTS);
      assertTrue(javaSettings.ALIGN_CONSECUTIVE_VARIABLE_DECLARATIONS);
      assertTrue(javaCustomSettings.ALIGN_MULTILINE_ANNOTATION_PARAMETERS);
      assertFalse(javaSettings.ALIGN_MULTILINE_FOR);
      assertFalse(javaCustomSettings.ALIGN_MULTILINE_RECORDS);
      assertFalse(javaCustomSettings.ALIGN_MULTILINE_TEXT_BLOCKS);
      assertFalse(javaSettings.ALIGN_THROWS_KEYWORD);
      assertFalse(javaCustomSettings.ALIGN_TYPES_IN_MULTI_CATCH);
      assertEquals(CommonCodeStyleSettings.WRAP_ON_EVERY_ITEM | CommonCodeStyleSettings.WRAP_AS_NEEDED, javaCustomSettings.ANNOTATION_PARAMETER_WRAP);
      assertTrue(javaSettings.ASSERT_STATEMENT_COLON_ON_NEXT_LINE);
      assertEquals(CommonCodeStyleSettings.DO_NOT_WRAP, javaSettings.ASSERT_STATEMENT_WRAP);
      assertEquals(0, javaSettings.BLANK_LINES_AROUND_FIELD_IN_INTERFACE);
      assertEquals(1, javaCustomSettings.BLANK_LINES_AROUND_INITIALIZER);
      assertEquals(1, javaSettings.BLANK_LINES_AROUND_METHOD);
      assertEquals(1, javaSettings.BLANK_LINES_AROUND_METHOD_IN_INTERFACE);
      assertEquals(0, javaSettings.BLANK_LINES_BEFORE_CLASS_END);
      assertEquals(CommonCodeStyleSettings.NEXT_LINE ,javaSettings.BRACE_STYLE);
      assertTrue(javaSettings.CALL_PARAMETERS_RPAREN_ON_NEXT_LINE);
      assertEquals(CommonCodeStyleSettings.DO_NOT_WRAP, javaSettings.ENUM_CONSTANTS_WRAP);
      assertFalse(settings.FORMATTER_TAGS_ACCEPT_REGEXP);
      assertFalse(javaSettings.FOR_STATEMENT_LPAREN_ON_NEXT_LINE);
      assertFalse(javaSettings.FOR_STATEMENT_RPAREN_ON_NEXT_LINE);
      assertEquals(CommonCodeStyleSettings.DO_NOT_WRAP, javaSettings.FOR_STATEMENT_WRAP);
      assertFalse(javaSettings.INDENT_CASE_FROM_SWITCH);
      assertEquals(4, indentOptions.INDENT_SIZE);
      assertTrue(javaCustomSettings.JD_ADD_BLANK_AFTER_DESCRIPTION);
      assertFalse(javaCustomSettings.JD_ADD_BLANK_AFTER_PARM_COMMENTS);
      assertFalse(javaCustomSettings.JD_ADD_BLANK_AFTER_RETURN);
      assertFalse(javaCustomSettings.JD_ALIGN_EXCEPTION_COMMENTS);
      assertFalse(javaCustomSettings.JD_ALIGN_PARAM_COMMENTS);
      assertTrue(javaCustomSettings.JD_DO_NOT_WRAP_ONE_LINE_COMMENTS);
      assertTrue(javaCustomSettings.JD_INDENT_ON_CONTINUATION);
      assertTrue(javaCustomSettings.JD_KEEP_EMPTY_LINES);
      assertTrue(javaCustomSettings.JD_LEADING_ASTERISKS_ARE_ENABLED);
      assertTrue(javaCustomSettings.JD_PARAM_DESCRIPTION_ON_NEW_LINE);
      assertFalse(javaCustomSettings.JD_P_AT_EMPTY_LINES);
      assertEquals(5, javaSettings.KEEP_BLANK_LINES_BETWEEN_PACKAGE_DECLARATION_AND_HEADER);
      assertFalse(indentOptions.KEEP_INDENTS_ON_EMPTY_LINES);
      assertFalse(javaSettings.KEEP_SIMPLE_CLASSES_IN_ONE_LINE);
      assertFalse(javaSettings.KEEP_SIMPLE_LAMBDAS_IN_ONE_LINE);
      assertFalse(javaSettings.KEEP_SIMPLE_METHODS_IN_ONE_LINE);
      assertFalse(indentOptions.LABEL_INDENT_ABSOLUTE);
      assertEquals(0, indentOptions.LABEL_INDENT_SIZE);
      assertEquals(CommonCodeStyleSettings.END_OF_LINE, javaSettings.LAMBDA_BRACE_STYLE);
      assertEquals(CommonCodeStyleSettings.NEXT_LINE_SHIFTED2, javaSettings.METHOD_BRACE_STYLE);
      assertFalse(javaSettings.METHOD_PARAMETERS_RPAREN_ON_NEXT_LINE);
      assertFalse(javaSettings.MODIFIER_LIST_WRAP);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaCustomSettings.MULTI_CATCH_TYPES_WRAP);
      assertTrue(javaCustomSettings.NEW_LINE_AFTER_LPAREN_IN_ANNOTATION);
      assertTrue(javaCustomSettings.NEW_LINE_AFTER_LPAREN_IN_RECORD_HEADER);
      assertFalse(javaSettings.PLACE_ASSIGNMENT_SIGN_ON_NEXT_LINE);
      assertEquals(CommonCodeStyleSettings.WRAP_AS_NEEDED, javaCustomSettings.RECORD_COMPONENTS_WRAP);
      assertTrue(javaSettings.RESOURCE_LIST_RPAREN_ON_NEXT_LINE);
      assertTrue(javaCustomSettings.RPAREN_ON_NEW_LINE_IN_ANNOTATION);
      assertTrue(javaCustomSettings.RPAREN_ON_NEW_LINE_IN_RECORD_HEADER);
      assertFalse(javaCustomSettings.SPACES_WITHIN_ANGLE_BRACKETS);
      assertTrue(javaCustomSettings.SPACE_AFTER_CLOSING_ANGLE_BRACKET_IN_TYPE_ARGUMENT);
      assertTrue(javaSettings.SPACE_AFTER_COMMA);
      assertTrue(javaSettings.SPACE_AFTER_QUEST);
      assertTrue(javaSettings.SPACE_AFTER_SEMICOLON);
      assertTrue(javaSettings.SPACE_AFTER_TYPE_CAST);
      assertTrue(javaSettings.SPACE_AROUND_ASSIGNMENT_OPERATORS);
      assertTrue(javaSettings.SPACE_AROUND_LAMBDA_ARROW);
      assertFalse(javaSettings.SPACE_AROUND_MULTIPLICATIVE_OPERATORS);
      assertTrue(javaSettings.SPACE_AROUND_RELATIONAL_OPERATORS);
      assertTrue(javaSettings.SPACE_AROUND_SHIFT_OPERATORS);
      assertTrue(javaCustomSettings.SPACE_AROUND_TYPE_BOUNDS_IN_TYPE_PARAMETERS);
      assertTrue(javaCustomSettings.SPACE_BEFORE_COLON_IN_FOREACH);
      assertFalse(javaSettings.SPACE_BEFORE_COMMA);
      assertTrue(javaSettings.SPACE_BEFORE_ELSE_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_IF_PARENTHESES);
      assertFalse(javaCustomSettings.SPACE_BEFORE_OPENING_ANGLE_BRACKET_IN_TYPE_PARAMETER);
      assertTrue(javaSettings.SPACE_BEFORE_SWITCH_LBRACE);
      assertTrue(javaSettings.SPACE_BEFORE_TRY_PARENTHESES);
      assertFalse(javaSettings.SPACE_BEFORE_TYPE_PARAMETER_LIST);
      assertTrue(javaSettings.SPACE_BEFORE_WHILE_KEYWORD);
      assertFalse(javaSettings.SPACE_WITHIN_BRACKETS);
      assertFalse(javaSettings.SPACE_WITHIN_EMPTY_ARRAY_INITIALIZER_BRACES);
      assertFalse(javaSettings.SPACE_WITHIN_EMPTY_METHOD_PARENTHESES);
      assertFalse(javaSettings.SPACE_WITHIN_IF_PARENTHESES);
      assertFalse(javaSettings.SPACE_WITHIN_PARENTHESES);
      assertTrue(javaCustomSettings.SPACE_WITHIN_RECORD_HEADER);
      assertFalse(javaSettings.SPACE_WITHIN_SWITCH_PARENTHESES);
      assertTrue(javaSettings.SPECIAL_ELSE_IF_TREATMENT);
      assertTrue(javaSettings.TERNARY_OPERATION_SIGNS_ON_NEXT_LINE);
      assertFalse(indentOptions.USE_RELATIVE_INDENTS);
      assertTrue(javaSettings.WRAP_COMMENTS);
      assertTrue(javaSettings.WRAP_FIRST_METHOD_IN_CALL_CHAIN);
      assertEquals(80, javaSettings.RIGHT_MARGIN);
    }
    finally {
      editorSettings.setEnsureNewLineAtEOF(currAddLineFeed);
    }
  }

  @Test
  public void testImportCodeStyleProperties() throws IOException, SchemeImportException {
    VirtualFile input = findTestInputFile(CORE_PREFS_FILE_NAME);
    CodeStyleSettings settings = CodeStyle.createTestSettings();
    CommonCodeStyleSettings javaSettings = settings.getCommonSettings("Java");
    CommonCodeStyleSettings.IndentOptions indentOptions = javaSettings.getIndentOptions();
    assertNotNull(indentOptions);
    JavaCodeStyleSettings javaCustomSettings = settings.getCustomSettings(JavaCodeStyleSettings.class);
    javaSettings.BLANK_LINES_AFTER_IMPORTS = 0;
    indentOptions.CONTINUATION_INDENT_SIZE = 2;
    javaCustomSettings.ENABLE_JAVADOC_FORMATTING = false;

    try (InputStream stream = input.getInputStream()) {
      Properties eclipseProperties = new Properties();
      eclipseProperties.load(stream);
      new EclipseCodeStylePropertiesImporter().importProperties(eclipseProperties, settings);
      assertEquals(1, javaSettings.BLANK_LINES_AFTER_IMPORTS);
      assertEquals(8, indentOptions.CONTINUATION_INDENT_SIZE);
      assertTrue(javaCustomSettings.ENABLE_JAVADOC_FORMATTING);
    }
  }

  @Test
  public void testReadXmlWithMultipleProfiles() throws SchemeImportException {
    VirtualFile input = findTestInputFile("eclipseMultipleProfiles.xml");
    Map<String, String> imported =
      EclipseCodeStyleSchemeImporter.readEclipseXmlProfileOptions(input, "profile1");
    assertEquals("80", imported.get("org.eclipse.jdt.core.formatter.lineSplit"));
    assertEquals(1, imported.size());
  }

  @Test
  public void testImportCodeStyleSettingsWithTabCharMixed() throws SchemeImportException {
    VirtualFile input = findTestInputFile("tabCharMixed.xml");
    CodeStyleSettings settings = CodeStyle.createTestSettings();
    CommonCodeStyleSettings.IndentOptions indentOptions = settings.getCommonSettings(JavaLanguage.INSTANCE).getIndentOptions();
    assertNotNull(indentOptions);
    indentOptions.USE_TAB_CHARACTER = false;
    indentOptions.INDENT_SIZE = 0;
    indentOptions.TAB_SIZE = 0;
    indentOptions.CONTINUATION_INDENT_SIZE = 0;

    EclipseCodeStyleSchemeImporter.importCodeStyleSettings(input, null, settings);

    assertTrue(indentOptions.USE_TAB_CHARACTER);
    assertEquals(4, indentOptions.INDENT_SIZE);
    assertEquals(3, indentOptions.TAB_SIZE);
    assertEquals(8, indentOptions.CONTINUATION_INDENT_SIZE);
  }

  @Test
  public void testImportCodeStyleSettingsWithTabCharTab() throws SchemeImportException {
    VirtualFile input = findTestInputFile("tabCharTab.xml");
    CodeStyleSettings settings = CodeStyle.createTestSettings();
    CommonCodeStyleSettings.IndentOptions indentOptions = settings.getCommonSettings(JavaLanguage.INSTANCE).getIndentOptions();
    assertNotNull(indentOptions);
    indentOptions.USE_TAB_CHARACTER = false;
    indentOptions.INDENT_SIZE = 0;
    indentOptions.TAB_SIZE = 0;
    indentOptions.CONTINUATION_INDENT_SIZE = 0;

    EclipseCodeStyleSchemeImporter.importCodeStyleSettings(input, null, settings);

    assertTrue(indentOptions.USE_TAB_CHARACTER);
    assertEquals(3, indentOptions.INDENT_SIZE);
    assertEquals(3, indentOptions.TAB_SIZE);
    assertEquals(6, indentOptions.CONTINUATION_INDENT_SIZE);
  }

  @Test
  public void testImportCodeStyleSettingsWithTabCharSpace() throws SchemeImportException {
    VirtualFile input = findTestInputFile("tabCharSpace.xml");
    CodeStyleSettings settings = CodeStyle.createTestSettings();
    CommonCodeStyleSettings.IndentOptions indentOptions = settings.getCommonSettings(JavaLanguage.INSTANCE).getIndentOptions();
    assertNotNull(indentOptions);
    indentOptions.USE_TAB_CHARACTER = true;
    indentOptions.INDENT_SIZE = 0;
    indentOptions.TAB_SIZE = 0;
    indentOptions.CONTINUATION_INDENT_SIZE = 0;

    EclipseCodeStyleSchemeImporter.importCodeStyleSettings(input, null, settings);

    assertFalse(indentOptions.USE_TAB_CHARACTER);
    assertEquals(3, indentOptions.INDENT_SIZE);
    assertEquals(4, indentOptions.TAB_SIZE);
    assertEquals(6, indentOptions.CONTINUATION_INDENT_SIZE);
  }

  /**
   * Builds a malicious XML document with a DOCTYPE that declares an entity expanding to {@code INJECTED}.
   * Resolving such a custom entity requires the parser to process the DOCTYPE, which is the same capability an
   * XXE attack relies on. A hardened reader has {@code disallow-doctype-decl} enabled and must reject the document
   * outright (reported as a {@link SchemeImportException}) instead of expanding the entity.
   */
  private static @NotNull String maliciousXmlWithDoctypeEntity(@NotNull String rootBody) {
    return "<?xml version=\"1.0\"?>\n" +
           "<!DOCTYPE root [<!ENTITY xxe \"INJECTED\">]>\n" +
           rootBody;
  }

  @Test
  public void testXmlProfileReaderRejectsDoctype() {
    String content = maliciousXmlWithDoctypeEntity(
      "<profiles><profile kind=\"CodeFormatterProfile\" name=\"p\">" +
      "<setting id=\"org.eclipse.jdt.core.formatter.lineSplit\" value=\"&xxe;\"/>" +
      "</profile></profiles>");
    VirtualFile input = new LightVirtualFile("malicious-profile.xml", content);
    try {
      Map<String, String> imported = EclipseCodeStyleSchemeImporter.readEclipseXmlProfileOptions(input, null);
      fail("Expected a SchemeImportException because the DOCTYPE declaration must be rejected, but got: " + imported);
    }
    catch (SchemeImportException e) {
      // expected: DOCTYPE declarations are disallowed, so the entity is never expanded
    }
  }

  @Test
  public void testColorThemeReaderRejectsDoctype() {
    String content = maliciousXmlWithDoctypeEntity("<colorTheme name=\"&xxe;\"/>");
    VirtualFile input = new LightVirtualFile("malicious-theme.xml", content);
    try {
      new EclipseColorSchemeImporter().importScheme(
        projectFixture.get(), input, EditorColorsManager.getInstance().getGlobalScheme(),
        name -> { throw new AssertionError("The scheme factory must not be called for name: " + name); });
      fail("Expected a SchemeImportException because the DOCTYPE declaration must be rejected.");
    }
    catch (SchemeImportException e) {
      // expected: DOCTYPE declarations are disallowed, so the entity is never expanded
    }
  }
}

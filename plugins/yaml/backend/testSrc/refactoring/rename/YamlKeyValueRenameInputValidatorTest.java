package org.jetbrains.yaml.refactoring.rename;

import com.intellij.openapi.project.Project;
import com.intellij.refactoring.rename.RenameInputValidatorEx;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public final class YamlKeyValueRenameInputValidatorTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  private static final RenameInputValidatorEx INPUT_VALIDATOR = new YamlKeyValueRenameInputValidator();

  @Test
  public void testInvalidNames() {
    doInvalidTest("");
    doInvalidTest(" ");
    doInvalidTest(" name");
    doInvalidTest("name ");
    doInvalidTest("name\t");
    doInvalidTest("\nname");
    doInvalidTest("\tname");
    doInvalidTest("\rname");
    doInvalidTest("? name");
    doInvalidTest(": name");
    doInvalidTest("- name");
    doInvalidTest(",name");
    doInvalidTest("[name");
    doInvalidTest("]name");
    doInvalidTest("{name");
    doInvalidTest("}name");
    doInvalidTest("#name");
    doInvalidTest("&name");
    doInvalidTest("*name");
    doInvalidTest("!name");
    doInvalidTest("|name");
    doInvalidTest(">name");
    doInvalidTest("'name");
    doInvalidTest("\"name");
    doInvalidTest("%name");
    doInvalidTest("@name");
    doInvalidTest("`name");
    doInvalidTest("name:");
    doInvalidTest("na #me");
    doInvalidTest("na: me");
  }

  @Test
  public void testValidNames() {
    doValidTest("name");
    doValidTest("name with spaces");
    doValidTest("?name");
    doValidTest(":name");
    doValidTest("-name");
    doValidTest("name#");
    doValidTest("name:with:colons");
    doValidTest("name##");
    doValidTest("name###");
    doValidTest("na##me");
  }

  @Test
  public void testLongNames() {
    var longName = "1".repeat(100_000);
    doValidTest(longName);
    doValidTest("name ".repeat(20_000) + "name");
    doInvalidTest(longName + " ");
  }

  private void doInvalidTest(@NotNull final String name) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    assertNotNull(INPUT_VALIDATOR.getErrorMessage(name, myFixture.getProject()), "Expected \"" + name + "\" to be an invalid name");
  }

  private void doValidTest(@NotNull final String name) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    assertNull(INPUT_VALIDATOR.getErrorMessage(name, myFixture.getProject()), "Expected \"" + name + "\" to be a valid name");
  }
}

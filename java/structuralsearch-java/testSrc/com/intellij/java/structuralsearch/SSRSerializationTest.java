// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.structuralsearch;

import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.codeInspection.ex.InspectionToolWrapper;
import com.intellij.codeInspection.ex.InspectionToolsSupplier;
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.profile.codeInspection.BaseInspectionProfileManager;
import com.intellij.profile.codeInspection.InspectionProfileManager;
import com.intellij.structuralsearch.MatchOptions;
import com.intellij.structuralsearch.inspection.SSBasedInspection;
import com.intellij.structuralsearch.plugin.ui.Configuration;
import com.intellij.structuralsearch.plugin.ui.SearchConfiguration;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
public class SSRSerializationTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private InspectionProfileImpl myProfile;
  private SSBasedInspection myInspection;

  @BeforeEach
  void setUp() {
    Project project = projectFixture.get();
    InspectionProfileImpl.INIT_INSPECTIONS = true;
    myInspection = new SSBasedInspection();
    final SearchConfiguration configuration = new SearchConfiguration("i", "user defined");
    final MatchOptions options = configuration.getMatchOptions();
    options.setFileType(JavaFileType.INSTANCE);
    options.setSearchPattern("int i;");
    myInspection.addConfiguration(configuration);
    final InspectionToolsSupplier supplier = new InspectionToolsSupplier() {

      @Override
      public @NotNull List<InspectionToolWrapper<?, ?>> createTools() {
        return Collections.singletonList(new LocalInspectionToolWrapper(myInspection));
      }
    };
    myProfile = new InspectionProfileImpl("test", supplier, (BaseInspectionProfileManager)InspectionProfileManager.getInstance());
    myProfile.enableTool(SSBasedInspection.SHORT_NAME, project);
    myProfile.lockProfile(true);
    myProfile.initInspectionTools(project);
  }

  @AfterEach
  void tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false;
    if (myProfile != null) {
      myProfile.getProfileManager().deleteProfile(myProfile);
    }
  }

  private String buildXmlFromProfile() {
    final Element node = new Element("profile");
    myProfile.writeExternal(node);
    return JDOMUtil.writeElement(node);
  }

  @Test
  public void testSimple() {
    List<InspectionToolWrapper<?, ?>> tools = myProfile.getInspectionTools(null);
    assertEquals(2, tools.size(), "SSBasedInspection and 1 child tool should be available");
  }

  @Test
  public void testDefaultToolsNotWritten() {
    final String expected = """
      <profile version="1.0" is_locked="true">
        <option name="myName" value="test" />
        <inspection_tool class="SSBasedInspection" enabled="true" level="WARNING" enabled_by_default="true">
          <searchConfiguration name="i" text="int i;" recursive="false" caseInsensitive="false" type="JAVA" />
        </inspection_tool>
      </profile>""";
    assertEquals(expected, buildXmlFromProfile());
  }

  @Test
  public void testModifiedToolShouldBeWritten() {
    final Configuration configuration = myInspection.getConfigurations().get(0);
    myProfile.setToolEnabled(configuration.getUuid(), false);

    final String expected =
      """
        <profile version="1.0" is_locked="true">
          <option name="myName" value="test" />
          <inspection_tool class="865c0c0b-4ab0-3063-a5ca-a3387c1a8741" enabled="false" level="WARNING" enabled_by_default="false" />
          <inspection_tool class="SSBasedInspection" enabled="true" level="WARNING" enabled_by_default="true">
            <searchConfiguration name="i" text="int i;" recursive="false" caseInsensitive="false" type="JAVA" />
          </inspection_tool>
        </profile>""";
    assertEquals(expected, buildXmlFromProfile());
  }

  @Test
  public void testWriteUuidWhenNameChanged() {
    final Configuration configuration = myInspection.getConfigurations().get(0);
    configuration.setName("j");

    final String expected =
      """
        <profile version="1.0" is_locked="true">
          <option name="myName" value="test" />
          <inspection_tool class="SSBasedInspection" enabled="true" level="WARNING" enabled_by_default="true">
            <searchConfiguration name="j" uuid="865c0c0b-4ab0-3063-a5ca-a3387c1a8741" text="int i;" recursive="false" caseInsensitive="false" type="JAVA" />
          </inspection_tool>
        </profile>""";
    assertEquals(expected, buildXmlFromProfile());
  }
}

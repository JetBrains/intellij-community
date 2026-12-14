// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.compiler;

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource;
import com.intellij.gradle.testFramework.annotations.TargetVersions;
import com.intellij.gradle.testFramework.importing.GradleImportingTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;

import static com.intellij.gradle.testFramework.importing.GradleImportingFixtures.gradleImportingFixture;
import static com.intellij.gradle.testFramework.util.GradleVersionAssertionUtilKt.GRADLE_ANT_INTEGRATION_DEPRECATED;
import static org.jetbrains.plugins.gradle.compiler.GradleCompilingFixtures.gradleCompilingFixture;

/**
 * @author Vladislav.Soroka
 */
@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
public class GradleJpsResourceFilteringTest {

  private final TestFixture<GradleImportingTestFixture> importingFixture;
  private final TestFixture<GradleCompilingTestFixture> compilingFixture;
  private GradleImportingTestFixture importing;
  private GradleCompilingTestFixture compiling;

  public GradleJpsResourceFilteringTest(String gradleVersion) {
    importingFixture = gradleImportingFixture(gradleVersion);
    compilingFixture = gradleCompilingFixture(importingFixture, GradleCompilingMode.JPS);
  }

  @BeforeEach
  void initFixtures() {
    importing = importingFixture.get();
    compiling = compilingFixture.get();
  }

  @Test
  public void testHeadFilter() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", """
        1 Header
        2
        3 another text
        4
        5 another text\s
        6 another text @token@ another text
        7
        8 Footer""");
    importing.importProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          filter(HeadFilter, lines:3, skip:2)
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main");

    compiling.assertCopied("out/production/resources/dir/file.txt", """
      3 another text
      4
      5 another text\s
      """);
  }

  @Test
  public void testHeadFilter_MergedProject() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", """
        1 Header
        2
        3 another text
        4
        5 another text\s
        6 another text @token@ another text
        7
        8 Footer""");
    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          filter(HeadFilter, lines:3, skip:2)
        }"""
    );

    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("out/production/resources/dir/file.txt", """
      3 another text
      4
      5 another text\s
      """);
  }

  @Test
  public void testReplaceTokensFilter() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", """
        1 Header
        2
        3 #token1#another text
        4
        5 another text\s
        6 another text #token2# another text
        7
        8 Footer""");
    importing.importProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          filter(ReplaceTokens, tokens:[token1:'<11111>', token2:'<2222>'], beginToken: '#', endToken: '#')
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main");

    compiling.assertCopied("out/production/resources/dir/file.txt", """
      1 Header
      2
      3 <11111>another text
      4
      5 another text\s
      6 another text <2222> another text
      7
      8 Footer""");
  }

  @Test
  public void testReplaceTokensFilter_MergedProject() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", """
        1 Header
        2
        3 #token1#another text
        4
        5 another text\s
        6 another text #token2# another text
        7
        8 Footer""");
    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          filter(ReplaceTokens, tokens:[token1:'<11111>', token2:'<2222>'], beginToken: '#', endToken: '#')
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("out/production/resources/dir/file.txt", """
      1 Header
      2
      3 <11111>another text
      4
      5 another text\s
      6 another text <2222> another text
      7
      8 Footer""");
  }

  @Test
  public void testRenameFilter() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.txt");
    importing.importProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          rename 'file.txt', 'file001.txt'
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main");

    compiling.assertCopied("out/production/resources/dir/file001.txt");
  }

  @Test
  public void testRenameFilter_MergedProject() throws Exception {
    importing.createProjectSubFile("src/main/resources/dir/file.txt");
    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          rename 'file.txt', 'file001.txt'
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("out/production/resources/dir/file001.txt");
  }

  @Test
  @TargetVersions(GRADLE_ANT_INTEGRATION_DEPRECATED)
  public void testExpandPropertiesFilter() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", "some text ${myProp} another text");
    importing.importProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        ant.project.setProperty('myProp', 'myPropValue')
        processResources {
          filter (ExpandProperties, project: ant.project)
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main");

    compiling.assertCopied("out/production/resources/dir/file.txt", "some text myPropValue another text");
  }

  @Test
  @TargetVersions(GRADLE_ANT_INTEGRATION_DEPRECATED)
  public void testExpandPropertiesFilter_MergedProject() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", "some text ${myProp} another text");
    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        ant.project.setProperty('myProp', 'myPropValue')
        processResources {
          filter (ExpandProperties, project: ant.project)
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("out/production/resources/dir/file.txt", "some text myPropValue another text");
  }

  @Test
  public void testEscapeUnicodeFilter() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", "some text テキスト");
    importing.importProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          filter (EscapeUnicode)
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main");

    compiling.assertCopied("out/production/resources/dir/file.txt", "some text \\u30c6\\u30ad\\u30b9\\u30c8");
  }

  @Test
  public void testFiltersChain() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", """
        1 Header
        2
        3 another text@token1@
        4
        5 another text\s
        6 another text @token2@ another text
        7
        8 Footer""");
    importing.importProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          filter(HeadFilter, lines:4, skip:2)
          filter(ReplaceTokens, tokens:[token1:'<11111>', token2:'<2222>'])
          rename 'file.txt', 'file001.txt'
        }"""
    );
    importing.assertModules("project", "project.main", "project.test");
    importing.compileModules("project.main");

    compiling.assertCopied("out/production/resources/dir/file001.txt", """
      3 another text<11111>
      4
      5 another text\s
      6 another text <2222> another text""");
  }

  @Test
  public void testFiltersChain_MergedProject() throws Exception {
    importing.createProjectSubFile(
      "src/main/resources/dir/file.txt", """
        1 Header
        2
        3 another text@token1@
        4
        5 another text\s
        6 another text @token2@ another text
        7
        8 Footer""");
    importing.importProjectUsingSingeModulePerGradleProject(
      """
        apply plugin: 'java'

        import org.apache.tools.ant.filters.*
        processResources {
          filter(HeadFilter, lines:4, skip:2)
          filter(ReplaceTokens, tokens:[token1:'<11111>', token2:'<2222>'])
          rename 'file.txt', 'file001.txt'
        }"""
    );
    importing.assertModules("project");
    importing.compileModules("project");

    compiling.assertCopied("out/production/resources/dir/file001.txt", """
      3 another text<11111>
      4
      5 another text\s
      6 another text <2222> another text""");
  }
}
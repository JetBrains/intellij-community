/*
 * Copyright 2000-2016 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package hg4idea.test.config;

import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import hg4idea.test.HgPlatformTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.zmlx.hg4idea.util.HgUtil;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;

import static com.intellij.openapi.vcs.Executor.cd;
import static hg4idea.test.HgPlatformTestContext.appendToHgrc;
import static hg4idea.test.HgPlatformTestContext.hgPlatformContextFixture;
import static hg4idea.test.HgPlatformTestContext.updateRepoConfig;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class HgConfigTest {
  private final TestFixture<HgPlatformTestContext> hgFixture = hgPlatformContextFixture();

  @BeforeEach
  void setUp() throws Exception {
    HgPlatformTestContext context = hgFixture.get();
    context.prepareSecondRepository();
  }

  @Test
  public void testDefaultPathInClonedRepo() {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getChildRepo());
    updateRepoConfig(context.getProject(), context.getChildRepo());
    final String defaultPath = HgUtil.getRepositoryDefaultPath(context.getProject(), context.getChildRepo());
    assertNotNull(defaultPath);
    assertEquals(context.getRepository().getPath(),
                 FileUtil.toSystemIndependentName(defaultPath));
  }

  @Test
  public void testPushPathInClonedRepo() throws IOException {
    checkDefaultPushPath();
  }

  @Test
  public void testPushPathInClonedRepoWithDebugOption() throws IOException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getChildRepo());
    appendToHgrc(context.getChildRepo(), """

      [ui]
      debug=True""");
    checkDefaultPushPath();
  }

  private void checkDefaultPushPath() throws IOException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getChildRepo());
    String pushPath = "somePath";
    appendToHgrc(context.getChildRepo(), "\n[paths]\n" +
                              "default-push = " + pushPath);
    appendToHgrc(context.getChildRepo(), "\n[paths]\n" +
                              "default:pushurl = " + pushPath);
    updateRepoConfig(context.getProject(), context.getChildRepo());
    final String defaultPushPath = HgUtil.getRepositoryDefaultPushPath(context.getProject(), context.getChildRepo());
    assertNotNull(defaultPushPath);
    String absolutePath = FileUtil.toSystemIndependentName(context.getChildRepo().getPath() + "/" + pushPath);
    // after default-push config deprecation around version 3.7 ,hg reports the same value that is contained in hgrc file
    assertTrue(absolutePath.contains(FileUtil.toSystemIndependentName(defaultPushPath)));
  }

  @Test
  public void testPushPathWithoutAppropriateConfig() {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getChildRepo());
    final String defaultPushPath = HgUtil.getRepositoryDefaultPushPath(context.getProject(), context.getChildRepo());
    assertNotNull(defaultPushPath);
    assertEquals(context.getRepository().getPath(),
                 FileUtil.toSystemIndependentName(defaultPushPath));
  }

  @Test
  public void testMultiPathConfig() throws IOException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getChildRepo());
    final String path1 = "https://bitbucket.org/nadushnik/hgtestrepo";
    final String path2 = "https://bitbucket.org/nadushnik/javarepo";
    final String path3 = "https://bitbucket.org/nadushnik/hgTestRepo2";
    appendToHgrc(context.getChildRepo(), "\n[paths]" +
                              "\npath1=" + path1 +
                              "\npath2=" + path2 +
                              "\npath3=" + path3);
    updateRepoConfig(context.getProject(), context.getChildRepo());
    final Collection<String> paths = HgUtil.getRepositoryPaths(context.getProject(), context.getChildRepo());
    final Collection<String> expectedPaths = Arrays.asList(FileUtil.toSystemDependentName(context.getRepository().getPath()), path1, path2, path3);
    VcsTestUtil.assertEqualCollections(paths, expectedPaths);
  }

  @Test
  public void testLargeExtensionInClonedRepo() throws IOException {
    HgPlatformTestContext context = hgFixture.get();
    cd(context.getChildRepo());
    appendToHgrc(context.getChildRepo(), """

      [extensions]
      largefiles =""");
    updateRepoConfig(context.getProject(), context.getChildRepo());
    assertNotNull(HgUtil.getConfig(context.getProject(), context.getChildRepo(), "extensions", "largefiles"));
  }
}

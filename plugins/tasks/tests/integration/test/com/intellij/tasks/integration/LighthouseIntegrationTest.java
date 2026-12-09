// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.tasks.integration;

import com.intellij.configurationStore.XmlSerializer;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.tasks.impl.TaskManagerImpl;
import com.intellij.tasks.lighthouse.LighthouseRepository;
import com.intellij.tasks.lighthouse.LighthouseRepositoryType;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jdom.Element;
import org.junit.jupiter.api.Test;

import static com.intellij.tasks.TaskManagerFixture.taskManagerFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;

@TestApplication
public class LighthouseIntegrationTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private final TestFixture<TaskManagerImpl> taskManagerFixture = taskManagerFixture(projectFixture);

  // IDEA-206557
  @Test
  public void testApiTokenNotStoredInSettings() {
    final LighthouseRepository repository = new LighthouseRepository(new LighthouseRepositoryType());
    // We need to save something different from the defaults apart from transient password/token,
    // otherwise XmlSerializer.serialize(...) returns null.
    repository.setUrl("https://test.lighthouseapp.com");
    final String apiToken = "secret";
    repository.setPassword(apiToken);
    final Element serialized = XmlSerializer.serialize(repository);
    final String settingsContent = JDOMUtil.write(serialized);
    assertFalse(settingsContent.contains(apiToken));
  }
}

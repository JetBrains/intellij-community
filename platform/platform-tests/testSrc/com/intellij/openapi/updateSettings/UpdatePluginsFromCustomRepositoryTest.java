// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.updateSettings;

import com.intellij.ide.plugins.IdeaPluginDescriptorImpl;
import com.intellij.ide.plugins.InstalledPluginsState;
import com.intellij.ide.plugins.PluginDescriptorLoadUtilsKt;
import com.intellij.ide.plugins.PluginNode;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.updateSettings.impl.PluginDownloader;
import com.intellij.openapi.updateSettings.impl.PluginUpdateCandidateDecision;
import com.intellij.openapi.updateSettings.impl.UpdateChecker;
import com.intellij.openapi.util.BuildNumber;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.intellij.openapi.updateSettings.impl.PluginUpdateCandidateDecision.AcceptUpdateToHigherVersion;
import static com.intellij.openapi.updateSettings.impl.PluginUpdateCandidateDecision.AcceptUpdateToLowerVersionForBrokenOrIncompatiblePlugin;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class UpdatePluginsFromCustomRepositoryTest {
  @Test
  public void testRestartedUpdateKeepsPendingDescriptor() throws Exception {
    Path descriptorPath = Path.of(
      PlatformTestUtil.getPlatformTestDataPath(),
      "updates/customRepositories/onlyCompatiblePluginsAreChecked/plugin1.xml"
    );
    IdeaPluginDescriptorImpl descriptor = PluginDescriptorLoadUtilsKt.readDescriptorFromBytesForTest(
      descriptorPath, false, Files.readAllBytes(descriptorPath), PluginId.getId("UpdatePluginsFromCustomRepositoryTest")
    );
    InstalledPluginsState state = new InstalledPluginsState();

    state.onPluginInstall(descriptor, true, true);

    assertSame(descriptor, state.getUpdatedPluginDescriptors().iterator().next());
  }

  @Test
  public void testLaterRestartedUpdateReplacesPendingDescriptor() {
    PluginId id = PluginId.getId("pending.update");
    PluginNode first = new PluginNode(id);
    first.setVersion("2.0");
    PluginNode second = new PluginNode(id);
    second.setVersion("3.0");
    Path firstArchive = Path.of("first.zip");
    Path secondArchive = Path.of("second.zip");
    InstalledPluginsState state = new InstalledPluginsState();

    state.onPluginInstall(first, true, true, firstArchive);
    state.onPluginInstall(second, true, true, secondArchive);

    assertSame(second, state.getUpdatedPluginDescriptors().iterator().next());
    assertSame(secondArchive, state.getUpdatedPluginArchive(id));
  }

  @Test
  public void testOnlyCompatiblePluginsAreChecked() throws Exception {
    Map<PluginId, PluginDownloader> toUpdate = new LinkedHashMap<>();
    Map<PluginId, PluginDownloader> toDowngrade = new LinkedHashMap<>();
    Path base = Path.of(PlatformTestUtil.getPlatformTestDataPath(), "updates/customRepositories", "onlyCompatiblePluginsAreChecked");
    BuildNumber buildNumber = BuildNumber.fromString("IU-142.100");
    for (String name : new String[]{"plugin1.xml", "plugin2.xml"}) {
      IdeaPluginDescriptorImpl descriptor = PluginDescriptorLoadUtilsKt
        .readDescriptorFromBytesForTest(base.resolve(name), false, Files.readAllBytes(base.resolve(name)),
                                        PluginId.getId("UpdatePluginsFromCustomRepositoryTest"));
      PluginDownloader downloader = PluginDownloader.createDownloader(descriptor, null, buildNumber);
      PluginUpdateCandidateDecision check = UpdateChecker.determineUpdateWithDownloaderDecision(downloader, new InstalledPluginsState());
      if (check == AcceptUpdateToHigherVersion) {
        toUpdate.put(descriptor.getPluginId(), downloader);
      }
      else if (check == AcceptUpdateToLowerVersionForBrokenOrIncompatiblePlugin) {
        toDowngrade.put(descriptor.getPluginId(), downloader);
      }
    }
    assertEquals(1, toUpdate.size(), "Found: " + toUpdate.size());

    PluginDownloader downloader = toUpdate.values().iterator().next();
    assertNotNull(downloader);
    assertEquals("0.1", downloader.getPluginVersion());

    assertTrue(toDowngrade.isEmpty());
  }
}

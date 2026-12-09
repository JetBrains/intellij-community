// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.framework.ui;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.text.VersionComparatorUtil;
import org.jetbrains.kotlin.idea.framework.ui.ConfigureDialogWithModulesAndVersion;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Collection;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class LoadVersionsFromMavenTest {
    private static final TestFixture<Project> projectFixture =
        FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), true);

    @Test
    public void testDownload() {
        Collection<String> versions = null;
        IOException loadError = null;
        try {
            versions = ConfigureDialogWithModulesAndVersion.loadVersions(projectFixture.get(), "2.0.0");
        } catch (IOException e) {
            loadError = e;
        }
        IOException error = loadError;
        assumeTrue(error == null, () -> "Resource 'Kotlin artifact repository' is not available: " + error);

        assertFalse(versions.isEmpty());

        for (String version : versions) {
            assertTrue(VersionComparatorUtil.compare(version, "1.0.0") >= 0);
            assertFalse(version.contains("-"));
            assertFalse(version.toLowerCase(Locale.ROOT).contains("beta"));
            assertFalse(version.toLowerCase(Locale.ROOT).contains("rc"));
        }
    }
}

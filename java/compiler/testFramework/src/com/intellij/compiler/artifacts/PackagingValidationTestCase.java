// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler.artifacts;

import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactType;
import com.intellij.packaging.elements.CompositePackagingElement;

/**
 * @deprecated Use {@link ArtifactsTestFixture} in a JUnit 6 test: {@code artifactsTestFixture(projectFixture, true)}.
 */
@Deprecated
public abstract class PackagingValidationTestCase extends PackagingElementsTestCase {
  @Override
  protected void setUp() throws Exception {
    mySetupModule = true;
    super.setUp();
  }

  protected MockArtifactProblemsHolder validate(CompositePackagingElement<?> root, final ArtifactType artifactType) {
    final MockArtifactProblemsHolder validationManager = new MockArtifactProblemsHolder();
    final Artifact artifact = addArtifact("artifact", artifactType, root);
    artifactType.checkRootElement(root, artifact, validationManager);
    return validationManager;
  }


  protected class MockArtifactProblemsHolder extends TestArtifactProblemsHolder {
    public MockArtifactProblemsHolder() {
      super(myProject);
    }
  }
}

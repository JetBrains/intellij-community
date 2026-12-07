// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.quickFix;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.javaee.ExternalResourceManager;
import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.platform.testFramework.io.ExternalResourcesChecker;
import com.intellij.psi.PsiFile;
import com.intellij.psi.xml.XmlFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ExceptionUtil;
import com.intellij.xml.XmlAttributeDescriptor;
import com.intellij.xml.XmlBundle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class RealFetchTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    assumeFalse(UsefulTestCase.IS_UNDER_SAFE_PUSH);
  }

  @Test
  public void testFetchDtd() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      final String url = "http://java.sun.com/dtd/preferences.dtd";
      assertEquals(url, ExternalResourceManager.getInstance().getResourceLocation(url, myFixture.getProject()));
      myFixture.configureByText(XmlFileType.INSTANCE, "<!DOCTYPE images SYSTEM \"http://java.sun.com/dtd/prefer<caret>ences.dtd\">");
      invokeFetchIntention(url);
      String location = ExternalResourceManager.getInstance().getResourceLocation(url, myFixture.getProject());
      assertNotSame(url, location);
      assertTrue(location.endsWith("preferences.dtd")); // no ".xml" suffix added
      ApplicationManager.getApplication().runWriteAction(() -> ExternalResourceManager.getInstance().removeResource(url));
    });
  }

  private void invokeFetchIntention(String url) throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      IntentionAction intention = myFixture.getAvailableIntention(XmlBundle.message("xml.intention.fetch.name"));
      assertNotNull(intention);
      try {
        intention.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile());
      }
      catch (Throwable e) {
        Throwable cause = ExceptionUtil.getRootCause(e);
        if (cause.getMessage().startsWith(XmlBundle.message("xml.intention.fetch.error.fetching.title")) ||
            cause.getMessage().startsWith("Could not fetch")) {
          ExternalResourcesChecker.reportUnavailability(url, cause);
        }
        throw new RuntimeException(e);
      }
    });
  }

  @Test
  public void testRelativePath() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      final String url = "https://community.rti.com/schema/6.0.0/rti_dds_qos_profiles.xsd";
      assertEquals(url, ExternalResourceManager.getInstance().getResourceLocation(url, myFixture.getProject()));
      myFixture.configureByText(XmlFileType.INSTANCE,
                                """
                                  <dds xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:noNamespaceSchemaLocation="https://community.rti.com/schema/6.0.0/rti_dds_qos_pr<caret>ofiles.xsd">
                                      <qos_library name="MyLibrary">
                                          <qos_profile name="MyProfile" base_name="BuiltinQosLib::Baseline.6.0.0">
                                          </qos_profile>
                                      </qos_library>
                                  </dds>""");
      invokeFetchIntention(url);
      myFixture.testHighlighting();
      ApplicationManager.getApplication().runWriteAction(() -> ExternalResourceManager.getInstance().removeResource(url));
    });
  }

  @Test
  public void testNestedRelativePath() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      final String url = "https://community.rti.com/schema/6.0.0/rti_dds_profiles.xsd";
      assertEquals(url, ExternalResourceManager.getInstance().getResourceLocation(url, myFixture.getProject()));
      myFixture.configureByText(XmlFileType.INSTANCE,
                                """
                                  <?xml version="1.0" encoding="UTF-8" ?>
                                  <dds xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                                       xsi:noNamespaceSchemaLocation="https://community.rti.com/schema/6.0.0/rti_dd<caret>s_profiles.xsd">
                                
                                    <types/>
                                    <domain_library name="xxx"/>
                                    <domain_participant_library name="ffff"/>
                                  </dds>""");
      invokeFetchIntention(url);

      myFixture.testHighlighting();

      XmlFile file = (XmlFile)myFixture.getFile();
      XmlAttributeDescriptor descriptor = file.getRootTag().getSubTags()[1].getAttribute("name").getDescriptor();
      PsiFile containingFile = descriptor.getDeclaration().getContainingFile();
      assertNotNull(containingFile.getParent());
      assertEquals("definitions", containingFile.getParent().getName());

      ApplicationManager.getApplication().runWriteAction(() -> ExternalResourceManager.getInstance().removeResource(url));
    });
  }

  @Test
  public void testAbsolutePath() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      String url = "https://csrc.nist.gov/schema/xccdf/1.2/xc<caret>cdf_1.2.xsd";
      myFixture.configureByText(XmlFileType.INSTANCE,
                                """
                                  <Benchmark xmlns="http://checklists.nist.gov/xccdf/1.2"
                                             xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                                             xsi:schemaLocation="http://checklists.nist.gov/xccdf/1.2 https://csrc.nist.gov/schema/xccdf/1.2/xc<caret>cdf_1.2.xsd" id="xccdf_N_benchmark_S">
                                  </Benchmark>""");
      invokeFetchIntention(url.replace("<caret>", ""));
      myFixture.testHighlighting();
      ApplicationManager.getApplication().runWriteAction(() -> ExternalResourceManager.getInstance().removeResource(url));
    });
  }

  @Test
  public void testOverwriteFetchDtd(@TestDisposable Disposable disposable) throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      final String url = "http://java.sun.com/dtd/preferences.dtd";
      ExternalResourceManagerExBase.registerResourceTemporarily(url, myFixture.getTempDirPath() + "/images.dtd", disposable);

      myFixture.enableInspections(new XmlUnresolvedReferenceInspection());
      myFixture.configureByText(XmlFileType.INSTANCE, """
        <!DOCTYPE preferences SYSTEM "<error descr="Resource registered by this uri is not recognized (Settings | Languages & Frameworks | Schemas and DTDs)">http://java.sun.com/dtd/prefe<caret>rences.dtd</error>"><preferences>
          <root type="system"><map/></root>
        </preferences>""");
      myFixture.testHighlighting();
      invokeFetchIntention(url);
      List<HighlightInfo> infos = myFixture.doHighlighting();
      assertTrue(infos.isEmpty(), infos.toString());
      ApplicationManager.getApplication().runWriteAction(() -> ExternalResourceManager.getInstance().removeResource(url));
    });
  }
}

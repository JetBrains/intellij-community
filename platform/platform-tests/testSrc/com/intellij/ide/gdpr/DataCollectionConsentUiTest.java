// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.gdpr;

import com.intellij.ide.IdeBundle;
import com.intellij.ide.gdpr.ui.consents.AiDataCollectionExternalSettings;
import com.intellij.ide.gdpr.ui.consents.ConsentForcedState;
import com.intellij.ide.gdpr.ui.consents.ConsentUi;
import com.intellij.openapi.Disposable;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.ui.LicensingFacade;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class DataCollectionConsentUiTest {
  private static final String CONSENT_ID_USAGE_STATS = "rsch.send.usage.stat";
  private static final String CONSENT_ID_TRACE_DATA_COM_COLLECTION = "ai.trace.data.collection.and.use.com.policy";

  private static void setupLicensingFacade(char customerAgreementOnDetailedDataSharing) {
    LicensingFacade licensingFacade = new LicensingFacade();
    licensingFacade.metadata = "A".repeat(27) + customerAgreementOnDetailedDataSharing;
    licensingFacade.platformProductCode = "IU";
    LicensingFacade.setInstance(licensingFacade);
  }

  private static void setupLicensingFacade(String metadata) {
    LicensingFacade licensingFacade = new LicensingFacade();
    licensingFacade.metadata = metadata;
    licensingFacade.platformProductCode = "IU";
    LicensingFacade.setInstance(licensingFacade);
  }

  @Test
  public void testAgreementParsing() {
    setupLicensingFacade('Y');
    assertEquals(DataCollectionAgreement.YES, DataCollectionAgreement.getInstance());

    setupLicensingFacade('N');
    assertEquals(DataCollectionAgreement.NO, DataCollectionAgreement.getInstance());

    setupLicensingFacade('X');
    assertEquals(DataCollectionAgreement.NOT_SET, DataCollectionAgreement.getInstance());

    setupLicensingFacade('O');
    assertNull(DataCollectionAgreement.getInstance());

    setupLicensingFacade("the entire metadata is extremely long and no required symbol on 28th position");
    assertNull(DataCollectionAgreement.getInstance());

    setupLicensingFacade("");
    assertNull(DataCollectionAgreement.getInstance());
  }

  @Test
  public void testUsageStatisticsConsentForcedStateDependsOnAgreement() {
    Consent fus = new Consent(CONSENT_ID_USAGE_STATS, Version.fromString("1.1"), "Send anonymous usage statistics", "text", false, false, "en");
    ConsentUi ui = ConsentSettingsUi.getConsentUi(fus);

    setupLicensingFacade('X');
    assertNull(ui.getForcedState());

    setupLicensingFacade('N');
    assertNull(ui.getForcedState());

    setupLicensingFacade('Y');
    var state = ui.getForcedState();
    assertNotNull(state);
    assertInstanceOf(ConsentForcedState.AlwaysEnabled.class, state);
    assertEquals("Data collection has been enabled by your organization administrator.", state.getDescription());
  }

  @Test
  public void testTraceDataCollectionConsentForcedStateDependsOnAgreement(@TestDisposable Disposable disposable) {
    Consent trace = new Consent(CONSENT_ID_TRACE_DATA_COM_COLLECTION, Version.fromString("1.0"), "Send detailed code-related data", "text", false,
                        false, "en");
    ConsentUi ui = ConsentSettingsUi.getConsentUi(trace);

    AiDataCollectionExternalSettings mockSettings = Mockito.mock(AiDataCollectionExternalSettings.class);
    Mockito.doReturn(false).when(mockSettings).isForciblyDisabled();
    AiDataCollectionExternalSettings.overrideForTest(mockSettings, disposable);

    setupLicensingFacade('X');
    assertNull(ui.getForcedState());

    setupLicensingFacade('N');
    var state = ui.getForcedState();
    assertNotNull(state);
    assertInstanceOf(ConsentForcedState.ExternallyDisabled.class, state);
    assertEquals("Data collection has been disabled by your organization administrator.", state.getDescription());

    setupLicensingFacade('Y');
    state = ui.getForcedState();
    assertNotNull(state);
    assertInstanceOf(ConsentForcedState.AlwaysEnabled.class, state);
    assertEquals("Data collection has been enabled by your organization administrator.", state.getDescription());
  }

  @Test
  public void testTraceConsentForcedDisabledWhenAiaPluginAbsent() {
    Consent trace = new Consent(CONSENT_ID_TRACE_DATA_COM_COLLECTION, Version.fromString("1.0"), "Send detailed code-related data", "text", false,
                                false, "en");
    ConsentUi ui = ConsentSettingsUi.getConsentUi(trace);

    for (char agreementChar : new char[]{'X', 'N', 'Y'}) {
      setupLicensingFacade(agreementChar);
      var state = ui.getForcedState();
      assertNotNull(state, "TRACE consent must be force-disabled when AIA plugin is absent (agreement='" + agreementChar + "')");
      assertInstanceOf(ConsentForcedState.ExternallyDisabled.class, state);
      assertEquals(IdeBundle.message("gdpr.consent.trace.requires.ai.assistant"), state.getDescription());
    }
  }

  @Test
  public void testTraceConsentForcedDisabledWhenAiaForciblyDisabled(@TestDisposable Disposable disposable) {
    Consent trace = new Consent(CONSENT_ID_TRACE_DATA_COM_COLLECTION, Version.fromString("1.0"), "Send detailed code-related data", "text", false,
                                false, "en");
    ConsentUi ui = ConsentSettingsUi.getConsentUi(trace);

    AiDataCollectionExternalSettings mockSettings = Mockito.mock(AiDataCollectionExternalSettings.class);
    Mockito.doReturn(true).when(mockSettings).isForciblyDisabled();
    Mockito.doReturn("Disabled by organization").when(mockSettings).getForciblyDisabledDescription();
    AiDataCollectionExternalSettings.overrideForTest(mockSettings, disposable);

    setupLicensingFacade('X');
    var state = ui.getForcedState();
    assertNotNull(state);
    assertInstanceOf(ConsentForcedState.ExternallyDisabled.class, state);
    assertEquals("Disabled by organization", state.getDescription());
  }
}

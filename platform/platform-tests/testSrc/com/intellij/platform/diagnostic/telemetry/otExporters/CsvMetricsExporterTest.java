// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.diagnostic.telemetry.otExporters;

import com.intellij.platform.diagnostic.telemetry.exporters.meters.CsvMetricsExporter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;

public class CsvMetricsExporterTest {
  @Test
  public void plotterHtmlIsAccessibleFromCsvMetricsExporterClass() {
    assertNotNull(
      CsvMetricsExporter.class.getClassLoader().getResource(CsvMetricsExporter.HTML_PLOTTER_NAME),
      "Resource [" + CsvMetricsExporter.HTML_PLOTTER_NAME + "] must be accessible with CsvMetricsExporter.class.getResource()"
    );
  }
}
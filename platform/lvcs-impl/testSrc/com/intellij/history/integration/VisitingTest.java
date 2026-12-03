// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.history.integration;

import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.core.changes.ChangeVisitor;
import com.intellij.history.core.changes.CreateEntryChange;
import com.intellij.history.core.changes.RenameChange;
import com.intellij.openapi.util.Clock;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;

import static com.intellij.history.integration.IntegrationFixture.rename;
import static com.intellij.history.integration.IntegrationFixtureKt.integrationFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class VisitingTest {
  private final TestFixture<IntegrationFixture> integrationFixture = integrationFixture();

  @Test
  public void testSimpleVisit() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFile("f.txt");
    fixture.createFile("dir");
    assertVisitorLog("begin create end begin create end begin create end begin create end finished ");
  }

  @Test
  public void testVisitChangeSet() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    fixture.createFile("f.txt");
    fixture.createFile("dir");
    fixture.getVcs().endChangeSet(null);

    assertVisitorLog("begin create create end begin create end begin create end finished ");
  }

  @Test
  public void testVisitingChangesInNotFinishedChangeSet() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    fixture.createFile("f.txt");
    fixture.createFile("dir");

    assertVisitorLog("begin create create end begin create end begin create end finished");
  }

  @Test
  public void testVisitingAllChanges() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFile("f.txt");
    fixture.getVcs().beginChangeSet();
    VirtualFile dir = fixture.createFile("dir");
    fixture.getVcs().endChangeSet(null);
    fixture.getVcs().beginChangeSet();
    rename(dir, "newDir");

    assertVisitorLog("begin rename end begin create end begin create end begin create end begin create end finished");
  }

  @Test
  public void testStop() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.createFile("f.txt");
    fixture.createFile("dir");

    TestVisitor visitor = new TestVisitor() {
      int count = 0;

      @Override
      public void begin(ChangeSet c) throws ChangeVisitor.StopVisitingException {
        if (++count == 2) stop();
        super.begin(c);
      }
    };

    assertVisitorLog("begin create end finished ", visitor);
  }

  @Test
  public void testAddingChangesWhileVisiting() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().beginChangeSet();
    fixture.createFile("f.txt");
    fixture.createFile("dir");
    fixture.getVcs().endChangeSet(null);

    final int[] count = {0};
    TestVisitor visitor = new TestVisitor() {
      @Override
      public void visit(CreateEntryChange c) throws StopVisitingException {
        super.visit(c);
        count[0]++;
        try {
          fixture.createFile("f" + count[0]);
        }
        catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }
    };

    assertVisitorLog("begin create create end begin create end begin create end finished ", visitor);
    assertEquals(4, count[0]);
  }

  @Test
  public void testPurgingDuringVisit() throws IOException {
    IntegrationFixture fixture = integrationFixture.get();
    Clock.setTime(10);
    fixture.getVcs().beginChangeSet();
    fixture.createFile("f.txt");
    fixture.getVcs().endChangeSet(null);

    Clock.setTime(20);
    fixture.getVcs().beginChangeSet();
    fixture.createFile("dir");
    fixture.getVcs().endChangeSet(null);

    TestVisitor visitor = new TestVisitor();
    fixture.getVcs().accept(visitor);
    assertEquals("begin create end begin create end begin create end begin create end finished ", visitor.log);

    visitor = new TestVisitor() {
      @Override
      public void visit(CreateEntryChange c) throws StopVisitingException {
        super.visit(c);
        fixture.getVcs().getChangeListInTests().purgeObsolete(5);
      }
    };

    // processing full list in spite of purging
    assertVisitorLog("begin create end begin create end finished ", visitor);

    visitor.log = "";
    fixture.getVcs().getChangeListInTests().purgeObsolete(5);
    assertVisitorLog("begin create end finished ", visitor);
  }

  private void assertVisitorLog(final String expected) {
    TestVisitor visitor = new TestVisitor();
    assertVisitorLog(expected, visitor);
  }

  private void assertVisitorLog(String expected, TestVisitor visitor) {
    IntegrationFixture fixture = integrationFixture.get();
    fixture.getVcs().accept(visitor);
    assertThat(visitor.log.trim()).isEqualTo(expected.trim());
  }

  private static class TestVisitor extends ChangeVisitor {
    public String log = "";

    @Override
    public void begin(ChangeSet c) throws StopVisitingException {
      log += "begin ";
    }

    @Override
    public void end(ChangeSet c) {
      log += "end ";
    }

    @Override
    public void visit(CreateEntryChange c) throws StopVisitingException {
      log += "create ";
    }

    @Override
    public void visit(RenameChange c) {
      log += "rename ";
    }

    @Override
    public void finished() {
      log += "finished ";
    }
  }
}

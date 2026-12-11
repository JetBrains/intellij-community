// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.openapi.application.productMigration.MigrationStatus
import com.intellij.openapi.updateSettings.impl.PlatformUpdates
import com.intellij.openapi.updateSettings.impl.parseUpdateData
import com.intellij.openapi.util.JDOMUtil
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class PlatformUpdateDecisionTest {
  private val migrationBuild = loaded("""
    <build number="271.1234" version="2027.1">
      <button name="Download" url="https://www.jetbrains.com/go/download/" download="true"/>
      ${distributionXml()}
    </build>""")

  private val usualBuild = loaded("""
    <build number="263.200" version="2026.3.1">
      <button name="Download" url="https://www.jetbrains.com/go/download/" download="true"/>
    </build>""")

  private val connectionError = PlatformUpdates.ConnectionError(IOException("offline"))

  @Test
  fun `manual check announces a migration build and opens no dialog`() {
    val decision = decide(migrationBuild, userInitiated = true)
    assertNull(decision.announced)
    assertNull(decision.migration)
    assertSame(migrationBuild, decision.migrationAnnounced)
    assertFalse(decision.migrationReady)
  }

  @Test
  fun `open request offers a migration build in the dialog`() {
    val decision = decide(migrationBuild, offerRequested = true)
    assertNull(decision.announced)
    assertSame(migrationBuild, decision.migration)
    assertNull(decision.migrationAnnounced)
  }

  @Test
  fun `forced dialog offers a migration build in the dialog`() {
    val decision = decide(migrationBuild, dialogForced = true)
    assertNull(decision.announced)
    assertSame(migrationBuild, decision.migration)
    assertNull(decision.migrationAnnounced)
  }

  @Test
  fun `background check opens no dialog`() {
    for (decision in listOf(decide(migrationBuild, userInitiated = false, offerRequested = true),
                            decide(migrationBuild, userInitiated = false, dialogForced = true))) {
      assertNull(decision.migration)
      assertSame(migrationBuild, decision.migrationAnnounced)
    }
  }

  @Test
  fun `open request and forced dialog keep a usual build announced`() {
    for (decision in listOf(decide(usualBuild, offerRequested = true), decide(usualBuild, dialogForced = true))) {
      assertSame(usualBuild, decision.announced)
      assertNull(decision.migration)
      assertNull(decision.migrationAnnounced)
    }
  }

  @Test
  fun `background check announces a migration build and opens no dialog`() {
    val decision = decide(migrationBuild, userInitiated = false)
    assertNull(decision.announced)
    assertNull(decision.migration)
    assertSame(migrationBuild, decision.migrationAnnounced)
    assertFalse(decision.migrationReady)
  }

  /** The kill switch gives the same input: `parseDistribution` drops the `<distribution>` element. */
  @Test
  fun `usual build is announced`() {
    for (userInitiated in listOf(true, false)) {
      val decision = decide(usualBuild, userInitiated)
      assertSame(usualBuild, decision.announced)
      assertNull(decision.migration)
      assertNull(decision.migrationAnnounced)
    }
  }

  @Test
  fun `remind later mutes only a background check`() {
    assertNothing(decide(migrationBuild, userInitiated = false, remindLaterActive = true))
    assertNothing(decide(usualBuild, userInitiated = false, remindLaterActive = true))
    assertSame(migrationBuild, decide(migrationBuild, remindLaterActive = true, offerRequested = true).migration)
    assertSame(migrationBuild, decide(migrationBuild, remindLaterActive = true).migrationAnnounced)
    assertSame(usualBuild, decide(usualBuild, remindLaterActive = true).announced)
  }

  @Test
  fun `remind later keeps the saved migration build of a muted background check`() {
    assertTrue(decide(migrationBuild, userInitiated = false, remindLaterActive = true).migrationMuted)
    assertFalse(decide(PlatformUpdates.Empty, userInitiated = false, remindLaterActive = true).migrationMuted)
    assertFalse(decide(connectionError, userInitiated = false, remindLaterActive = true).migrationMuted)
    assertFalse(decide(usualBuild, userInitiated = false, remindLaterActive = true).migrationMuted)
    for (status in MigrationStatus.entries) {
      assertFalse(decide(migrationBuild, userInitiated = false, remindLaterActive = true, status = status).migrationMuted)
    }
    assertFalse(decide(migrationBuild, userInitiated = false, remindLaterActive = true, installRunning = true).migrationMuted)
    assertFalse(decide(migrationBuild, userInitiated = false).migrationMuted)
    assertFalse(decide(migrationBuild, remindLaterActive = true).migrationMuted)
  }

  @Test
  fun `no update gives nothing`() {
    assertNothing(decide(PlatformUpdates.Empty))
    assertNothing(decide(connectionError))
  }

  @Test
  fun `installed or moved migration gives no migration offer`() {
    for (status in MigrationStatus.entries) {
      for (userInitiated in listOf(true, false)) {
        val decision = decide(migrationBuild, userInitiated, status = status, offerRequested = userInitiated)
        assertNull(decision.announced)
        assertNull(decision.migration)
        assertNull(decision.migrationAnnounced)
      }
    }
  }

  @Test
  fun `installed migration keeps a usual update`() {
    val decision = decide(usualBuild, status = MigrationStatus.INSTALLED)
    assertSame(usualBuild, decision.announced)
    assertFalse(decision.migrationReady)
  }

  @Test
  fun `manual check shows the installed migration instead of no updates`() {
    val installed = MigrationStatus.INSTALLED
    assertTrue(decide(PlatformUpdates.Empty, status = installed).migrationReady)
    assertFalse(decide(connectionError, status = installed).migrationReady)
    assertFalse(decide(PlatformUpdates.Empty, status = MigrationStatus.MOVED).migrationReady)
    assertFalse(decide(PlatformUpdates.Empty, userInitiated = false, status = installed).migrationReady)
  }

  @Test
  fun `manual check of a migration build shows the installed migration`() {
    val installed = MigrationStatus.INSTALLED
    assertTrue(decide(migrationBuild, status = installed).migrationReady)
    assertFalse(decide(migrationBuild, userInitiated = false, status = installed).migrationReady)
    assertFalse(decide(migrationBuild, status = MigrationStatus.MOVED).migrationReady)
    assertFalse(decide(migrationBuild, status = null).migrationReady)
  }

  @Test
  fun `migration build during the install gives no offer`() {
    for (userInitiated in listOf(true, false)) {
      val decision = decide(migrationBuild, userInitiated, installRunning = true, offerRequested = userInitiated)
      assertNull(decision.announced)
      assertNull(decision.migration)
      assertNull(decision.migrationAnnounced)
      assertFalse(decision.migrationReady)
    }
  }

  @Test
  fun `manual check during the install does not say no updates`() {
    assertTrue(decide(migrationBuild, installRunning = true).migrationInstalling)
    assertTrue(decide(PlatformUpdates.Empty, installRunning = true).migrationInstalling)
    assertFalse(decide(migrationBuild, userInitiated = false, installRunning = true).migrationInstalling)
    assertFalse(decide(connectionError, installRunning = true).migrationInstalling)
    assertFalse(decide(migrationBuild).migrationInstalling)
  }

  @Test
  fun `usual build during the install is announced`() {
    for (userInitiated in listOf(true, false)) {
      val decision = decide(usualBuild, userInitiated, installRunning = true)
      assertSame(usualBuild, decision.announced)
      assertNull(decision.migration)
      assertFalse(decision.migrationInstalling)
    }
  }

  @Test
  fun `offer comes back after the install ends with no state`() {
    assertNull(decide(migrationBuild, installRunning = true, offerRequested = true).migration)
    assertSame(migrationBuild,
               decide(migrationBuild, userInitiated = true, status = null, installRunning = false, offerRequested = true).migration)
    assertSame(migrationBuild, decide(migrationBuild, userInitiated = false, status = null, installRunning = false).migrationAnnounced)
  }

  private fun assertNothing(decision: PlatformUpdateDecision) {
    assertNull(decision.announced)
    assertNull(decision.migration)
    assertNull(decision.migrationAnnounced)
    assertFalse(decision.migrationReady)
  }

  private fun decide(
    updates: PlatformUpdates,
    userInitiated: Boolean = true,
    remindLaterActive: Boolean = false,
    status: MigrationStatus? = null,
    installRunning: Boolean = false,
    offerRequested: Boolean = false,
    dialogForced: Boolean = false,
  ): PlatformUpdateDecision =
    decidePlatformUpdate(updates, userInitiated, remindLaterActive, status, installRunning, offerRequested, dialogForced)

  private fun loaded(buildXml: String): PlatformUpdates.Loaded {
    // the test gives the OS, because only some systems read the <distribution> element
    val channel = parseUpdateData(JDOMUtil.load("""
      <products>
        <product name="GoLand">
          <code>GO</code>
          <channel id="GO_Release" status="release" licensing="release">${buildXml}</channel>
        </product>
      </products>"""), "GO", distributionOs = "mac")!!.channels.single()
    return PlatformUpdates.Loaded(channel.builds.single(), channel)
  }
}

// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.internal.statistic.StructuredIdeActivity
import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.service.fus.collectors.CounterUsagesCollector
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.util.Locale

/** The events of the migration to another product in the session of the old IDE. */
internal object MigrationUsageCollector : CounterUsagesCollector() {
  private val GROUP = EventLogGroup("ide.update.migration", 1)

  private val OFFER_ANNOUNCED = GROUP.registerEvent("offer.announced")
  private val OFFER_LOAD_FAILED = GROUP.registerEvent("offer.load.failed",
                                                      EventFields.Enum("reason", OfferLoadFailure::class.java) { it.lowerName() })
  private val OFFER_SHOWN = GROUP.registerEvent("offer.shown")
  private val OFFER_ACCEPTED = GROUP.registerEvent("offer.accepted")
  private val OFFER_POSTPONED = GROUP.registerEvent("offer.postponed")
  private val OFFER_LINK_CLICKED = GROUP.registerEvent("offer.link.clicked")

  internal val INSTALL_RESULT = EventFields.Enum("result", InstallResult::class.java) { it.lowerName() }
  internal val FAILURE_REASON = EventFields.Enum("failure_reason", MigrationInstallFailure::class.java) { it.lowerName() }
  internal val INSTALL = GROUP.registerIdeActivity("install", finishEventAdditionalFields = arrayOf(INSTALL_RESULT, FAILURE_REASON))

  private val RESTART_REQUESTED = GROUP.registerEvent("restart.requested")
  private val LAUNCH_FINISHED = GROUP.registerEvent("launch.finished", EventFields.Boolean("succeeded"))

  override fun getGroup(): EventLogGroup = GROUP

  fun offerAnnounced(project: Project?) = OFFER_ANNOUNCED.log(project)

  /** [error] is the download failure of [MigrationOfferResult.Failed]. A URL that the rule rejects is not valid content. */
  fun offerLoadFailed(project: Project?, error: IOException?) {
    val reason = when (error) {
      null, is MigrationUrlNotAllowedException -> OfferLoadFailure.INVALID_CONTENT
      else -> OfferLoadFailure.NETWORK
    }
    OFFER_LOAD_FAILED.log(project, reason)
  }

  fun offerShown(project: Project?) = OFFER_SHOWN.log(project)

  fun offerAccepted(project: Project?) = OFFER_ACCEPTED.log(project)

  fun offerPostponed(project: Project?) = OFFER_POSTPONED.log(project)

  fun offerLinkClicked(project: Project?) = OFFER_LINK_CLICKED.log(project)

  fun restartRequested() = RESTART_REQUESTED.log()

  fun launchFinished(succeeded: Boolean) = LAUNCH_FINISHED.log(succeeded)

  private enum class OfferLoadFailure { NETWORK, INVALID_CONTENT }

  internal enum class InstallResult { SUCCEEDED, FAILED, CANCELLED }

  private fun Enum<*>.lowerName(): String = name.lowercase(Locale.ROOT)
}

/**
 * The install of one migration distribution: `install.started` when it is created, and `install.finished` from [succeeded], [failed]
 * or [cancelled]. Call exactly one of them.
 */
@ApiStatus.Internal
class MigrationInstallActivity(project: Project?) {
  private val activity: StructuredIdeActivity = MigrationUsageCollector.INSTALL.started(project)

  fun succeeded() {
    finish(MigrationUsageCollector.InstallResult.SUCCEEDED, failure = null)
  }

  fun cancelled() {
    finish(MigrationUsageCollector.InstallResult.CANCELLED, failure = null)
  }

  /** A [MigrationInstallException] gives its kind. Each other error gives [MigrationInstallFailure.INSTALL]. */
  fun failed(error: Throwable) {
    finish(MigrationUsageCollector.InstallResult.FAILED, (error as? MigrationInstallException)?.kind ?: MigrationInstallFailure.INSTALL)
  }

  private fun finish(result: MigrationUsageCollector.InstallResult, failure: MigrationInstallFailure?) {
    activity.finished {
      listOfNotNull(MigrationUsageCollector.INSTALL_RESULT.with(result), failure?.let { MigrationUsageCollector.FAILURE_REASON.with(it) })
    }
  }
}

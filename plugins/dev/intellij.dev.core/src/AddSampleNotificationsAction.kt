// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("HardCodedStringLiteral", "DialogTitleCapitalization")

package com.intellij.dev.core

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project

/**
 * Posts the sample notifications of the UX-3982 mockup in a random order.
 * The texts are test data, so they stay out of the message bundle.
 */
internal class AddSampleNotificationsAction : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    for (sample in samples.shuffled()) {
      sample.notify(project)
    }
    logger<AddSampleNotificationsAction>().info("Posted ${samples.size} sample notifications")
  }
}

private class SampleNotification(
  val title: String,
  val content: String,
  val type: NotificationType,
  val actions: List<String> = emptyList(),
  val suggestion: Boolean = false,
) {
  fun notify(project: Project) {
    val group = if (type == NotificationType.ERROR) "Test Sticky Notification" else "Test Balloon Notification"
    val notification = Notification(group, content, type)
    if (title.isNotEmpty()) {
      notification.setTitle(title)
    }
    if (suggestion) {
      notification.setSuggestionType(true)
    }
    for (text in actions) {
      notification.addAction(NotificationAction.createSimpleExpiring(text) {})
    }
    notification.notify(project)
  }
}

private val samples = listOf(
  SampleNotification(
    title = "'coffee-delivery' is open as a light project",
    content = "The workspace 'Coffee company' holds the full project. This window shows its files with no indexes and no build system.",
    type = NotificationType.INFORMATION,
    actions = listOf("Load Fully in This Window", "Open Workspace 'Coffee company'"),
  ),
  SampleNotification(
    title = "Pushed 2 commits to origin/main",
    content = "coffee-shop",
    type = NotificationType.INFORMATION,
  ),
  SampleNotification(
    title = "Cannot attach to the workspace",
    content = "bike-share is on another machine than coffee-shop. A workspace holds the projects of one machine only.",
    type = NotificationType.WARNING,
  ),
  SampleNotification(
    title = "2 files committed: Fix the order total",
    content = "",
    type = NotificationType.INFORMATION,
    actions = listOf("View Commit"),
  ),
  SampleNotification(
    title = "3 files updated in 2 commits",
    content = "coffee-shop, coffee-delivery",
    type = NotificationType.INFORMATION,
    actions = listOf("View Commits"),
  ),
  SampleNotification(
    title = "'hotel-bookings' is open as a light project",
    content = "A window outside a workspace holds the full project. This window shows its files with no indexes and no build system.",
    type = NotificationType.INFORMATION,
    actions = listOf("Open Window of Full Project"),
  ),
  SampleNotification(
    title = "Push rejected",
    content = "Push to origin/main was rejected. Update the branch and push again.",
    type = NotificationType.ERROR,
    actions = listOf("Update"),
  ),
  SampleNotification(
    title = "Checked out 'feature/loyalty-points'",
    content = "coffee-shop",
    type = NotificationType.INFORMATION,
  ),
  SampleNotification(
    title = "Enabling smart mode",
    content = "Could not enable smart mode. Restart the IDE before trying again.",
    type = NotificationType.ERROR,
  ),
  SampleNotification(
    title = "Cannot attach to the workspace",
    content = "fitness-studio is on another machine than coffee-shop. A workspace holds the projects of one machine only.",
    type = NotificationType.WARNING,
  ),
  SampleNotification(
    title = "4 files committed: Add delivery slots",
    content = "",
    type = NotificationType.INFORMATION,
    actions = listOf("View Commit"),
  ),
  SampleNotification(
    title = "12 files updated in 6 commits",
    content = "coffee-delivery, route-planner",
    type = NotificationType.INFORMATION,
    actions = listOf("View Commits"),
  ),
  SampleNotification(
    title = "",
    content = "Gradle 'coffee-delivery' build scripts found",
    type = NotificationType.INFORMATION,
    actions = listOf("Load Gradle Project", "Skip"),
    suggestion = true,
  ),
  SampleNotification(
    title = "5 files updated in 3 commits",
    content = "fitness-studio",
    type = NotificationType.INFORMATION,
    actions = listOf("View Commits"),
  ),
  SampleNotification(
    title = "'budget' is open as a light project",
    content = "No workspace holds the full project now. This window shows its files with no indexes and no build system.",
    type = NotificationType.INFORMATION,
    actions = listOf("Load Fully in This Window"),
  ),
)

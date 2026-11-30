// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileTypes.impl;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroup;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypesBundle;
import com.intellij.openapi.fileTypes.NativeFileType;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.options.ex.ConfigurableWrapper;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.util.ObjectUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

@ApiStatus.Internal
public final class ConflictingFileTypeMappingTracker {
  /**
   * Somebody tries to assign matcher (which was previously assigned to the oldFileType) to the newFileType.
   * If there is a conflict, show notification "some plugin is going to override file type".
   * Assign matcher to the corresponding file type according to the following heuristics:
   * - if plugin tries to override bundled file type, assign matcher to the newFileType. (We assume plugin knows what it's doing)
   * - OTOH, if bundled file type tries to override file type from a plugin, leave assignment matcher-to-oldFileType. (Same reason)
   * - otherwise, take a leap of faith and assign matcher to the newFileType. (and show notification)
   * @return file type assigned to matcher and the notification text explaining what's going on
   */
  @NotNull
  ResolveConflictResult warnAndResolveConflict(@NotNull FileTypeManagerImpl fileTypeManager,
                                               @NotNull FileNameMatcher matcher,
                                               @Nullable FileTypeManagerImpl.FileTypeWithDescriptor oldFtd,
                                               @NotNull FileTypeManagerImpl.FileTypeWithDescriptor newFtd) {
    FileType oldFileType = oldFtd == null ? null : oldFtd.fileType();
    FileType newFileType = newFtd.fileType();
    if (oldFileType == null || oldFileType.equals(newFileType) || oldFileType instanceof AbstractFileType) {
      // no conflict really
      return new ResolveConflictResult(ObjectUtils.notNull(oldFtd, newFtd), "", "", true);
    }

    ResolveConflictResult result = resolveConflict(matcher, oldFtd, newFtd);
    // notify about only real conflicts between two same-league plugins
    if (!result.approved) {
      if (oldFileType.equals(newFileType)) {
        throw new IllegalArgumentException("expected different file types but got "+result.resolved);
      }
      ConflictChoices choices = getConflictChoices(oldFtd, newFtd, result);
      showConflictNotification(fileTypeManager, matcher, choices, result);
    }
    return result;
  }

  @ApiStatus.Internal
  public record ResolveConflictResult(@NotNull FileTypeManagerImpl.FileTypeWithDescriptor resolved,
                                      @NotNull @Nls String notification,
                                      @NotNull @Nls String explanation,
                                      boolean approved) {
  }

  @VisibleForTesting
  public static @NotNull ResolveConflictResult resolveConflict(@NotNull FileNameMatcher matcher,
                                                        @NotNull FileTypeManagerImpl.FileTypeWithDescriptor oldFtd,
                                                        @NotNull FileTypeManagerImpl.FileTypeWithDescriptor newFtd) {
    assert !oldFtd.equals(newFtd) : oldFtd;
    if (newFtd.pluginDescriptor().isBundled() &&
        (!oldFtd.pluginDescriptor().isBundled() || isCorePlugin(newFtd.pluginDescriptor()) && !isCorePlugin(oldFtd.pluginDescriptor()))) {
      FileTypeManagerImpl.FileTypeWithDescriptor ftd = newFtd;
      newFtd = oldFtd;
      oldFtd = ftd;
    }
    // now the bundled or core plugin, if any, is stored in oldFtd
    PluginDescriptor oldPlugin = oldFtd.pluginDescriptor();
    PluginDescriptor newPlugin = newFtd.pluginDescriptor();
    FileType oldFileType = oldFtd.fileType();
    FileType newFileType = newFtd.fileType();
    // do not show notification if the new plugin reassigned core or bundled plugin
    String oldPluginName = oldPlugin.isBundled() ? "bundled" : oldPlugin.getName();
    String explanation = FileTypesBundle.message("notification.content.file.type.reassigned.explanation");
    // override core unconditionally
    if (!newPlugin.isBundled() || isCorePlugin(oldPlugin) && !isCorePlugin(newPlugin)) {
      boolean approved = oldPlugin.isBundled();
      // new plugin overrides pattern
      String message = FileTypesBundle.message("notification.content.file.type.reassigned.plugin", matcher.getPresentableString(), oldPluginName, newFileType.getDisplayName(), newPlugin.getName());
      return new ResolveConflictResult(newFtd, message, explanation, approved);
    }
    if (oldFileType == NativeFileType.INSTANCE) {
      // somebody overridden NativeFileType extension with their own type, which is always good
      String message = FileTypesBundle.message("notification.content.file.pattern.was.reassigned.to", matcher.getPresentableString(), newFileType.getDisplayName());
      return new ResolveConflictResult(newFtd, message, explanation, true);
    }
    
    // if both bundled, should win the bundle from other vendor as more specific
    // see the case "Image" plugin vs "Adobe Photoshop" from Android
    var isOldJetBrains = PluginManagerCore.isVendorJetBrains(oldPlugin.getVendor());
    var isNewJetBrains = PluginManagerCore.isVendorJetBrains(newPlugin.getVendor());
    if (isOldJetBrains != isNewJetBrains) {
      FileTypeManagerImpl.FileTypeWithDescriptor result = isOldJetBrains ? newFtd : oldFtd;
      String message = FileTypesBundle.message("notification.content.file.pattern.was.reassigned.to", matcher.getPresentableString(), result.fileType()
        .getDisplayName());
      return new ResolveConflictResult(result, message, explanation, true);
    }

    /* ? wild guess: two bundled file types */
    String message = FileTypesBundle.message("notification.content.file.pattern.was.reassigned.to", matcher.getPresentableString(), oldFileType.getDisplayName());
    // prefer old file type to avoid notification about file type reassignments twice
    return new ResolveConflictResult(oldFtd, message, explanation, false);
  }

  private static boolean isCorePlugin(@NotNull PluginDescriptor descriptor) {
    return PluginManagerCore.CORE_ID.equals(descriptor.getPluginId());
  }

  record ConflictChoices(@NotNull FileTypeManagerImpl.FileTypeWithDescriptor winner,
                         @NotNull FileTypeManagerImpl.FileTypeWithDescriptor loser) {
  }

  @VisibleForTesting
  static @NotNull ConflictChoices getConflictChoices(@NotNull FileTypeManagerImpl.FileTypeWithDescriptor oldFtd,
                                                     @NotNull FileTypeManagerImpl.FileTypeWithDescriptor newFtd,
                                                     @NotNull ResolveConflictResult result) {
    FileTypeManagerImpl.FileTypeWithDescriptor losing = result.resolved().equals(newFtd) ? oldFtd : newFtd;
    return new ConflictChoices(result.resolved(), losing);
  }

  record ConflictActionTexts(@NotNull @Nls String confirm,
                             @NotNull @Nls String revert,
                             @NotNull @Nls String editResolved,
                             @NotNull @Nls String editLosing) {
  }

  @VisibleForTesting
  static @NotNull ConflictActionTexts getConflictActionTexts(@NotNull ConflictChoices choices) {
    FileTypeManagerImpl.FileTypeWithDescriptor resolved = choices.winner();
    FileTypeManagerImpl.FileTypeWithDescriptor losing = choices.loser();
    String resolvedDisplayName = resolved.fileType().getDisplayName();
    String losingDisplayName = losing.fileType().getDisplayName();
    boolean sameDisplayName = resolvedDisplayName.equals(losingDisplayName);
    String confirm = resolved.pluginDescriptor().isBundled() && !sameDisplayName
                     ? FileTypesBundle.message("notification.content.conflict.confirm.reassign", resolvedDisplayName)
                     : FileTypesBundle.message("notification.content.conflict.confirm.reassign.from.plugin", resolvedDisplayName,
                                               resolved.pluginDescriptor().getName());
    String revert = losing.pluginDescriptor().isBundled() && !sameDisplayName
                    ? FileTypesBundle.message("notification.content.revert.reassign", losingDisplayName)
                    : FileTypesBundle.message("notification.content.revert.reassign.from.plugin", losingDisplayName,
                                              losing.pluginDescriptor().getName());
    String editResolved = sameDisplayName
                          ? FileTypesBundle.message("notification.content.edit.from.plugin", resolvedDisplayName,
                                                    resolved.pluginDescriptor().getName())
                          : FileTypesBundle.message("notification.content.edit", resolvedDisplayName);
    String editLosing = sameDisplayName
                        ? FileTypesBundle.message("notification.content.edit.from.plugin", losingDisplayName,
                                                  losing.pluginDescriptor().getName())
                        : FileTypesBundle.message("notification.content.edit", losingDisplayName);
    return new ConflictActionTexts(confirm, revert, editResolved, editLosing);
  }

  private final RemovedMappingTracker myRemovedMappingTracker;

  ConflictingFileTypeMappingTracker(@NotNull RemovedMappingTracker removedMappingTracker) {
    myRemovedMappingTracker = removedMappingTracker;
  }

  /** Shows a notification that lets the user choose either file type. */
  private void showConflictNotification(@NotNull FileTypeManagerImpl fileTypeManager,
                                        @NotNull FileNameMatcher matcher,
                                        @NotNull ConflictChoices choices,
                                        @NotNull ResolveConflictResult result) {
    FileTypeManagerImpl.FileTypeWithDescriptor resolvedFtd = choices.winner();
    FileTypeManagerImpl.FileTypeWithDescriptor losingFtd = choices.loser();
    FileType resolvedFileType = resolvedFtd.fileType();
    FileType losingFileType = losingFtd.fileType();
    @Nls String notificationText = result.notification;
    String losingDisplayName = losingFileType.getDisplayName();
    String resolvedDisplayName = resolvedFileType.getDisplayName();
    if (ApplicationManager.getApplication().isUnitTestMode()) {
      return;
    }

    ApplicationManager.getApplication().invokeLater(() -> {
      ConflictActionTexts actionTexts = getConflictActionTexts(choices);
      NotificationGroup group = NotificationGroupManager.getInstance().getNotificationGroup("File type conflict");
      Notification notification = group.createNotification(
        notificationText,
        result.explanation,
        NotificationType.INFORMATION);
      notification.addAction(NotificationAction.createSimple(actionTexts.confirm(), () -> {
        ApplicationManager.getApplication().runWriteAction(() -> {
          myRemovedMappingTracker.add(matcher, losingFtd.getName(), true);
          fileTypeManager.associate(resolvedFtd, matcher, true);
        });
        notification.expire();
        String m = FileTypesBundle.message("dialog.message.file.pattern.was.assigned.to", matcher.getPresentableString(), resolvedDisplayName);
        showReassignedInfoNotification(m);
      }));
      notification.addAction(NotificationAction.createSimple(actionTexts.revert(), () -> {
        ApplicationManager.getApplication().runWriteAction(() -> {
          myRemovedMappingTracker.add(matcher, resolvedFileType.getName(), true);
          fileTypeManager.associate(losingFtd, matcher, true);
        });
        notification.expire();
        String m = FileTypesBundle.message("dialog.message.file.pattern.was.reassigned.back.to", matcher.getPresentableString(), losingDisplayName);
        showReassignedInfoNotification(m);
      }));
      if (!losingFileType.isReadOnly()) {
        notification.addAction(NotificationAction.createSimple(actionTexts.editLosing(), () -> editFileType(losingFileType)));
      }
      if (!resolvedFileType.isReadOnly()) {
        notification.addAction(NotificationAction.createSimple(actionTexts.editResolved(), () -> editFileType(resolvedFileType)));
      }
      Notifications.Bus.notify(notification, null);
    }, ApplicationManager.getApplication().getDisposed());
  }

  private static void showReassignedInfoNotification(@NotNull @NlsContexts.NotificationContent String message) {
    new Notification(
      NotificationGroup.getGroupTitle("Pattern reassigned"),
      FileTypesBundle.message("dialog.title.pattern.reassigned"),
      message,
      NotificationType.INFORMATION
    ).notify(null);
  }

  private static void editFileType(@NotNull FileType fileType) {
    ShowSettingsUtil.getInstance().showSettingsDialog(null,
         configurable -> configurable instanceof SearchableConfigurable && ((SearchableConfigurable)configurable).getId().equals("preferences.fileTypes"),
         configurable -> {
           if (configurable instanceof ConfigurableWrapper) {
             configurable = (Configurable)((ConfigurableWrapper)configurable).getConfigurable();
           }
           FileTypeSelectable fileTypeSelectable = (FileTypeSelectable)configurable;
           fileTypeSelectable.selectFileType(fileType);
         });
  }
}

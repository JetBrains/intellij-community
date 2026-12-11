package com.intellij.database.settings;

import com.intellij.openapi.application.ApplicationManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@ApiStatus.Internal
public interface DatabaseDataGridSettingsService {
  @NotNull DataGridSettings getSettings();

  static @Nullable DataGridSettings getDatabaseSettings() {
    DatabaseDataGridSettingsService service = ApplicationManager.getApplication().getService(DatabaseDataGridSettingsService.class);
    return service == null ? null : service.getSettings();
  }
}

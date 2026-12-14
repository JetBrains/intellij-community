package com.intellij.database.datagrid;

import com.intellij.openapi.util.UserDataHolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.concurrency.AsyncPromise;

/**
 * @author gregsh
 */
public interface GridDataRequest extends UserDataHolder {
  @NotNull
  AsyncPromise<Void> getPromise();

  interface Context {
  }
}

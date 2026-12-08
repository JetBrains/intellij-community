// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.jarRepository

import com.intellij.jarRepository.JarRepositoryAuthenticationDataProvider.AuthenticationData
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.vfs.AsyncFileListener
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.WatchRoots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jps.model.serialization.JpsMavenSettings
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Extension point that provides credentials for Maven repositories that require authorization
 */
@ApiStatus.Experimental
public interface JarRepositoryAuthenticationDataProvider {
  /**
   * @param remote Maven repository description
   * @return credentials that allow downloading libraries from the specified Maven repository; `null` if authorization is not needed.
   */
  public fun provideAuthenticationData(remote: RemoteRepositoryDescription): AuthenticationData?

  public data class AuthenticationData(val userName: String, val password: String) {
    override fun toString(): String =
      "AuthenticationData(userName='${userName}', password='${if (password.isEmpty()) "" else "[REDACTED]"}')"
  }

  public companion object {
    @JvmField
    public val KEY: ExtensionPointName<JarRepositoryAuthenticationDataProvider> =
      ExtensionPointName("com.intellij.jarRepositoryAuthenticationDataProvider")
  }
}

internal class MavenSettingsXmlRepositoryAuthenticationDataProvider: JarRepositoryAuthenticationDataProvider {
  override fun provideAuthenticationData(remote: RemoteRepositoryDescription): AuthenticationData? =
    service<MavenSettingsXmlRepositoryAuthenticationDataService>().provideAuthenticationData(remote)
}

@Service(Service.Level.APP)
private class MavenSettingsXmlRepositoryAuthenticationDataService(private val coroutineScope: CoroutineScope) {
  private val watchedRoots: List<WatchRoots.Token>

  private val globalMavenSettingsXml = JpsMavenSettings.getGlobalMavenSettingsXml()
  private val userMavenSettingsXml = JpsMavenSettings.getUserMavenSettingsXml()

  @Volatile
  private var cachedAuthentication: Map<String, AuthenticationData> = emptyMap()

  init {
    val absolutePaths = buildList {
      add(userMavenSettingsXml.invariantSeparatorsPathString)
      globalMavenSettingsXml?.let { add(it.invariantSeparatorsPathString) }
      add(JpsMavenSettings.getUserMavenSettingsSecurityXml().invariantSeparatorsPathString)
    }
    watchedRoots = absolutePaths.map {
      StandardFileSystems.local().refreshAndFindFileByPath(it)
      WatchRoots.getInstance().watch(it, false)
    }
    coroutineScope.coroutineContext.job.invokeOnCompletion {
      watchedRoots.forEach { it.close() }
    }

    VirtualFileManager.getInstance().addAsyncFileListener(coroutineScope) { events ->
      if (events.any { it.path in absolutePaths }) {
        object : AsyncFileListener.ChangeApplier {
          override fun afterVfsChange() {
            coroutineScope.launch(Dispatchers.IO) { reload() }
          }
        }
      }
      else {
        null
      }
    }

    reload()
  }

  fun provideAuthenticationData(description: RemoteRepositoryDescription): AuthenticationData? = cachedAuthentication[description.id]

  private fun reload() {
    cachedAuthentication = JpsMavenSettings.loadAuthenticationSettings(globalMavenSettingsXml, userMavenSettingsXml)
      .asSequence()
      .associate { (id, authentication) -> id to AuthenticationData(authentication.username, authentication.password) }
  }
}

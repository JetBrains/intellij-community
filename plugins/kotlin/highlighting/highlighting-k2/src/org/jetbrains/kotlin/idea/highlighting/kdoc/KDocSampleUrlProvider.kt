// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighting.kdoc

import com.intellij.java.library.MavenCoordinates
import com.intellij.openapi.extensions.ExtensionPointName
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtDeclaration

/**
 * Provides a URL for a KDoc `@sample` of a library when the IDE cannot resolve the sample.
 *
 * Many libraries do not publish their samples, so the IDE cannot show the code of the sample.
 * In such cases, this provider can provide a URL to link to instead, for example a link to the repository of the library.
 */
@ApiStatus.Experimental
interface KDocSampleUrlProvider {
    /**
     * Returns the URL that shows the sample [sampleFqName] of the [documentedDeclaration] in the [library].
     * Returns `null` when this provider is not responsible for this library, or cannot resolve the sample.
     */
    fun getSampleUrl(documentedDeclaration: KtDeclaration, sampleFqName: FqName, library: MavenCoordinates): String?

    companion object {
        val EP_NAME: ExtensionPointName<KDocSampleUrlProvider> = ExtensionPointName.create("org.jetbrains.kotlin.kdocSampleUrlProvider")
    }
}

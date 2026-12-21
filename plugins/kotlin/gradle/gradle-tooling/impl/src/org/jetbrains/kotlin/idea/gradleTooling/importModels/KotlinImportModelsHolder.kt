// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleTooling.importModels

import java.io.Serializable

/**
 * Serialized Kotlin import models for one Gradle project.
 * [KotlinImportModelsProvider] collects them in the Gradle daemon, and the IDE resolver decodes them.
 * Projects using this model skip legacy model collection.
 */
class KotlinImportModelsHolder(
    // BaseModel
    val baseResult: ByteArray,
    // ProjectModel
    val projectResult: ByteArray,
    // Every other request that KGP answered with a model
    val payloads: List<KotlinImportModelPayload>,
    // Every other request that KGP did not answer with a model
    val failures: List<KotlinImportModelFailure>,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * A model request ([modelId] and serialized [parameters]) and its serialized `Result`.
 */
class KotlinImportModelPayload(
    val modelId: String,
    val parameters: ByteArray?,
    val required: Boolean,
    val result: ByteArray,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * A request that returned no model.
 *
 * The loader sets [required] if the IDE needs the model to import the project.
 */
class KotlinImportModelFailure(
    val modelId: String,
    val parameters: ByteArray?,
    val required: Boolean,
    val kind: Kind,
    val message: String,
) : Serializable {
    enum class Kind {
        // compatibility error: KGP does not know or does not support the model or its parameters
        UNSUPPORTED,

        // e.g. internal error
        ERROR,

        // No model was returned by KGP (e.g. the builder failed and Gradle reported the failure separately.
        MISSING,

        // Tooling API call itself failed
        FETCH_FAILURE,
    }

    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

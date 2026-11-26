// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("JsonSchemaProductMode")

package com.jetbrains.jsonSchema.impl

import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.productMode.ProductMode
import org.jetbrains.annotations.ApiStatus

/**
 * Returns true when this process hosts the JSON Schema highlighting itself.
 *
 * A process that has a backend gets the inspections, the annotations, and the editor notifications from it.
 * A frontend that hosts them too would show every one of them twice.
 */
@ApiStatus.Internal
fun doesProcessHostSchemaModel(): Boolean = doesProcessHostSchemaModel(IdeProductMode.getInstance().currentMode)

/**
 * Applies the rule of [doesProcessHostSchemaModel] to [mode].
 *
 * A strictly light session has no backend to ask, so it hosts the model. [ProductMode.LIGHT_WITH_RD_CONNECTION] already has its backend.
 */
@ApiStatus.Internal
fun doesProcessHostSchemaModel(mode: ProductMode): Boolean = mode.isLightWithoutRemoteApi || !mode.isFrontendProcess

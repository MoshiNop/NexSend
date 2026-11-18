/*
 * Adapted from AndroidLiquidGlass by kyant0.
 * Source: https://github.com/Kyant0/AndroidLiquidGlass
 * Licensed under the Apache License, Version 2.0.
 */

package com.kyant.backdrop

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize

internal fun DelegatableNode.recordLayer(
    scope: DrawScope,
    layer: GraphicsLayer,
    size: IntSize = scope.size.toIntSize(),
    block: DrawScope.() -> Unit
) {
    val density = requireDensity()
    layer.record(
        density = density,
        layoutDirection = scope.layoutDirection,
        size = size,
        block = block
    )
}

package com.deqin.inout.host.printing

import kotlin.math.abs
import kotlin.math.roundToInt

data class PaperSpec(val widthMm: Double = 210.0, val heightMm: Double = 297.0,
    val horizontalOffsetMm: Double = 0.0, val verticalOffsetMm: Double = 0.0) {
    init {
        require(widthMm.isFinite() && heightMm.isFinite() && widthMm in 10.0..600.0 && heightMm in 10.0..1200.0)
        require(horizontalOffsetMm.isFinite() && verticalOffsetMm.isFinite())
        require(abs(horizontalOffsetMm) < widthMm / 2 && abs(verticalOffsetMm) < heightMm / 2)
    }
    val xDimension get() = (widthMm * 100).roundToInt()
    val yDimension get() = (heightMm * 100).roundToInt()
    val isA4 get() = xDimension == 21000 && yDimension == 29700
    val display get() = "$widthMm×$heightMm mm"
    fun matchesKeyword(value: String): Boolean {
        if(isA4 && value.lowercase() in setOf("iso_a4_210x297mm","iso-a4","a4")) return true
        val match = Regex("(?:^|_)([0-9]+(?:\\.[0-9]+)?)x([0-9]+(?:\\.[0-9]+)?)(mm|in)$").find(value.lowercase()) ?: return false
        val factor = if(match.groupValues[3] == "in") 25.4 else 1.0
        return abs(match.groupValues[1].toDouble() * factor - widthMm) < 0.02 && abs(match.groupValues[2].toDouble() * factor - heightMm) < 0.02
    }
}

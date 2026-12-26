/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.lyric.view.line.effect

import io.github.proify.lyricon.lyric.view.WordMotion
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * ?????????????????????????????
 * ???????????????????????
 */
internal class WaveLiftEffect : LyricUnitEffect {

    override val name: String = "wave_lift"

    var cjkLiftFactor = WordMotion().cjkLiftFactor
    var cjkWaveFactor = WordMotion().cjkWaveFactor
    var latinLiftFactor = WordMotion().latinLiftFactor
    var latinWaveFactor = WordMotion().latinWaveFactor

    override fun apply(unit: DrawUnit, param: EffectParam, out: UnitTransform) {
        val lift = (if (unit.isCjk) cjkLiftFactor else latinLiftFactor) * param.strength

        val group = unit.emphasisGroup
        val offset = if (group == null) {
            val duration = max(1000L, unit.endMs - unit.beginMs)
            val progress = ((param.currentTimeMs - unit.beginMs).toFloat() / duration).coerceIn(0f, 1f)
            CubicBezierEasing.eval(progress, 0f, 0f, .58f, 1f)
        } else {
            val elapsed = param.currentTimeMs - group.charStartMs(unit.emphasisCharIndex)
            val progress = (elapsed / (group.durationMs * 1.4f)).coerceIn(0f, 1f)
            progress + sin(progress * PI).toFloat()
        }
        out.dy -= param.textSize * lift * offset
    }
}

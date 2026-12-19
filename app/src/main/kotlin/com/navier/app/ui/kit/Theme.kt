package com.navier.app.ui.kit

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.navier.app.R
import com.navier.app.core.HydroLevel

object Ink {
    val Base = Color(0xFF070B16)
    val Night = Color(0xFF0D1426)
    val Navy = Color(0xFF232C47)
    val Accent = Color(0xFF2B4590)
    val AccentSoft = Color(0xFF9DB4F2)
    val Text = Color(0xFFF3F5FB)
    val Muted = Color(0xFFB4BED8)
    val Faint = Color(0xFF8592B4)
    val Line = Color(0x1FFFFFFF)
    val Fill = Color(0x14FFFFFF)
    val FillStrong = Color(0x24FFFFFF)
    val Calm = Color(0xFF8FB8E8)
    val Watch = Color(0xFFEFC75E)
    val Strong = Color(0xFFF2914A)
    val Severe = Color(0xFFF0565B)
    val Good = Color(0xFF7FD1AE)

    fun severity(value: Int) = when {
        value >= 80 -> Severe
        value >= 60 -> Strong
        value >= 40 -> Watch
        else -> Calm
    }

    fun hydro(level: HydroLevel) = when (level) {
        HydroLevel.GREEN -> Good
        HydroLevel.YELLOW -> Watch
        HydroLevel.ORANGE -> Strong
        HydroLevel.RED -> Severe
    }
}

@OptIn(ExperimentalTextApi::class)
private fun face(weight: Int) = Font(
    R.font.outfit,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Outfit = FontFamily(face(200), face(300), face(400), face(500), face(600))

object Type {
    private fun style(size: TextUnit, weight: Int, line: TextUnit, tracking: TextUnit = 0.em, features: String? = null) = TextStyle(
        fontFamily = Outfit,
        fontSize = size,
        fontWeight = FontWeight(weight),
        lineHeight = line,
        letterSpacing = tracking,
        fontFeatureSettings = features,
        color = Ink.Text,
    )

    val Hero = style(58.sp, 200, 60.sp, (-0.03).em, "tnum")
    val Figure = style(34.sp, 300, 38.sp, (-0.02).em, "tnum")
    val Number = style(22.sp, 300, 26.sp, (-0.01).em, "tnum")
    val Display = style(27.sp, 300, 32.sp, (-0.015).em)
    val Title = style(19.sp, 400, 24.sp, (-0.005).em)
    val Body = style(15.sp, 400, 21.sp)
    val Label = style(14.sp, 500, 18.sp)
    val Small = style(13.sp, 400, 18.sp, features = "tnum")
    val Tiny = style(11.5.sp, 400, 15.sp, 0.01.em, "tnum")
}

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Type.Body,
    color: Color = Ink.Text,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Start,
) = BasicText(
    text = text,
    modifier = modifier,
    style = style.copy(color = color, textAlign = align),
    maxLines = lines,
    overflow = TextOverflow.Ellipsis,
)

@Composable
fun Txt(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = Type.Body,
    color: Color = Ink.Text,
    lines: Int = Int.MAX_VALUE,
) = BasicText(
    text = text,
    modifier = modifier,
    style = style.copy(color = color),
    maxLines = lines,
    overflow = TextOverflow.Ellipsis,
)

fun measure(value: String, unit: String, dim: Color = Ink.Faint, unitSize: TextUnit = 0.42.em): AnnotatedString = buildAnnotatedString {
    append(value)
    if (unit.isNotEmpty()) withStyle(SpanStyle(color = dim, fontSize = unitSize, fontWeight = FontWeight(400), letterSpacing = 0.em)) {
        append("\u2009")
        append(unit)
    }
}

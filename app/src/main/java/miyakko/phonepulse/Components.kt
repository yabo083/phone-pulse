package miyakko.phonepulse

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PulseCard(
    modifier: Modifier = Modifier,
    accentBorder: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val p = LocalPulsePalette.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = p.card,
        border = BorderStroke(1.dp, accentBorder ?: p.border),
        shadowElevation = 0.dp
    ) {
        Column(Modifier.padding(18.dp), content = content)
    }
}

@Composable
fun PulseDot(color: Color, breathing: Boolean = false) {
    if (!breathing) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        return
    }
    val transition = rememberInfiniteTransition(label = "pulse")
    val ringScale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 2.1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800),
            repeatMode = RepeatMode.Restart
        ),
        label = "scale"
    )
    val ringAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800),
            repeatMode = RepeatMode.Restart
        ),
        label = "alpha"
    )
    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(18.dp)) {
            drawCircle(
                color = color.copy(alpha = ringAlpha),
                radius = 4.2.dp.toPx() * ringScale
            )
            drawCircle(
                color = color,
                radius = 4.2.dp.toPx()
            )
        }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    loading: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val p = LocalPulsePalette.current
    val active = enabled && !loading
    Box(
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (active) p.accent else p.accent.copy(alpha = 0.45f))
            .clickable(enabled = active, onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.2.dp,
                color = p.onAccent
            )
        } else {
            Text(
                text = text,
                color = p.onAccent,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun SecondaryPillButton(
    text: String,
    selected: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    horizontalPadding: Dp = 12.dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val p = LocalPulsePalette.current
    val bg = when {
        danger -> p.dangerSoft
        selected -> p.accentSoft
        else -> p.cardMuted
    }
    val fg = when {
        danger -> p.danger
        selected -> p.accent
        else -> p.ink
    }
    val borderColor = when {
        selected -> p.accent.copy(alpha = 0.5f)
        danger -> p.danger.copy(alpha = 0.35f)
        else -> Color.Transparent
    }
    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (enabled) fg else fg.copy(alpha = 0.5f),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SectionHeader(title: String, trailing: String? = null) {
    val p = LocalPulsePalette.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, style = PulseType.cardTitle, color = p.ink)
        if (!trailing.isNullOrEmpty()) {
            Text(trailing, style = PulseType.micro, color = p.tertiary)
        }
    }
}

/** 22:00 — 10:00 夜间亮屏柱图（使用修复后的 Signals.nightWindow） */
@Composable
fun NightActivityBars(events: List<Signals.ScreenEvent>, modifier: Modifier = Modifier) {
    val p = LocalPulsePalette.current
    val now = System.currentTimeMillis()
    val (windowStart, windowEnd) = remember(now / 60_000L) { Signals.nightWindow(now) }
    val segments = remember(events, windowStart, windowEnd) {
        val out = ArrayList<Pair<Long, Long>>()
        var lastOn: Long? = null
        for (ev in events) {
            if (ev.on) lastOn = ev.at
            else if (lastOn != null) {
                out.add(lastOn to ev.at)
                lastOn = null
            }
        }
        lastOn?.let { out.add(it to minOf(now, windowEnd)) }
        out
    }
    Column(modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(34.dp)) {
            val slots = 24
            val slotW = size.width / slots
            val barW = slotW * 0.56f
            val slotMs = (windowEnd - windowStart) / slots
            for (i in 0 until slots) {
                val from = windowStart + i * slotMs
                val to = from + slotMs
                var covered = 0L
                for (seg in segments) {
                    val s = maxOf(seg.first, from)
                    val e = minOf(seg.second, to)
                    if (e > s) covered += e - s
                }
                val ratio = (covered.toFloat() / slotMs.toFloat()).coerceIn(0f, 1f)
                val barH = if (ratio <= 0.01f) 4.dp.toPx() else (6.dp.toPx() + ratio * (size.height - 6.dp.toPx()))
                val barColor = if (ratio <= 0.01f) p.cardMuted else p.accent.copy(alpha = 0.35f + ratio * 0.65f)
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(i * slotW + (slotW - barW) / 2f, size.height - barH),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barW / 2f)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("22:00", style = PulseType.micro, color = p.tertiary)
            Text("02:00", style = PulseType.micro, color = p.tertiary)
            Text("06:00", style = PulseType.micro, color = p.tertiary)
            Text("10:00", style = PulseType.micro, color = p.tertiary)
        }
    }
}

/** 24 小时静默时段可视化进度条 */
@Composable
fun QuietScheduleBar(startHour: Int, endHour: Int) {
    val p = LocalPulsePalette.current
    Column(Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            val y = size.height / 2f
            val stroke = 7.dp.toPx()
            drawLine(p.cardMuted, Offset(stroke / 2f, y), Offset(size.width - stroke / 2f, y), stroke, StrokeCap.Round)
            if (startHour == endHour) return@Canvas
            val sx = size.width * startHour / 24f
            val ex = size.width * endHour / 24f
            if (startHour < endHour) {
                drawLine(p.accent, Offset(sx, y), Offset(ex, y), stroke, StrokeCap.Round)
            } else {
                drawLine(p.accent, Offset(sx, y), Offset(size.width - stroke / 2f, y), stroke, StrokeCap.Round)
                drawLine(p.accent, Offset(stroke / 2f, y), Offset(ex, y), stroke, StrokeCap.Round)
            }
            drawCircle(p.card, 5.dp.toPx(), Offset(sx.coerceIn(5.dp.toPx(), size.width - 5.dp.toPx()), y))
            drawCircle(p.accent, 3.2.dp.toPx(), Offset(sx.coerceIn(5.dp.toPx(), size.width - 5.dp.toPx()), y))
            drawCircle(p.card, 5.dp.toPx(), Offset(ex.coerceIn(5.dp.toPx(), size.width - 5.dp.toPx()), y))
            drawCircle(p.accent, 3.2.dp.toPx(), Offset(ex.coerceIn(5.dp.toPx(), size.width - 5.dp.toPx()), y))
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("00:00", style = PulseType.micro, color = p.tertiary)
            Text("06:00", style = PulseType.micro, color = p.tertiary)
            Text("12:00", style = PulseType.micro, color = p.tertiary)
            Text("18:00", style = PulseType.micro, color = p.tertiary)
            Text("24:00", style = PulseType.micro, color = p.tertiary)
        }
    }
}

@Composable
fun BrandMark(sizeDp: Int = 44) {
    val p = LocalPulsePalette.current
    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape((sizeDp * 0.28f).dp))
            .background(p.accentSoft)
            .border(1.dp, p.accent.copy(alpha = 0.25f), RoundedCornerShape((sizeDp * 0.28f).dp)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size((sizeDp * 0.54f).dp)) {
            val w = size.width
            val h = size.height
            val stroke = 2.6.dp.toPx()
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(0f, h * 0.54f)
                lineTo(w * 0.26f, h * 0.54f)
                lineTo(w * 0.40f, h * 0.18f)
                lineTo(w * 0.56f, h * 0.84f)
                lineTo(w * 0.70f, h * 0.46f)
                lineTo(w * 0.80f, h * 0.54f)
                lineTo(w, h * 0.54f)
            }
            drawPath(
                path = path,
                color = p.accent,
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = stroke,
                    cap = StrokeCap.Round,
                    join = androidx.compose.ui.graphics.StrokeJoin.Round
                )
            )
        }
    }
}

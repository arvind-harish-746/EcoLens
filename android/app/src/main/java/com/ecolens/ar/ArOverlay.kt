package com.ecolens.ar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

data class BinVisualStyle(
    val accent: Color,
    val badgeLabel: String,
)

fun styleForBinType(binType: String): BinVisualStyle = when (binType.lowercase()) {
    "blue_dry" -> BinVisualStyle(Color(0xFF3B82F6), "Blue Dry Bin")
    "green_wet" -> BinVisualStyle(Color(0xFF22C55E), "Green Wet Bin")
    "red_hazardous" -> BinVisualStyle(Color(0xFFEF4444), "Red Hazardous")
    "grey_general" -> BinVisualStyle(Color(0xFF94A3B8), "Grey General")
    else -> BinVisualStyle(Color(0xFFF59E0B), "Check Disposal")
}

@Composable
fun ArOverlayLayer(
    items: List<TrackedOverlayItem>,
    analyzedWidth: Int,
    analyzedHeight: Int,
    pinnedCondition: String?,
    onSelectCondition: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expandedId by remember { mutableStateOf<String?>(null) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val viewWidthPx = with(density) { maxWidth.toPx() }
        val viewHeightPx = with(density) { maxHeight.toPx() }
        val topSafePx = with(density) { 88.dp.toPx() }
        val bottomSafePx = with(density) { 112.dp.toPx() }
        val sidePadPx = with(density) { 12.dp.toPx() }
        val cardWidthDp = 248.dp
        val cardWidthPx = with(density) { cardWidthDp.toPx() }

        val mappedItems = items.map { item ->
            item to OverlayGeometry.mapNormalizedBboxToScreen(
                bbox = item.smoothedBbox,
                imageWidth = analyzedWidth,
                imageHeight = analyzedHeight,
                viewWidth = viewWidthPx,
                viewHeight = viewHeightPx,
            )
        }

        // Draw subtle corner reticles so the camera feed stays clear and unobstructed.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 3.dp.toPx()
            for ((item, rect) in mappedItems) {
                if (rect.width < 12f || rect.height < 12f) continue
                val color = styleForBinType(item.recommendation.binType).accent
                val cornerLen = (minOf(rect.width, rect.height) * 0.22f).coerceIn(16f, 44f)

                // Top-left
                drawLine(color, Offset(rect.left, rect.top), Offset(rect.left + cornerLen, rect.top), strokePx, StrokeCap.Round)
                drawLine(color, Offset(rect.left, rect.top), Offset(rect.left, rect.top + cornerLen), strokePx, StrokeCap.Round)
                // Top-right
                drawLine(color, Offset(rect.right, rect.top), Offset(rect.right - cornerLen, rect.top), strokePx, StrokeCap.Round)
                drawLine(color, Offset(rect.right, rect.top), Offset(rect.right, rect.top + cornerLen), strokePx, StrokeCap.Round)
                // Bottom-left
                drawLine(color, Offset(rect.left, rect.bottom), Offset(rect.left + cornerLen, rect.bottom), strokePx, StrokeCap.Round)
                drawLine(color, Offset(rect.left, rect.bottom), Offset(rect.left, rect.bottom - cornerLen), strokePx, StrokeCap.Round)
                // Bottom-right
                drawLine(color, Offset(rect.right, rect.bottom), Offset(rect.right - cornerLen, rect.bottom), strokePx, StrokeCap.Round)
                drawLine(color, Offset(rect.right, rect.bottom), Offset(rect.right, rect.bottom - cornerLen), strokePx, StrokeCap.Round)
            }
        }

        // Anchor a compact translucent AR callout popup near each detected object.
        for ((item, rect) in mappedItems) {
            if (rect.width < 12f || rect.height < 12f) continue
            val isExpanded = expandedId == item.id
            val estimatedCardHeightPx = with(density) { (if (isExpanded) 196.dp else 124.dp).toPx() }
            val gapPx = with(density) { 10.dp.toPx() }

            val rawX = (rect.centerX - cardWidthPx / 2f)
            val clampedX = rawX.coerceIn(sidePadPx, (viewWidthPx - cardWidthPx - sidePadPx).coerceAtLeast(sidePadPx))

            val aboveY = rect.top - estimatedCardHeightPx - gapPx
            val belowY = rect.bottom + gapPx
            val rawY = when {
                aboveY >= topSafePx -> aboveY
                belowY + estimatedCardHeightPx <= viewHeightPx - bottomSafePx -> belowY
                else -> (rect.top + gapPx).coerceIn(
                    topSafePx,
                    (viewHeightPx - estimatedCardHeightPx - bottomSafePx).coerceAtLeast(topSafePx),
                )
            }

            ArPopupCard(
                item = item,
                expanded = isExpanded,
                pinnedCondition = pinnedCondition,
                onToggleExpand = {
                    expandedId = if (isExpanded) null else item.id
                },
                onSelectCondition = onSelectCondition,
                modifier = Modifier
                    .offset { IntOffset(clampedX.roundToInt(), rawY.roundToInt()) }
                    .widthIn(max = cardWidthDp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArPopupCard(
    item: TrackedOverlayItem,
    expanded: Boolean,
    pinnedCondition: String?,
    onToggleExpand: () -> Unit,
    onSelectCondition: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = styleForBinType(item.recommendation.binType)
    val confidencePct = (item.confidence * 100f).roundToInt().coerceIn(0, 100)
    val displayLabel = item.label.replace('_', ' ').replaceFirstChar { it.uppercase() }
    val displayAction = item.recommendation.action.replace('_', ' ').replaceFirstChar { it.uppercase() }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, style.accent.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
            .clickable { onToggleExpand() },
        color = Color(0xCC0F172A),
        shadowElevation = 6.dp,
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(style.accent),
                )
                Text(
                    text = "$displayLabel · $confidencePct%",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = Color(0xFFCBD5E1),
                    modifier = Modifier.size(18.dp),
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(style.accent.copy(alpha = 0.22f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = style.badgeLabel,
                        color = style.accent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                    )
                }
                Text(
                    text = displayAction,
                    color = Color(0xFFE2E8F0),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(5.dp))

            Text(
                text = item.recommendation.instruction,
                color = Color(0xFFF1F5F9),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = if (expanded) 5 else 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (expanded && !item.recommendation.warning.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x33EF4444))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = Color(0xFFFCA5A5),
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = item.recommendation.warning,
                        color = Color(0xFFFEE2E2),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                    )
                }
            }

            if (item.availableConditions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (cond in item.availableConditions) {
                        val selected = item.condition.equals(cond, ignoreCase = true) ||
                            pinnedCondition.equals(cond, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (selected) style.accent else Color(0x3394A3B8),
                                )
                                .clickable {
                                    onSelectCondition(if (selected) null else cond)
                                }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = cond,
                                color = if (selected) Color.White else Color(0xFFE2E8F0),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

package com.warehouse.tsd.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val DockBg = Color(0xFF0F172A)
val DockBorder = Color(0xFF1E293B)
val DockMuted = Color(0xFF94A3B8)
val DockAccent = Color(0xFF10B981)
val OutlineBorderColor = Color(0xFFCBD5E1)
val SubtleSurfaceBg = Color(0xFFF8FAFC)

enum class DockIcon {
    TASKS,
    PLUS,
    SEARCH,
    FILTER,
    MENU,
    BACK,
    CAMERA,
    CHECK,
    PRINT,
    SYNC,
    SETTINGS,
    LOGS,
    TRANSFER,
    UPDATE,
    LOGOUT,
    KEYBOARD,
    GLOBE,
}

/**
 * Единая основная кнопка Dark Industrial (#0F172A, 10dp) — стиль «Начать смену».
 */
@Composable
fun DarkPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 10.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(cornerRadius),
        colors = ButtonDefaults.buttonColors(
            containerColor = DockBg,
            contentColor = Color.White,
            disabledContainerColor = Color(0xFF94A3B8),
            disabledContentColor = Color(0xFFE2E8F0),
        ),
        contentPadding = contentPadding,
        modifier = modifier,
        content = content,
    )
}

/**
 * Единая вторичная кнопка Dark Industrial (белая, рамка 1dp #CBD5E1, 10dp).
 */
@Composable
fun DarkOutlineButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 10.dp,
    borderColor: Color = OutlineBorderColor,
    contentColor: Color = DockBg,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
    content: @Composable RowScope.() -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(cornerRadius),
        border = BorderStroke(1.dp, if (enabled) borderColor else Color(0xFFE2E8F0)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.White,
            contentColor = contentColor,
            disabledContainerColor = Color(0xFFF8FAFC),
            disabledContentColor = Color(0xFF94A3B8),
        ),
        contentPadding = contentPadding,
        modifier = modifier,
        content = content,
    )
}

/**
 * Единый компактный чип фильтра / выбора (8dp, #0F172A активный / #FFFFFF + #CBD5E1 неактивный).
 */
@Composable
fun DarkChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) DockBg else Color.White,
        border = BorderStroke(1.dp, if (selected) DockBg else OutlineBorderColor),
        modifier = modifier,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFF475569),
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}

data class DockAction(
    val icon: DockIcon,
    val label: String,
    val selected: Boolean = false,
    val highlighted: Boolean = false,
    val enabled: Boolean = true,
    val loading: Boolean = false,
    val contentDescription: String? = null,
    val onClick: () -> Unit,
)

data class SheetMenuItem(
    val icon: DockIcon,
    val title: String,
    val subtitle: String? = null,
    val isDanger: Boolean = false,
    val isPrimary: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Тёмный промышленный док (Вариант #2): единая компактная нижняя панель 48dp
 * в цвет верхней шапки (#0F172A) с тонкими монохромными векторными иконками.
 */
@Composable
fun DarkIndustrialDock(
    actions: List<DockAction>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(DockBg)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 1.dp, color = DockBorder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEach { act ->
                val tint = when {
                    !act.enabled -> Color(0xFF475569)
                    act.highlighted -> DockAccent
                    act.selected -> Color.White
                    else -> DockMuted
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(enabled = act.enabled, role = Role.Button, onClick = act.onClick)
                        .semantics { act.contentDescription?.let { contentDescription = it } },
                    contentAlignment = Alignment.Center,
                ) {
                    if (act.selected || act.highlighted) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth(0.55f)
                                .height(2.dp)
                                .background(
                                    color = if (act.highlighted) DockAccent else Color.White,
                                    shape = RoundedCornerShape(bottomStart = 2.dp, bottomEnd = 2.dp),
                                ),
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (act.loading) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = DockAccent, strokeWidth = 2.dp)
                        } else {
                            MinimalVectorIcon(icon = act.icon, color = tint, modifier = Modifier.size(18.dp))
                        }
                        Text(
                            text = act.label,
                            color = tint,
                            fontSize = 10.sp,
                            lineHeight = 11.sp,
                            fontWeight = if (act.selected || act.highlighted) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Тёмная минималистичная шторка меню (ModalBottomSheet) в том же стиле #0F172A.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DarkBottomMenuSheet(
    title: String,
    items: List<SheetMenuItem>,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = DockBg,
        contentColor = Color.White,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .width(34.dp)
                    .height(3.dp)
                    .background(Color(0xFF334155), RoundedCornerShape(99.dp)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Text(
                text = title,
                color = DockMuted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            items.forEachIndexed { idx, item ->
                if (idx > 0) {
                    HorizontalDivider(thickness = 1.dp, color = DockBorder)
                }
                val col = when {
                    item.isDanger -> Color(0xFFF87171)
                    item.isPrimary -> DockAccent
                    else -> Color(0xFFF8FAFC)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onDismiss()
                            item.onClick()
                        }
                        .padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MinimalVectorIcon(icon = item.icon, color = col, modifier = Modifier.size(18.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            color = col,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!item.subtitle.isNullOrBlank()) {
                            Text(
                                text = item.subtitle,
                                color = DockMuted,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/**
 * Тонкие монохромные векторные иконки (1.8dp stroke, единый стиль Lucide).
 */
@Composable
fun MinimalVectorIcon(
    icon: DockIcon,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val materialIcon = when (icon) {
        DockIcon.SYNC -> Icons.Filled.Refresh
        DockIcon.SETTINGS -> Icons.Filled.Settings
        else -> null
    }
    if (materialIcon != null) {
        Icon(materialIcon, contentDescription = null, modifier = modifier, tint = color)
        return
    }
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (size.minDimension * 0.105f).coerceAtLeast(1.6f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (icon) {
            DockIcon.TASKS -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.14f, h * 0.14f),
                    size = Size(w * 0.72f, h * 0.72f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.30f, h * 0.36f), Offset(w * 0.70f, h * 0.36f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.30f, h * 0.52f), Offset(w * 0.70f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.30f, h * 0.68f), Offset(w * 0.54f, h * 0.68f), sw, StrokeCap.Round)
            }
            DockIcon.PLUS -> {
                drawLine(color, Offset(w * 0.5f, h * 0.18f), Offset(w * 0.5f, h * 0.82f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.18f, h * 0.5f), Offset(w * 0.82f, h * 0.5f), sw, StrokeCap.Round)
            }
            DockIcon.SEARCH -> {
                drawCircle(color, radius = w * 0.28f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(color, Offset(w * 0.65f, h * 0.65f), Offset(w * 0.85f, h * 0.85f), sw, StrokeCap.Round)
            }
            DockIcon.FILTER -> {
                drawLine(color, Offset(w * 0.14f, h * 0.26f), Offset(w * 0.86f, h * 0.26f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.26f, h * 0.50f), Offset(w * 0.74f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.39f, h * 0.74f), Offset(w * 0.61f, h * 0.74f), sw, StrokeCap.Round)
            }
            DockIcon.MENU -> {
                drawLine(color, Offset(w * 0.16f, h * 0.28f), Offset(w * 0.84f, h * 0.28f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.16f, h * 0.72f), Offset(w * 0.84f, h * 0.72f), sw, StrokeCap.Round)
            }
            DockIcon.BACK -> {
                drawLine(color, Offset(w * 0.22f, h * 0.50f), Offset(w * 0.82f, h * 0.50f), sw, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(w * 0.46f, h * 0.24f)
                    lineTo(w * 0.20f, h * 0.50f)
                    lineTo(w * 0.46f, h * 0.76f)
                }
                drawPath(p, color, style = stroke)
            }
            DockIcon.CAMERA -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.12f, h * 0.26f),
                    size = Size(w * 0.76f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.34f, h * 0.26f), Offset(w * 0.42f, h * 0.16f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.42f, h * 0.16f), Offset(w * 0.58f, h * 0.16f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.58f, h * 0.16f), Offset(w * 0.66f, h * 0.26f), sw, StrokeCap.Round)
                drawCircle(color, radius = w * 0.15f, center = Offset(w * 0.50f, h * 0.54f), style = stroke)
            }
            DockIcon.CHECK -> {
                val p = Path().apply {
                    moveTo(w * 0.18f, h * 0.52f)
                    lineTo(w * 0.40f, h * 0.74f)
                    lineTo(w * 0.84f, h * 0.26f)
                }
                drawPath(p, color, style = stroke)
            }
            DockIcon.PRINT -> {
                drawRect(color, Offset(w * 0.26f, h * 0.14f), Size(w * 0.48f, h * 0.22f), style = stroke)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.14f, h * 0.36f),
                    size = Size(w * 0.72f, h * 0.34f),
                    cornerRadius = CornerRadius(w * 0.09f, w * 0.09f),
                    style = stroke,
                )
                drawRect(color, Offset(w * 0.28f, h * 0.58f), Size(w * 0.44f, h * 0.28f), style = stroke)
            }
            DockIcon.SYNC, DockIcon.SETTINGS -> Unit
            DockIcon.LOGS -> {
                drawLine(color, Offset(w * 0.16f, h * 0.26f), Offset(w * 0.84f, h * 0.26f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.16f, h * 0.74f), Offset(w * 0.56f, h * 0.74f), sw, StrokeCap.Round)
            }
            DockIcon.TRANSFER -> {
                drawLine(color, Offset(w * 0.20f, h * 0.34f), Offset(w * 0.80f, h * 0.34f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.64f, h * 0.18f), Offset(w * 0.80f, h * 0.34f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.80f, h * 0.66f), Offset(w * 0.20f, h * 0.66f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.36f, h * 0.82f), Offset(w * 0.20f, h * 0.66f), sw, StrokeCap.Round)
            }
            DockIcon.UPDATE -> {
                drawLine(color, Offset(w * 0.50f, h * 0.16f), Offset(w * 0.50f, h * 0.66f), sw, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(w * 0.30f, h * 0.48f)
                    lineTo(w * 0.50f, h * 0.68f)
                    lineTo(w * 0.70f, h * 0.48f)
                }
                drawPath(p, color, style = stroke)
                drawLine(color, Offset(w * 0.18f, h * 0.84f), Offset(w * 0.82f, h * 0.84f), sw, StrokeCap.Round)
            }
            DockIcon.LOGOUT -> {
                val p = Path().apply {
                    moveTo(w * 0.46f, h * 0.18f)
                    lineTo(w * 0.20f, h * 0.18f)
                    lineTo(w * 0.20f, h * 0.82f)
                    lineTo(w * 0.46f, h * 0.82f)
                }
                drawPath(p, color, style = stroke)
                drawLine(color, Offset(w * 0.42f, h * 0.50f), Offset(w * 0.82f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.66f, h * 0.34f), Offset(w * 0.82f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.66f, h * 0.66f), Offset(w * 0.82f, h * 0.50f), sw, StrokeCap.Round)
            }
            DockIcon.KEYBOARD -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.10f, h * 0.24f),
                    size = Size(w * 0.80f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke,
                )
                // Верхний ряд клавиш (точки)
                drawLine(color, Offset(w * 0.26f, h * 0.42f), Offset(w * 0.28f, h * 0.42f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.42f, h * 0.42f), Offset(w * 0.44f, h * 0.42f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.58f, h * 0.42f), Offset(w * 0.60f, h * 0.42f), sw, StrokeCap.Round)
                drawLine(color, Offset(w * 0.74f, h * 0.42f), Offset(w * 0.76f, h * 0.42f), sw, StrokeCap.Round)
                // Пробел снизу
                drawLine(color, Offset(w * 0.32f, h * 0.60f), Offset(w * 0.68f, h * 0.60f), sw, StrokeCap.Round)
            }
            DockIcon.GLOBE -> {
                drawCircle(color, radius = w * 0.36f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(color, Offset(w * 0.14f, h * 0.50f), Offset(w * 0.86f, h * 0.50f), sw, StrokeCap.Round)
                drawOval(
                    color = color,
                    topLeft = Offset(w * 0.32f, h * 0.14f),
                    size = Size(w * 0.36f, h * 0.72f),
                    style = stroke,
                )
            }
        }
    }
}

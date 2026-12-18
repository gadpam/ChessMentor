// presentation/ui/components/CommonUI.kt
package com.example.chessmentor.presentation.ui.components

import com.example.chessmentor.R
import com.example.chessmentor.domain.entity.ChessColor
import com.example.chessmentor.presentation.ui.components.theme.LocalChessPalette
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Унифицированное пустое состояние для экранов без данных. */
@Composable
fun EmptyState(
    icon: ImageVector? = Icons.Default.Info,
    title: String,
    subtitle: String? = null,
    onAction: (() -> Unit)? = null,
    actionLabel: String? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalChessPalette.current
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(CircleShape)
                .background(palette.accentBackground),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon ?: Icons.Default.Info,
                contentDescription = null,
                tint = palette.positive,
                modifier = Modifier.size(32.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 32.dp)
        )

        subtitle?.let {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 48.dp)
            )
        }

        if (onAction != null && actionLabel != null) {
            Spacer(modifier = Modifier.height(24.dp))
            FilledTonalButton(
                onClick = onAction,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 48.dp)
            ) {
                Text(actionLabel)
            }
        }
    }
}

/** Унифицированная карточка сообщения (ошибка / информация / успех). */
@Composable
fun MessageCard(
    type: MessageType,
    title: String,
    message: String?,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalChessPalette.current
    val (color, icon) = when (type) {
        MessageType.Error -> palette.negative to Icons.Default.ErrorOutline
        MessageType.Success -> palette.positive to Icons.Default.CheckCircle
        MessageType.Warning -> palette.caution to Icons.Default.Warning
        MessageType.Info -> palette.insight to Icons.Default.Info
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.10f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = color,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = color
                    )
                }
                onDismiss?.let {
                    IconButton(
                        onClick = it,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_mentor_close),
                            contentDescription = "Закрыть",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            message?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                    lineHeight = 18.sp
                )
            }
        }
    }
}

enum class MessageType { Error, Success, Warning, Info }

/** Скелетон-заглушка для контента, который загружается. */
@Composable
fun SkeletonBox(
    height: Dp = 16.dp,
    width: Dp = Dp.Unspecified,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(height)
            .width(width)
            .clip(RoundedCornerShape(6.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    )
                )
            )
    )
}

/** Скелетон для списка карточек (партий, задач, статистики). */
@Composable
fun ListSkeleton(
    itemCount: Int = 3,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        repeat(itemCount) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SkeletonBox(height = 20.dp, width = 200.dp)
                    Spacer(modifier = Modifier.height(4.dp))
                    SkeletonBox(height = 14.dp, width = 120.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SkeletonBox(height = 14.dp, width = 80.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        SkeletonBox(height = 14.dp, width = 60.dp)
                    }
                }
            }
        }
    }
}

/** Основное действие пустого состояния. */
@Composable
fun BrandButton(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.small
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

/** Компактное пустое состояние с понятным следующим действием. */
@Composable
fun BrandEmptyState(
    icon: ImageVector? = null,
    painter: Painter? = null,
    title: String,
    subtitle: String? = null,
    onAction: (() -> Unit)? = null,
    actionLabel: String? = null,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().then(modifier)) {
        // Элемент может находиться как в LazyColumn, так и занимать весь экран.
        // Прокручивать его самостоятельно можно только при ограниченной высоте.
        val scrollModifier = if (constraints.hasBoundedHeight) {
            Modifier.fillMaxHeight().verticalScroll(rememberScrollState())
        } else Modifier
        Column(
            modifier = Modifier.fillMaxWidth().then(scrollModifier).padding(vertical = 24.dp, horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            when {
                painter != null -> Image(painter, contentDescription = null, modifier = Modifier.size(48.dp))
                icon != null -> Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
                else -> Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
            subtitle?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            if (onAction != null && actionLabel != null) {
                Spacer(Modifier.height(16.dp))
                BrandButton(onClick = onAction, label = actionLabel,
                    modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth())
            }
        }
    }
}

/** Круглый шахматный медальон с фигурой короля — вместо квадратов, похожих на чекбоксы. */
@Composable
fun ChessSideBadge(
    color: ChessColor,
    size: Dp = 22.dp,
    semanticsDescription: String? = null,
    modifier: Modifier = Modifier
) {
    val bgColor = if (color == ChessColor.WHITE) Color(0xFFF3F5EE) else Color(0xFFD6DDD0)
    val iconRes = if (color == ChessColor.WHITE) R.drawable.ic_king_white else R.drawable.ic_king_black
    Surface(
        shape = CircleShape,
        color = bgColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
        modifier = modifier.size(size)
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = semanticsDescription,
            modifier = Modifier
                .fillMaxSize()
                .padding((size * 0.14f).coerceAtLeast(2.dp))
        )
    }
}

/** Читаемая плашка стороны игрока (для шапки сводки партии). */
@Composable
fun ChessSidePill(
    color: ChessColor,
    semanticsDescription: String = if (color == ChessColor.WHITE) "Вы играли белыми" else "Вы играли чёрными",
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = semanticsDescription
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ChessSideBadge(
                color = color,
                size = 20.dp,
                semanticsDescription = null
            )
            Text(
                text = if (color == ChessColor.WHITE) "Белые" else "Чёрные",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

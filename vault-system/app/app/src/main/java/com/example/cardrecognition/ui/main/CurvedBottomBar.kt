package com.example.cardrecognition.ui.main

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.cardrecognition.ui.theme.BrandAccent
import com.example.cardrecognition.ui.theme.BrandGray
import com.example.cardrecognition.ui.theme.BrandGrayLight
import kotlin.math.roundToInt

data class BottomNavTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val BarColor = BrandGray
private val ActiveCircleAccent = BrandAccent
private val InactiveTint = BrandGrayLight


@Composable
fun CurvedBottomBar(
    tabs: List<BottomNavTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    barColor: Color = Color(0xCC66545F),
    activeTint: Color = Color(0xFF65C9D1),
    inactiveTint: Color = Color(0xFFBDB4BC)
) {
    if (tabs.isEmpty()) return

    val currentIndex = selectedIndex.coerceIn(0, tabs.lastIndex)

    // 1. Kích thước Bottom Bar
    val barHeight = 72.dp
    val topHeadroom = 24.dp
    val totalHeight = barHeight + topHeadroom

    val circleSize = 52.dp
    val cornerRadius = 20.dp
    val notchHalfWidth = 40.dp
    val notchDepth = 28.dp

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeight)
    ) {
        val density = LocalDensity.current

        val widthPx = with(density) {
            maxWidth.toPx()
        }

        val totalHeightPx = with(density) {
            totalHeight.toPx()
        }

        val topOffsetPx = with(density) {
            topHeadroom.toPx()
        }

        val cornerRadiusPx = with(density) {
            cornerRadius.toPx()
        }

        val notchHalfWidthPx = with(density) {
            notchHalfWidth.toPx()
        }

        val notchDepthPx = with(density) {
            notchDepth.toPx()
        }

        val circleSizePx = with(density) {
            circleSize.toPx()
        }

        // 2. Tính vị trí trung tâm của tab đang chọn
        val targetFraction = (currentIndex + 0.5f) / tabs.size

        val animatedCenterX by animateFloatAsState(
            targetValue = widthPx * targetFraction,
            animationSpec = spring(
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "NotchPosition"
        )

        // 3. Vẽ nền Bottom Bar và phần notch
        Canvas(
            modifier = Modifier.fillMaxSize()
        ) {
            val centerX = animatedCenterX

            val notchLeft = (centerX - notchHalfWidthPx)
                .coerceAtLeast(cornerRadiusPx)

            val notchRight = (centerX + notchHalfWidthPx)
                .coerceAtMost(size.width - cornerRadiusPx)

            val leftSpan = centerX - notchLeft
            val rightSpan = notchRight - centerX

            val path = Path().apply {

                // Cạnh trái
                moveTo(0f, totalHeightPx)

                lineTo(
                    0f,
                    topOffsetPx + cornerRadiusPx
                )

                // Bo góc trên trái
                quadraticTo(
                    0f,
                    topOffsetPx,
                    cornerRadiusPx,
                    topOffsetPx
                )

                // Cạnh ngang trái
                lineTo(
                    notchLeft,
                    topOffsetPx
                )

                // Đường cong lõm bên trái
                cubicTo(
                    notchLeft + leftSpan * 0.48f,
                    topOffsetPx,

                    centerX - leftSpan * 0.42f,
                    topOffsetPx + notchDepthPx,

                    centerX,
                    topOffsetPx + notchDepthPx
                )

                // Đường cong lõm bên phải
                cubicTo(
                    centerX + rightSpan * 0.42f,
                    topOffsetPx + notchDepthPx,

                    notchRight - rightSpan * 0.48f,
                    topOffsetPx,

                    notchRight,
                    topOffsetPx
                )

                // Cạnh ngang phải
                lineTo(
                    size.width - cornerRadiusPx,
                    topOffsetPx
                )

                // Bo góc trên phải
                quadraticTo(
                    size.width,
                    topOffsetPx,
                    size.width,
                    topOffsetPx + cornerRadiusPx
                )

                // Cạnh phải và đáy
                lineTo(
                    size.width,
                    totalHeightPx
                )

                close()
            }

            drawPath(
                path = path,
                color = barColor
            )
        }

        // 4. Danh sách tab
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .align(Alignment.BottomCenter),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEachIndexed { index, tab ->

                val selected = index == currentIndex

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember {
                                MutableInteractionSource()
                            },
                            indication = null
                        ) {
                            onSelect(index)
                        }
                        .padding(
                            top = if (selected) 28.dp else 0.dp,
                            bottom = 4.dp
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {

                    // Icon chỉ hiển thị ở tab chưa chọn
                    if (!selected) {
                        Icon(
                            imageVector = tab.unselectedIcon,
                            contentDescription = tab.label,
                            tint = inactiveTint,
                            modifier = Modifier.size(24.dp)
                        )

                        Spacer(
                            modifier = Modifier.height(4.dp)
                        )
                    }

                    // Nhãn tab
                    Text(
                        text = tab.label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) {
                            FontWeight.SemiBold
                        } else {
                            FontWeight.Normal
                        },
                        color = if (selected) {
                            Color.White
                        } else {
                            inactiveTint
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 5. Nút tròn nổi di chuyển theo tab
        val circleOffsetX = (
                animatedCenterX - circleSizePx / 2f
                ).roundToInt()

        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = circleOffsetX,
                        y = 0
                    )
                }
                .size(circleSize)
                .shadow(
                    elevation = 6.dp,
                    shape = CircleShape,
                    clip = false
                )
                .clip(CircleShape)
                .background(Color.White),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = tabs[currentIndex].selectedIcon,
                contentDescription = tabs[currentIndex].label,
                tint = activeTint,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

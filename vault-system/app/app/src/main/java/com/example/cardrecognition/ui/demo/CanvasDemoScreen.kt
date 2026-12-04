package com.example.cardrecognition.ui.demo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun CanvasDemoScreen() {
    var showGuides by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Mô phỏng Canvas quadraticTo",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(8.dp)
                        )
                        .padding(8.dp)
                ) {
                    Canvas(modifier = Modifier.size(300.dp, 150.dp)) {
                        if (showGuides) {
                            val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                            // Đường dẫn từ điểm đầu -> điểm kéo -> điểm cuối
                            drawLine(
                                color = Color.Gray.copy(alpha = 0.6f),
                                start = Offset(0f, size.height / 2),
                                end = Offset(size.width / 2, 0f),
                                strokeWidth = 3f,
                                pathEffect = dash
                            )
                            drawLine(
                                color = Color.Gray.copy(alpha = 0.6f),
                                start = Offset(size.width / 2, 0f),
                                end = Offset(size.width, size.height / 2),
                                strokeWidth = 3f,
                                pathEffect = dash
                            )
                            // Đường ngang giữa chiều cao (y = height / 2)
                            drawLine(
                                color = Color.LightGray,
                                start = Offset(0f, size.height / 2),
                                end = Offset(size.width, size.height / 2),
                                strokeWidth = 2f,
                                pathEffect = dash
                            )
                        }

                        val path = Path().apply {
                            // 1. Đặt bút tại cạnh trái, ở giữa chiều cao
                            moveTo(0f, size.height / 2)

                            // 2. Vẽ đường cong vòm lên trên và kết thúc ở cạnh phải
                            quadraticTo(
                                x1 = size.width / 2,  // Điểm kéo nằm chính giữa theo chiều ngang
                                y1 = 0f,              // Kéo sát lên mép trên cùng
                                x2 = size.width,      // Kết thúc ở mép phải
                                y2 = size.height / 2  // Ngang bằng độ cao ban đầu
                            )
                        }

                        drawPath(
                            path = path,
                            color = Color.Blue,
                            style = Stroke(width = 8f)
                        )

                        if (showGuides) {
                            // Điểm đầu (0, h/2) & điểm cuối (w, h/2)
                            drawCircle(Color(0xFF2E7D32), radius = 10f, center = Offset(0f, size.height / 2))
                            drawCircle(Color(0xFF2E7D32), radius = 10f, center = Offset(size.width, size.height / 2))
                            // Điểm kéo control point (w/2, 0)
                            drawCircle(Color.Red, radius = 11f, center = Offset(size.width / 2, 0f))
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Hiện đường gióng & điểm kéo", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = showGuides, onCheckedChange = { showGuides = it })
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Chú thích toạ độ (300dp × 150dp):", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text("• Chấm xanh lá trái: moveTo(0, height / 2)", style = MaterialTheme.typography.bodySmall)
                Text("• Chấm đỏ trên cùng: điểm kéo (x1 = width / 2, y1 = 0)", style = MaterialTheme.typography.bodySmall)
                Text("• Chấm xanh lá phải: điểm cuối (x2 = width, y2 = height / 2)", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Đường cong Bezier bậc 2 bị điểm đỏ kéo vòm lên trên nhưng không chạm tới điểm đỏ mà đi sát xuống điểm đỉnh giữa.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

package com.edgenode.diag

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DiagScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isRunning by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("点击下方按钮，5 秒看懂当前代理节点好不好用") }
    var report by remember { mutableStateOf<DiagEngine.FullDiagReport?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.NetworkCheck, contentDescription = null, tint = Color.White)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("代理体验诊断", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF0D47A1),
                    titleContentColor = Color.White
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = {
                    if (isRunning) return@Button
                    isRunning = true
                    scope.launch {
                        try {
                            report = DiagEngine.runFullDiagnosis(context) { st ->
                                progressText = st
                            }
                            progressText = "诊断完成"
                        } catch (e: Exception) {
                            progressText = "诊断异常：${e.message}"
                        } finally {
                            isRunning = false
                        }
                    }
                },
                enabled = !isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0))
            ) {
                if (isRunning) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("诊断中...", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("测一下当前代理", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }

            Text(
                text = progressText,
                fontSize = 12.sp,
                color = Color(0xFF546E7A)
            )

            report?.let { r ->
                // 防呆警告条
                if (r.exitInfo.warningMessage.isNotEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFE65100))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = r.exitInfo.warningMessage,
                                fontSize = 12.sp,
                                color = Color(0xFFBF360C),
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // 卡片 1：落地与 WARP
                ExitInfoCard(r.exitInfo)

                // 卡片 2：四大常用站绿黄红灯
                SitesLampCard(r.siteResults)

                // 卡片 3：代理真实 Mbps 与流畅度评级
                BandwidthCard(r.bandwidth)
            }
        }
    }
}

@Composable
private fun ExitInfoCard(exit: DiagEngine.ExitInfo) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Public, contentDescription = null, tint = Color(0xFF1565C0), modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("1. 落地出口与 WARP 状态", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
            Divider(color = Color(0xFFEEEEEE))
            InfoRow("代理通道", if (exit.vpnActive) "VPN 已激活" else "未检测到 VPN")
            InfoRow("出口 IP", exit.ip.ifEmpty { "未知" }, mono = true)
            InfoRow("落地地区 / Colo", "${exit.country.ifEmpty { "-" }} / ${exit.colo.ifEmpty { "-" }}")
            val warpLabel = when (exit.warpStatus) {
                "on" -> "已开启 (WARP)"
                "plus" -> "已开启 (WARP+)"
                else -> "未开启 (${exit.warpStatus})"
            }
            InfoRow("Cloudflare WARP", warpLabel)
        }
    }
}

@Composable
private fun SitesLampCard(sites: List<DiagEngine.SiteProbeResult>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.NetworkCheck, contentDescription = null, tint = Color(0xFF2E7D32), modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("2. 四大常用站点连通与 TTFB", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
            Divider(color = Color(0xFFEEEEEE))
            sites.forEach { site ->
                val dotColor = when (site.level) {
                    DiagEngine.LampLevel.GREEN -> Color(0xFF2E7D32)
                    DiagEngine.LampLevel.YELLOW -> Color(0xFFF9A825)
                    DiagEngine.LampLevel.RED -> Color(0xFFC62828)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(site.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    Text(
                        text = site.note,
                        fontSize = 13.sp,
                        color = dotColor,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun BandwidthCard(bw: DiagEngine.BandwidthResult) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD)),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Speed, contentDescription = null, tint = Color(0xFF0D47A1), modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("3. 代理真实下载带宽与评级", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF0D47A1))
            }
            Divider(color = Color(0xFFBBDEFB))
            Text(
                text = bw.ratingTitle,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF0D47A1)
            )
            Text(text = bw.ratingDetail, fontSize = 12.sp, color = Color(0xFF37474F))
            Spacer(modifier = Modifier.height(2.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("500KB 突发: ${bw.speed500kMbps} Mbps", fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace)
                Text("5MB 稳态: ${bw.speed5mMbps} Mbps", fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = Color(0xFF1565C0))
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, mono: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 13.sp, color = Color(0xFF607D8B))
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default
        )
    }
}

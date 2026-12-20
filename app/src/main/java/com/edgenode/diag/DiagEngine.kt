package com.edgenode.diag

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.round

object DiagEngine {

    enum class LampLevel { GREEN, YELLOW, RED }

    data class ExitInfo(
        val ok: Boolean,
        val vpnActive: Boolean,
        val ip: String = "",
        val country: String = "",
        val colo: String = "",
        val warpStatus: String = "off",
        val warningMessage: String = ""
    )

    data class SiteProbeResult(
        val name: String,
        val ok: Boolean,
        val httpCode: Int = 0,
        val ttfbMs: Double = -1.0,
        val level: LampLevel = LampLevel.RED,
        val note: String = ""
    )

    data class BandwidthResult(
        val speed500kMbps: Double = 0.0,
        val speed5mMbps: Double = 0.0,
        val ratingTitle: String = "未测试",
        val ratingDetail: String = ""
    )

    data class FullDiagReport(
        val exitInfo: ExitInfo,
        val siteResults: List<SiteProbeResult>,
        val bandwidth: BandwidthResult,
        val timestampMs: Long = System.currentTimeMillis()
    )

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun isVpnActive(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun probeExitAndWarp(context: Context): ExitInfo = withContext(Dispatchers.IO) {
        val vpnOn = isVpnActive(context)
        try {
            val req = Request.Builder()
                .url("https://speed.cloudflare.com/cdn-cgi/trace")
                .header("User-Agent", "EdgeNodeDiag/1.0")
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext ExitInfo(
                    ok = false,
                    vpnActive = vpnOn,
                    warningMessage = "出口探测失败 (HTTP ${resp.code})"
                )
                resp.body?.string().orEmpty()
            }
            val map = body.lines()
                .filter { "=" in it }
                .associate {
                    it.substringBefore("=").trim() to it.substringAfter("=").trim()
                }
            val ip = map["ip"].orEmpty()
            val loc = map["loc"].orEmpty().uppercase(Locale.US)
            val colo = map["colo"].orEmpty().uppercase(Locale.US)
            val traceWarp = map["warp"].orEmpty().lowercase(Locale.US).ifEmpty { "off" }

            // 与 PC 端对齐：源站分流下 speed.cloudflare.com 可能直出非 WARP，需再查 ip-api.com 校验真实 WARP 分流出口
            val warp = if (traceWarp == "on" || traceWarp == "plus") {
                traceWarp
            } else {
                probeWarpViaIpApi() ?: traceWarp
            }

            val warning = when {
                !vpnOn && loc == "CN" -> "未检测到 VPN 且出口为国内 (CN)，请开启 FlClash 代理后再测"
                !vpnOn -> "未检测到系统 VPN 接口，若未开启代理则数据为直连结果"
                loc == "CN" -> "VPN 已开启但出口仍为 CN，请检查 FlClash 规则（勿将本应用加入绕过列表）"
                else -> ""
            }
            ExitInfo(
                ok = true,
                vpnActive = vpnOn,
                ip = ip,
                country = loc,
                colo = colo,
                warpStatus = warp,
                warningMessage = warning
            )
        } catch (e: Exception) {
            ExitInfo(
                ok = false,
                vpnActive = vpnOn,
                warningMessage = "出口探测异常：${e.message ?: "超时"}（请检查 FlClash 节点是否可用）"
            )
        }
    }

    private fun probeWarpViaIpApi(): String? {
        return try {
            val req = Request.Builder()
                .url("http://ip-api.com/json/?fields=query,countryCode,org")
                .header("User-Agent", "curl/8.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val json = org.json.JSONObject(raw)
                val queryIp = json.optString("query", "").trim()
                val org = json.optString("org", "")
                val isWarp = org.contains("WARP", ignoreCase = true) ||
                    queryIp.startsWith("104.28.") ||
                    queryIp.startsWith("2a09:bac")
                if (isWarp) "on" else "off"
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun probeCoreSites(): List<SiteProbeResult> = withContext(Dispatchers.IO) {
        val targets = listOf(
            "Google" to "https://www.google.com/generate_204",
            "YouTube" to "https://www.youtube.com/generate_204",
            "ChatGPT" to "https://chatgpt.com/favicon.ico",
            "Gemini" to "https://gemini.google.com/"
        )
        coroutineScope {
            targets.map { (name, url) ->
                async {
                    probeOneSite(name, url)
                }
            }.awaitAll()
        }
    }

    private fun probeOneSite(name: String, url: String): SiteProbeResult {
        return try {
            val t0 = System.nanoTime()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val ttfb = round(((System.nanoTime() - t0) / 1_000_000.0) * 10.0) / 10.0
                val code = resp.code
                val reachable = code in 200..399
                val level = when {
                    reachable && ttfb <= 800.0 -> LampLevel.GREEN
                    reachable || code == 403 -> LampLevel.YELLOW
                    else -> LampLevel.RED
                }
                val note = when {
                    reachable -> "${ttfb.toInt()} ms"
                    code == 403 -> "HTTP 403 (受限/质询 · ${ttfb.toInt()}ms)"
                    else -> "HTTP $code"
                }
                SiteProbeResult(
                    name = name,
                    ok = reachable,
                    httpCode = code,
                    ttfbMs = ttfb,
                    level = level,
                    note = note
                )
            }
        } catch (e: Exception) {
            SiteProbeResult(
                name = name,
                ok = false,
                level = LampLevel.RED,
                note = "超时/不可达"
            )
        }
    }

    private fun downloadBytes(bytes: Int): Pair<Double, String> {
        return try {
            val req = Request.Builder()
                .url("https://speed.cloudflare.com/__down?bytes=$bytes")
                .header("User-Agent", "EdgeNodeDiag/1.0")
                .header("Connection", "close")
                .build()
            val t0 = System.nanoTime()
            var total = 0L
            downloadClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return 0.0 to "HTTP ${resp.code}"
                val stream = resp.body?.byteStream() ?: return 0.0 to "空响应体"
                val buf = ByteArray(32768)
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    total += n
                }
            }
            val dt = max(0.05, (System.nanoTime() - t0) / 1_000_000_000.0)
            if (total < bytes / 4) 0.0 to "数据不完整 ($total/$bytes B)"
            else round(((total * 8.0) / (dt * 1_000_000.0)) * 100.0) / 100.0 to "ok"
        } catch (e: Exception) {
            0.0 to (e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun runBandwidthTest(onProgress: (String) -> Unit): BandwidthResult = withContext(Dispatchers.IO) {
        onProgress("正在测代理 500KB 突发带宽...")
        val (s500k, err500k) = downloadBytes(500_000)

        onProgress("正在测代理 5MB 稳态带宽...")
        val (s5m, err5m) = downloadBytes(5_000_000)

        val effective = if (s5m > 0.0) s5m else s500k
        val errNote = listOfNotNull(
            if (s500k <= 0.0) "500K: $err500k" else null,
            if (s5m <= 0.0) "5M: $err5m" else null
        ).joinToString("; ")
        val (title, detail) = when {
            effective >= 15.0 -> "极佳 · 4K 秒开 / AI 流畅" to "代理全链路带宽充沛，适合 4K 视频与大文件加载"
            effective >= 5.0 -> "良好 · 1080P 流畅 / 网页秒开" to "日常刷流媒体、AI 对话与网页浏览体验顺畅"
            effective >= 1.5 -> "一般 · 网页与图文可用" to "聊天与图文正常，高清视频可能需缓冲"
            effective > 0.0 -> "偏慢 · 建议切换节点" to "全链路回源带宽较低${if (errNote.isNotEmpty()) " ($errNote)" else ""}，建议在 FlClash 切换其他节点"
            else -> "失败 · 代理下载中断" to "无法从测速端点拉取数据 ($errNote)"
        }
        BandwidthResult(
            speed500kMbps = s500k,
            speed5mMbps = s5m,
            ratingTitle = title,
            ratingDetail = detail
        )
    }

    suspend fun runFullDiagnosis(context: Context, onProgress: (String) -> Unit): FullDiagReport {
        onProgress("1/3 正在识别当前代理落地与 WARP 状态...")
        val exitInfo = probeExitAndWarp(context)

        onProgress("2/3 正在并发探测 Google / YouTube / ChatGPT / Gemini...")
        val sites = probeCoreSites()

        onProgress("3/3 正在实测 500KB + 5MB 代理真实下载带宽...")
        val bw = runBandwidthTest(onProgress)

        return FullDiagReport(
            exitInfo = exitInfo,
            siteResults = sites,
            bandwidth = bw
        )
    }
}

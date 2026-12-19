package com.hermes.mobile.feature.setup

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hermes.mobile.runtime.EngineState
import com.hermes.mobile.runtime.ProotBootstrap
import com.hermes.mobile.runtime.RootfsBundle
import com.hermes.mobile.ui.components.CardTitle
import com.hermes.mobile.ui.components.HermesBrandHeader
import com.hermes.mobile.ui.components.HermesCard
import com.hermes.mobile.ui.components.HermesPrimaryButton
import com.hermes.mobile.ui.theme.HermesColors
import com.hermes.mobile.ui.theme.chromeStyle
import kotlinx.coroutines.delay

/** 实时输出面板显示的最近行数。 */
private const val VISIBLE_LOG_LINES = 6

@Composable
fun SetupScreen(
    onReady: () -> Unit,
    reinstall: Boolean = false,
    viewModel: SetupViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    // 重装入口进来时引擎本来就是「已就绪」，不能立刻跳回首页，否则按钮永远点不到
    var started by remember { mutableStateOf(false) }
    val bundled = remember { RootfsBundle.available() }

    // 安装期间持续刷新时钟，已用时间和预计剩余才会走动
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.isBusy) {
        while (state.isBusy) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }

    LaunchedEffect(state.stage, started) {
        if (state.isReady && (!reinstall || started)) onReady()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HermesColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 26.dp),
    ) {
        HermesBrandHeader()

        Spacer(Modifier.height(28.dp))
        Text(
            text = if (reinstall) "重新准备运行环境" else "准备运行环境",
            style = chromeStyle(23.sp, tracking = 0.0),
            color = HermesColors.TextPrimary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (reinstall) "重新解包内置 Agent，建议保持前台运行。" else "首次使用需解包内置环境，建议保持前台运行。",
            style = MaterialTheme.typography.bodyMedium,
            color = HermesColors.TextSecondary,
        )

        Spacer(Modifier.height(22.dp))
        StatusCard(state = state, now = now)

        // 只有失败时才展开输出：安装过程中的原始日志对用户是噪音，卡住或失败时才是线索
        if (state.isFailed && state.logs.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            LiveOutput(state.logs)
        }

        Spacer(Modifier.height(24.dp))
        HermesPrimaryButton(
            text = when {
                state.isBusy -> if (reinstall) "重装中…" else "安装中…"
                reinstall -> "重新安装 Agent"
                state.isReady -> "已完成"
                state.isFailed -> "重试安装"
                else -> "开始安装"
            },
            onClick = {
                started = true
                if (reinstall) viewModel.reinstall() else viewModel.install()
            },
            enabled = !state.isBusy,
            modifier = Modifier.fillMaxWidth(),
        )

        // 安装包缺少内置镜像时无法完成安装，直接说清楚原因
        if (!bundled && !reinstall) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "这个安装包缺少内置运行环境（${ProotBootstrap.abi()}），" +
                    "请重新下载完整的 ${com.hermes.mobile.AppTier.name} 安装包。",
                style = MaterialTheme.typography.bodySmall,
                color = HermesColors.TextTertiary,
            )
        }
    }
}

/** 状态主卡片：标题、进度条、百分比与耗时。 */
@Composable
private fun StatusCard(state: EngineState, now: Long) {
    val progress = state.progress
    val animated by animateFloatAsState(
        targetValue = progress ?: 0f,
        animationSpec = tween(300),
        label = "extract-progress",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HermesColors.Card, RoundedCornerShape(14.dp))
            .border(1.dp, HermesColors.Border, RoundedCornerShape(14.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(state)
            Spacer(Modifier.width(10.dp))
            Text(
                text = state.title.ifBlank { "等待开始" },
                style = chromeStyle(14.sp),
                color = HermesColors.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (progress != null) {
                Text(
                    text = "${(progress * 100).toInt()}%",
                    style = chromeStyle(14.sp),
                    color = HermesColors.Brand,
                )
            }
        }

        if (state.isBusy) {
            Spacer(Modifier.height(14.dp))
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { animated },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = HermesColors.Brand,
                    trackColor = HermesColors.Muted,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = HermesColors.Brand,
                    trackColor = HermesColors.Muted,
                )
            }
            Spacer(Modifier.height(10.dp))
            ProgressMeta(state = state, now = now)
        } else if (state.detail.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = state.detail,
                style = MaterialTheme.typography.bodySmall,
                color = HermesColors.TextTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusDot(state: EngineState) {
    val color = when {
        state.isFailed -> HermesColors.Destructive
        state.isReady -> HermesColors.Success
        state.isBusy -> HermesColors.Brand
        else -> HermesColors.TextTertiary
    }
    Box(
        modifier = Modifier
            .size(8.dp)
            .background(color, CircleShape),
    )
}

/** 百分比、已用时间、预计剩余。 */
@Composable
private fun ProgressMeta(state: EngineState, now: Long) {
    val elapsed = (now - state.startedAt).coerceAtLeast(0L)
    val progress = state.progress
    val remaining = if (progress != null && progress > 0.02f && progress < 0.999f) {
        (elapsed * (1f - progress) / progress).toLong()
    } else {
        null
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = buildString {
                append("已用 ")
                append(formatDuration(elapsed))
                if (remaining != null) {
                    append(" · 预计剩余 ")
                    append(formatDuration(remaining))
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = HermesColors.TextTertiary,
        )
        Text(
            text = "安装中",
            style = MaterialTheme.typography.bodySmall,
            color = HermesColors.TextTertiary,
        )
    }
}

/** 容器输出尾部：安装卡住或失败时，这里就是最直接的线索。 */
@Composable
private fun LiveOutput(logs: List<String>) {
    HermesCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp),
    ) {
        CardTitle("实时输出")
        Spacer(Modifier.height(8.dp))
        Column(modifier = Modifier.heightIn(max = 132.dp)) {
            logs.takeLast(VISIBLE_LOG_LINES).forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = HermesColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun formatDuration(millis: Long): String {
    val totalSeconds = millis / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}

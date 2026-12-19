package com.hermes.mobile.feature.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import com.hermes.mobile.runtime.EngineRuntime
import com.hermes.mobile.runtime.RuntimeLogger
import com.hermes.mobile.ui.components.PageHeader
import com.hermes.mobile.ui.theme.HermesColors
import com.hermes.mobile.ui.theme.MonoFamily

@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val lines by RuntimeLogger.lines.collectAsState()
    val listState = rememberLazyListState()
    val context = LocalContext.current

    // 新日志进来时自动跟到底部，排查启动问题时不用手动翻
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HermesColors.Background),
    ) {
        PageHeader(title = "日志（${lines.size} 行）") {
            IconButton(onClick = {
                EngineRuntime.ensureDependencies()
                Toast.makeText(context, "已开始补装运行依赖，过程见下方日志", Toast.LENGTH_SHORT).show()
            }) {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = "补装依赖",
                    tint = HermesColors.Brand,
                )
            }
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = HermesColors.TextSecondary,
                )
            }
            IconButton(onClick = RuntimeLogger::clear) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "清空",
                    tint = HermesColors.TextSecondary,
                )
            }
        }

        if (lines.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "暂无日志",
                    style = MaterialTheme.typography.bodyMedium,
                    color = HermesColors.TextTertiary,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(lines) { line ->
                    Text(
                        text = line,
                        fontFamily = MonoFamily,
                        fontSize = 12.sp,
                        color = HermesColors.TextSecondary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

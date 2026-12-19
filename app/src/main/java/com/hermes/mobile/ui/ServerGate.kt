package com.hermes.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hermes.mobile.runtime.DshServer
import com.hermes.mobile.ui.components.HermesBrandHeader
import com.hermes.mobile.ui.components.HermesOutlineButton
import com.hermes.mobile.ui.theme.HermesColors
import com.hermes.mobile.ui.theme.chromeStyle

/** 服务启动中/失败时的占位页，视觉与引导页保持同一套品牌语言。 */
@Composable
fun ServerGate(
    state: DshServer.State,
    onRetry: () -> Unit,
    onOpenLogs: () -> Unit,
    onReinstall: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HermesColors.Background)
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HermesBrandHeader(markSize = 40.dp, titleSize = 19.sp)
        Spacer(Modifier.height(28.dp))

        if (state.phase != DshServer.Phase.Failed) {
            LinearProgressIndicator(
                modifier = Modifier
                    .width(160.dp)
                    .height(3.dp),
                color = HermesColors.Brand,
                trackColor = HermesColors.Muted,
            )
            Spacer(Modifier.height(18.dp))
        }

        Text(
            text = state.detail,
            style = MaterialTheme.typography.bodyMedium,
            color = HermesColors.TextSecondary,
            textAlign = TextAlign.Center,
        )

        if (state.phase == DshServer.Phase.Failed) {
            Spacer(Modifier.height(26.dp))
            Text(
                text = "启动失败",
                style = chromeStyle(13.sp),
                color = HermesColors.Destructive,
            )
            Spacer(Modifier.height(12.dp))
            HermesOutlineButton(
                text = "重新启动",
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            HermesOutlineButton(
                text = "查看日志",
                onClick = onOpenLogs,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            HermesOutlineButton(
                text = "重新安装",
                onClick = onReinstall,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

package com.hermes.mobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hermes.mobile.R
import com.hermes.mobile.ui.theme.HermesColors
import com.hermes.mobile.ui.theme.chromeStyle

/** dsh 的 --radius。 */
val HermesRadius = 12.dp

/** 品牌页头：品牌标记 + 产品名，启动页/引导页共用。 */
@Composable
fun HermesBrandHeader(
    modifier: Modifier = Modifier,
    markSize: Dp = 40.dp,
    titleSize: TextUnit = 19.sp,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_brand_mark),
            contentDescription = null,
            modifier = Modifier.size(markSize),
        )
        Column(modifier = Modifier.padding(start = 10.dp)) {
            Text(
                text = com.hermes.mobile.AppTier.name,
                style = chromeStyle(titleSize, tracking = 0.0),
                color = HermesColors.TextPrimary,
            )
        }
    }
}

/** 品牌按钮：整块品牌蓝填充，圆角 12，高度 48。 */
@Composable
fun HermesPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clickable(enabled = enabled, onClick = onClick),
        color = if (enabled) HermesColors.Brand else HermesColors.Muted,
        contentColor = if (enabled) HermesColors.TextOnAccent else HermesColors.TextDisabled,
        shape = RoundedCornerShape(HermesRadius),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = text, style = chromeStyle(15.sp))
        }
    }
}

/** dsh 的卡片：面板底色 + 细描边。 */
@Composable
fun HermesCard(
    modifier: Modifier = Modifier,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        color = HermesColors.Card,
        shape = RoundedCornerShape(HermesRadius),
        border = BorderStroke(1.dp, HermesColors.Border),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/** 卡片标题：与 dsh 一致的半粗小字。 */
@Composable
fun CardTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = chromeStyle(13.sp),
        color = HermesColors.TextSecondary,
        modifier = modifier,
    )
}

/** 网关的页头：h-14、底部 20% 描边、标题加粗带字距。 */
@Composable
fun PageHeader(
    title: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = chromeStyle(17.sp),
                color = HermesColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                content = actions,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(HermesColors.Divider),
        )
    }
}

@Composable
fun HermesOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .clickable(onClick = onClick),
        color = Color.Transparent,
        contentColor = HermesColors.TextPrimary,
        shape = RoundedCornerShape(HermesRadius),
        border = BorderStroke(1.dp, HermesColors.BorderStrong),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

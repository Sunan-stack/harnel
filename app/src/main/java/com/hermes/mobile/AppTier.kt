package com.hermes.mobile

/** 当前安装包所属档位（Lite / Standard / Pro），由构建变体注入。 */
object AppTier {
    val id: String = BuildConfig.TIER_ID
    val label: String = BuildConfig.TIER_LABEL
    val name: String = "Harnel $label"
}

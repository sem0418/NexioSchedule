package com.haooz.chedule.ui.data

import com.haooz.chedule.i18n.L10n

data class ChangelogEntry(
    val version: String,
    val date: String,
    val changes: List<L10n>
)

// 校版首个正式版没有更新日志。
val changelogData: List<ChangelogEntry> = emptyList()

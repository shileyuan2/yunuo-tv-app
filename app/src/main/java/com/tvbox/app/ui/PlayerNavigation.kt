package com.tvbox.app.ui

internal enum class PlayerPanel {
    None, Settings, Episodes, Sources, Picture, Intro, Subtitles;

    fun parentPanel(): PlayerPanel = when (this) {
        Episodes, Sources, Picture, Intro, Subtitles -> Settings
        Settings, None -> None
    }
}

internal val playerSettingsPanels = listOf(
    PlayerPanel.Subtitles, PlayerPanel.Picture, PlayerPanel.Intro, PlayerPanel.Episodes, PlayerPanel.Sources,
)

internal fun playerSettingsWidthDp(availableWidthDp: Int): Float {
    val available = availableWidthDp.coerceAtLeast(0).toFloat()
    return 260f.coerceAtMost(available)
}

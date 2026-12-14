package com.tvbox.app.domain

/**
 * 搜索结果排序规则。
 *
 * 2026-12-14 按用户要求：短剧 / 漫剧 / AI 剧 / 动漫 不再被沉到后面，
 * 排序只看源自己的顺序，源给什么就按什么排、原样展示。
 * 保留函数签名是为了不牵动调用方，直接返回「不沉底」。
 */
fun Movie.isSinkToBottom(): Boolean = false

/** 排序权重：一律 0，等价于不做这类降权。 */
fun Movie.searchBottomRank(): Int = 0

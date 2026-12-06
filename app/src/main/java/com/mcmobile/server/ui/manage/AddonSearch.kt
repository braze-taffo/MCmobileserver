package com.mcmobile.server.ui.manage

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mcmobile.server.core.manage.Addons

/**
 * 模组页与建服向导共用的搜索区：关键词、排序、分类、分页。
 * [item] 决定每条结果怎么展示（模组页进入详情，向导勾选项目）。
 * 排序与分类标签放进列表一起滚动：手机上固定区只留输入框与翻页，结果区才有足够高度。
 */
@Composable
fun AddonSearchPanel(
    state: AddonSearchState,
    onInput: (String) -> Unit,
    onSubmit: () -> Unit,
    onSort: (Addons.Sort) -> Unit,
    onCategory: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    item: @Composable (Addons.Hit) -> Unit,
) {
    if (!state.supported) {
        Text(
            "原版服务端无法加载扩展，请先创建模组或插件服务端。",
            style = MaterialTheme.typography.bodySmall,
            modifier = modifier.padding(16.dp),
        )
        return
    }
    val listState = rememberLazyListState()
    // 结果换了一批就回到列表顶部，否则用户还停在上一个结果的滚动位置
    LaunchedEffect(state.query, state.sort, state.categories, state.page?.offset) {
        listState.scrollToItem(0)
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.input,
                onValueChange = onInput,
                singleLine = true,
                label = { Text("搜索${state.type?.let { addonKindLabel(it) } ?: "扩展"}名称或关键词") },
                placeholder = { Text("支持英文名与常见中文名") },
                modifier = Modifier.weight(1f),
            )
            Button(enabled = !state.loading, onClick = onSubmit) {
                Text(if (state.input.isBlank()) "浏览" else "搜索")
            }
        }
        state.error?.let {
            Text(
                "搜索出错：$it",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (state.aliasTried.isNotEmpty()) {
            Text(
                if (state.aliasFellBack) "没有找到「${state.aliasTried}」的兼容结果，已改用原词「${state.query}」搜索"
                else "已按英文名「${state.aliasTried}」搜索" + if (state.aliasFromWiki) "（名称来自 MC 百科）" else "",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Addons.Sort.entries.forEach { order ->
                        FilterChip(
                            selected = state.sort == order,
                            enabled = !state.loading,
                            onClick = { onSort(order) },
                            label = { Text(order.label) },
                        )
                    }
                }
            }
            if (state.availableCategories.isNotEmpty()) {
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.availableCategories.forEach { category ->
                            FilterChip(
                                selected = category.name in state.categories,
                                enabled = !state.loading,
                                onClick = { onCategory(category.name) },
                                label = { Text(tagLabel(category.name)) },
                            )
                        }
                    }
                }
            }
            val page = state.page
            if (page != null) {
                item { Text("共 ${page.total} 项 · 第 ${state.pageNumber} 页", style = MaterialTheme.typography.bodySmall) }
            }
            when {
                page == null -> item {
                    Text("输入关键词搜索，或点「浏览」查看当前实例兼容的扩展。", style = MaterialTheme.typography.bodySmall)
                }
                page.hits.isEmpty() -> item {
                    Text(
                        if (state.aliasFellBack) "没有兼容结果：「${state.aliasTried}」和原词「${state.query}」都没命中，试试更短的关键词"
                        else "没有兼容结果，试试英文名称、常见中文名或更短的关键词",
                    )
                }
                else -> items(page.hits, key = { it.id }) { hit -> item(hit) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            OutlinedButton(enabled = !state.loading && state.canPrevious, onClick = onPrevious) { Text("上一页") }
            OutlinedButton(enabled = !state.loading && state.canNext, onClick = onNext) { Text("下一页") }
        }
    }
}

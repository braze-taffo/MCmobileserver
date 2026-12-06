package com.mcmobile.server.ui.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mcmobile.server.core.manage.AddonAliasLookup
import com.mcmobile.server.core.manage.AddonAliases
import com.mcmobile.server.core.manage.Addons
import com.mcmobile.server.data.ServerType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 模组页与建服向导共用的搜索状态：关键词、排序、分类、分页、结果。
 * 共享的是"怎么搜、怎么翻页、怎么展示"；确认动作各自决定（模组页进入详情安装，向导只勾选项目）。
 */
data class AddonSearchState(
    val type: ServerType? = null,
    val mc: String = "",
    /** 输入框里的词，可能还没提交 */
    val input: String = "",
    /** 已提交的词：翻页沿用它，不混入未提交的输入 */
    val query: String = "",
    val sort: Addons.Sort = Addons.Sort.RELEVANCE,
    val categories: List<String> = emptyList(),
    val availableCategories: List<Addons.Category> = emptyList(),
    val page: Addons.SearchPage? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** 实际发给 Modrinth 的词与它对应的词表别名；翻页沿用它，回退后不再切回别名 */
    val resolved: AddonAliases.Resolved? = null,
    /** 词表给出的英文名：命中时用于提示，零结果回退后仍留在提示里 */
    val aliasTried: String = "",
    /** 试过英文名仍然零结果，已改回原词重搜 */
    val aliasFellBack: Boolean = false,
    /** 这次用的英文名来自 MC 百科接口，不是内置词表 */
    val aliasFromWiki: Boolean = false,
) {
    val supported: Boolean get() = type != null && Addons.loader(type) != null

    /** 页码与翻页偏移都只用 [Addons.PAGE_SIZE] 这一个常量 */
    val pageNumber: Int get() = (page?.offset ?: 0) / Addons.PAGE_SIZE + 1
    val canPrevious: Boolean get() = (page?.offset ?: 0) > 0
    val canNext: Boolean get() = page?.hasNext == true
}

class AddonSearchViewModel : ViewModel() {
    private val _state = MutableStateFlow(AddonSearchState())
    val state: StateFlow<AddonSearchState> = _state.asStateFlow()

    private var debounceJob: Job? = null
    private var searchJob: Job? = null
    private var categoriesJob: Job? = null

    /** 绑定实例上下文；核心类型或 MC 版本变了就清空结果，避免把上一个上下文的结果带过来 */
    fun bind(type: ServerType?, mc: String) {
        val current = _state.value
        if (current.type == type && current.mc == mc) return
        cancel()
        _state.value = AddonSearchState(type = type, mc = mc)
        if (type != null && Addons.loader(type) != null && mc.isNotBlank()) loadCategories(type)
    }

    /** 离开页面时取消在途请求；已拿到的结果保留 */
    fun cancel() {
        debounceJob?.cancel(); searchJob?.cancel(); categoriesJob?.cancel()
        debounceJob = null; searchJob = null; categoriesJob = null
        _state.update { it.copy(loading = false) }
    }

    /** 输入防抖：停止输入约 400ms 后自动搜索；清空输入不自动搜，由按钮触发"浏览" */
    fun setInput(text: String) {
        _state.update { it.copy(input = text) }
        debounceJob?.cancel()
        if (text.isBlank()) return
        debounceJob = viewModelScope.launch {
            delay(400)
            commit()
        }
    }

    /** 提交当前输入并回到第一页 */
    fun submit() {
        debounceJob?.cancel()
        debounceJob = null
        commit()
    }

    fun setSort(sort: Addons.Sort) {
        if (sort == _state.value.sort) return
        _state.update { it.copy(sort = sort) }
        submit()
    }

    fun toggleCategory(name: String) {
        val selected = _state.value.categories
        _state.update { it.copy(categories = if (name in selected) selected - name else selected + name) }
        submit()
    }

    fun nextPage() {
        _state.value.page?.takeIf { it.hasNext }?.let { run(it.offset + Addons.PAGE_SIZE) }
    }

    fun previousPage() {
        _state.value.page?.let { run((it.offset - Addons.PAGE_SIZE).coerceAtLeast(0)) }
    }

    private fun commit() {
        _state.update {
            it.copy(query = it.input.trim(), page = null, resolved = null, aliasTried = "", aliasFellBack = false, aliasFromWiki = false)
        }
        run(0)
    }

    private fun run(offset: Int) {
        val snapshot = _state.value
        val type = snapshot.type
        if (type == null || Addons.loader(type) == null) {
            _state.update { it.copy(loading = false, error = "原版服务端不支持加载模组或插件") }
            return
        }
        if (snapshot.mc.isBlank()) {
            _state.update { it.copy(loading = false, error = "请先确定 Minecraft 版本") }
            return
        }
        val plan = AddonAliases.resolve(snapshot.query, type, snapshot.resolved, offset)
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                suspend fun search(term: String) = withContext(Dispatchers.IO) {
                    Addons.searchPage(term, type, snapshot.mc, offset, snapshot.sort, snapshot.categories)
                }
                var used = plan
                var page = search(used.term)
                var tried = plan.alias.orEmpty()
                var fromWiki = false
                // 词表没解决、又是中文词：查一次 MC 百科接口拿英文名，逐个候选再搜
                if (offset == 0 && page.hits.isEmpty() && AddonAliases.hasChinese(snapshot.query)) {
                    val candidates = withContext(Dispatchers.IO) { AddonAliasLookup.englishNames(snapshot.query) }
                    for (candidate in candidates) {
                        if (candidate == used.term) continue
                        val result = search(candidate)
                        tried = candidate
                        if (result.hits.isNotEmpty()) {
                            used = AddonAliases.Resolved(candidate, candidate)
                            page = result
                            fromWiki = true
                            break
                        }
                    }
                }
                // 试过英文名仍然零结果：改回原词再搜一次
                if (offset == 0 && used.alias != null && page.hits.isEmpty()) {
                    page = search(snapshot.query)
                    used = AddonAliases.Resolved(snapshot.query, null)
                }
                val fellBack = tried.isNotEmpty() && used.alias == null
                _state.update {
                    it.copy(
                        page = page,
                        loading = false,
                        resolved = used,
                        // 提示只在第一页重算，翻页时保持不变
                        aliasTried = if (offset == 0) tried else it.aliasTried,
                        aliasFellBack = if (offset == 0) fellBack else it.aliasFellBack,
                        aliasFromWiki = if (offset == 0) fromWiki else it.aliasFromWiki,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: "搜索失败") }
            }
        }
    }

    /** 分类标签只影响筛选，失败时静默留空 */
    private fun loadCategories(type: ServerType) {
        categoriesJob = viewModelScope.launch {
            val list = try {
                withContext(Dispatchers.IO) { Addons.categories(type) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            _state.update { it.copy(availableCategories = list) }
        }
    }
}

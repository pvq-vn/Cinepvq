package com.pvq.cinepvq.features.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pvq.cinepvq.core.designsystem.components.EmptyView
import com.pvq.cinepvq.core.designsystem.components.LoadingView
import com.pvq.cinepvq.core.designsystem.components.MovieCard
import com.pvq.cinepvq.ui.theme.*

private val SEARCH_CATEGORIES = listOf(
    "phim-bo" to "Phim Bộ",
    "phim-le" to "Phim Lẻ",
    "hoat-hinh" to "Hoạt Hình",
    "tv-shows" to "TV Show",
    "dang-chieu" to "Đang Chiếu"
)

private val SEARCH_GENRES = listOf(
    "hanh-dong" to "Hành Động",
    "tinh-cam" to "Tình Cảm",
    "kinh-di" to "Kinh Dị",
    "hai-huoc" to "Hài Hước",
    "vien-tuong" to "Viễn Tưởng",
    "tam-ly" to "Tâm Lý"
)

private val SEARCH_COUNTRIES = listOf(
    "han-quoc" to "Hàn Quốc",
    "trung-quoc" to "Trung Quốc",
    "nhat-ban" to "Nhật Bản",
    "thai-lan" to "Thái Lan",
    "au-my" to "Âu Mỹ",
    "viet-nam" to "Việt Nam"
)

private val SEARCH_SORTS = listOf(
    "latest" to "Mới cập nhật",
    "name" to "Tên A-Z",
    "year" to "Năm giảm dần"
)

@Composable
fun SearchScreen(
    onMovieClick: (String) -> Unit,
    prefillQuery: String? = null,
    onPrefillConsumed: (() -> Unit)? = null,
    onBarsVisibilityChanged: ((Boolean) -> Unit)? = null,
    viewModel: SearchViewModel = viewModel()
) {
    val focusManager = LocalFocusManager.current
    val query by viewModel.query.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val actorMatchInfo by viewModel.actorMatchInfo.collectAsStateWithLifecycle()
    val actorMovies by viewModel.actorMovies.collectAsStateWithLifecycle()
    val isSearchingActor by viewModel.isSearchingActor.collectAsStateWithLifecycle()
    val searchScope by viewModel.searchScope.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMore.collectAsStateWithLifecycle()
    val canLoadMore by viewModel.canLoadMore.collectAsStateWithLifecycle()
    val selectedTag by viewModel.selectedTag.collectAsStateWithLifecycle()
    val activeCategory by viewModel.activeCategory.collectAsStateWithLifecycle()
    val activeGenre by viewModel.activeGenre.collectAsStateWithLifecycle()
    val activeCountry by viewModel.activeCountry.collectAsStateWithLifecycle()
    val activeSort by viewModel.activeSort.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()

    // Apply prefilled search query (e.g. when tapping an uncataloged Trending title)
    androidx.compose.runtime.LaunchedEffect(prefillQuery) {
        if (!prefillQuery.isNullOrBlank()) {
            viewModel.applyPrefilledQuery(prefillQuery)
            onPrefillConsumed?.invoke()
        }
    }

    // Always scroll cleanly to the top when sort order (e.g. A-Z, Year), scope, or filters/query change!
    androidx.compose.runtime.LaunchedEffect(activeSort, activeCategory, activeGenre, activeCountry, query, searchScope) {
        gridState.scrollToItem(0)
        onBarsVisibilityChanged?.invoke(true)
    }

    // Viewport Sentinel: Load more results smoothly when scrolling near the end
    androidx.compose.runtime.LaunchedEffect(gridState) {
        androidx.compose.runtime.snapshotFlow {
            val total = gridState.layoutInfo.totalItemsCount
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible to total
        }
        .distinctUntilChanged()
        .collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - 6) {
                viewModel.loadMore()
            }
        }
    }

    var isFilterVisible by remember { mutableStateOf(false) }
    com.pvq.cinepvq.core.designsystem.components.TrackLazyGridScroll(
        gridState = gridState,
        threshold = 96,
        onVisibilityChanged = { visible ->
            onBarsVisibilityChanged?.invoke(visible)
        }
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CinepvqBackground)
            .statusBarsPadding()
            .imePadding()
    ) {
        // Search Input Bar (Compact, single-line non-wrapping, clean touch target)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { viewModel.onQueryChange(it) },
                placeholder = {
                    Text(
                        text = "Tìm kiếm phim, diễn viên...",
                        color = CinepvqTextMuted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = CinepvqTextSecondary
                    )
                },
                trailingIcon = {
                    if (query.isNotBlank()) {
                        IconButton(
                            onClick = {
                                viewModel.clearQuery()
                                focusManager.clearFocus()
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Xóa",
                                modifier = Modifier.size(16.dp),
                                tint = CinepvqTextSecondary
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    viewModel.saveSearchQuery(query)
                    focusManager.clearFocus()
                }),
                singleLine = true,
                maxLines = 1,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = CinepvqSurface,
                    unfocusedContainerColor = CinepvqSurface,
                    focusedBorderColor = CinepvqPrimary,
                    unfocusedBorderColor = CinepvqBorderSubtle,
                    focusedTextColor = CinepvqTextPrimary,
                    unfocusedTextColor = CinepvqTextPrimary,
                    cursorColor = CinepvqPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle(emptyList())

        val activeFiltersCount = listOfNotNull(activeCategory, activeGenre, activeCountry, if (activeSort != "latest") activeSort else null).size

        // Advanced Filters Header (Tap to toggle filters cleanly, no scroll jank)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { isFilterVisible = !isFilterVisible }
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = androidx.compose.material.icons.Icons.Default.Menu,
                    contentDescription = null,
                    tint = if (isFilterVisible || activeFiltersCount > 0) CinepvqPrimary else CinepvqTextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Bộ lọc nâng cao",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CinepvqTextPrimary
                )
                if (activeFiltersCount > 0) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .background(CinepvqPrimary, RoundedCornerShape(12.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = activeFiltersCount.toString(),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (isFilterVisible) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = CinepvqTextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }

            if (activeFiltersCount > 0) {
                TextButton(
                    onClick = { viewModel.clearAllFilters() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = "Đặt lại",
                        color = CinepvqTextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Advanced Filters Body (Rendered when toggled open, zero layout re-measurement during scroll)
        if (isFilterVisible) {
            // Filter Rows
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                item {
                    FilterDropdownMenu("Danh mục", SEARCH_CATEGORIES, activeCategory) { slug ->
                        viewModel.applyFilter("category", slug)
                    }
                }
                item {
                    FilterDropdownMenu("Thể loại", SEARCH_GENRES, activeGenre) { slug ->
                        viewModel.applyFilter("genre", slug)
                    }
                }
                item {
                    FilterDropdownMenu("Quốc gia", SEARCH_COUNTRIES, activeCountry) { slug ->
                        viewModel.applyFilter("country", slug)
                    }
                }
                item {
                    FilterDropdownMenu("Sắp xếp", SEARCH_SORTS, activeSort, isSort = true) { slug ->
                        if (slug != null) viewModel.onSortChanged(slug)
                    }
                }
            }
        }

        // History Section
        if (query.isBlank() && searchHistory.isNotEmpty() && activeFiltersCount == 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Lịch sử tìm kiếm",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = CinepvqTextPrimary
                )
                TextButton(
                    onClick = { viewModel.clearSearchHistory() },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Xóa tất cả", fontSize = 12.sp, color = CinepvqPrimary)
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                items(searchHistory, key = { it.query }) { hist ->
                    SuggestionChip(
                        onClick = {
                            viewModel.onQueryChange(hist.query)
                            focusManager.clearFocus()
                        },
                        label = { Text(hist.query, fontSize = 12.sp) },
                        colors = SuggestionChipDefaults.suggestionChipColors(
                            containerColor = CinepvqSurfaceVariant,
                            labelColor = CinepvqTextSecondary
                        ),
                        border = SuggestionChipDefaults.suggestionChipBorder(
                            enabled = true,
                            borderColor = Color.Transparent
                        ),
                        shape = RoundedCornerShape(8.dp)
                    )
                }
            }
        }

        // Subtle Actor Search Loading Pill (non-blocking while title results already appear)
        if (query.trim().length >= 2 && isSearchingActor && searchResults.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    color = CinepvqPrimaryLight,
                    strokeWidth = 1.8.dp
                )
                Text(
                    text = "Đang tìm thêm phim theo diễn viên...",
                    color = CinepvqTextMuted,
                    fontSize = 11.5.sp
                )
            }
        }

        // Scope Toggle Chips when BOTH Movie-Title matches and Actor matches are available
        val hasActorResults = query.isNotBlank() && actorMovies.isNotEmpty()
        val actorSlugsSet = remember(actorMovies) { actorMovies.map { it.slug }.toSet() }
        val nonDuplicateTitleResults = remember(searchResults, actorSlugsSet, hasActorResults) {
            if (!hasActorResults) searchResults
            else searchResults.filter { it.slug !in actorSlugsSet }
        }

        if (hasActorResults && nonDuplicateTitleResults.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                item {
                    SearchScopeChip(
                        label = "Tất cả (${actorMovies.size + nonDuplicateTitleResults.size})",
                        selected = searchScope == SearchResultScope.ALL,
                        onClick = { viewModel.onScopeSelected(SearchResultScope.ALL) }
                    )
                }
                item {
                    SearchScopeChip(
                        label = "Diễn viên (${actorMovies.size})",
                        selected = searchScope == SearchResultScope.ACTOR,
                        onClick = { viewModel.onScopeSelected(SearchResultScope.ACTOR) }
                    )
                }
                item {
                    SearchScopeChip(
                        label = "Tên phim (${searchResults.size})",
                        selected = searchScope == SearchResultScope.MOVIES,
                        onClick = { viewModel.onScopeSelected(SearchResultScope.MOVIES) }
                    )
                }
            }
        }

        // Results Grid
        Box(modifier = Modifier.fillMaxSize()) {
            val showActorSection = hasActorResults && (searchScope == SearchResultScope.ALL || searchScope == SearchResultScope.ACTOR)
            val titleSectionItems = when {
                searchScope == SearchResultScope.ACTOR -> emptyList()
                searchScope == SearchResultScope.MOVIES -> searchResults
                hasActorResults -> nonDuplicateTitleResults
                else -> searchResults
            }
            val anyResults = (showActorSection && actorMovies.isNotEmpty()) || titleSectionItems.isNotEmpty()

            when {
                isSearching || (!anyResults && isSearchingActor && query.isNotBlank()) -> {
                    LoadingView()
                }
                !anyResults -> {
                    EmptyView(
                        message = if (query.isNotBlank()) "Không tìm thấy phim hoặc diễn viên phù hợp với '$query'"
                        else "Chưa có phim trong danh mục này"
                    )
                }
                else -> {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = 105.dp),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 88.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        // 1. Actor Filmography Section (shown prominently when searching an actor name)
                        if (showActorSection && actorMovies.isNotEmpty()) {
                            item(
                                key = "actor_header_${actorMatchInfo?.name ?: query}",
                                span = { GridItemSpan(maxLineSpan) }
                            ) {
                                ActorSpotlightHeader(
                                    actorName = actorMatchInfo?.name ?: query.trim(),
                                    subtitle = actorMatchInfo?.subtitle.orEmpty(),
                                    movieCount = actorMovies.size
                                )
                            }

                            items(actorMovies, key = { "actor_${activeSort}_${it.slug}" }) { movie ->
                                MovieCard(
                                    movie = movie,
                                    onClick = { onMovieClick(movie.slug) }
                                )
                            }
                        }

                        // 2. Movie Title Matches Section
                        if (titleSectionItems.isNotEmpty()) {
                            if (showActorSection && actorMovies.isNotEmpty()) {
                                item(
                                    key = "title_section_header",
                                    span = { GridItemSpan(maxLineSpan) }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp, bottom = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Movie,
                                            contentDescription = null,
                                            tint = CinepvqTextSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "Phim khớp tên tìm kiếm (${titleSectionItems.size})",
                                            color = CinepvqTextPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            // Include activeSort & scope in item key so Compose does NOT anchor-follow a reordered slug to mid-page!
                            items(titleSectionItems, key = { "${searchScope}_${activeSort}_${it.slug}" }) { movie ->
                                MovieCard(
                                    movie = movie,
                                    onClick = { onMovieClick(movie.slug) }
                                )
                            }
                        }

                        if (isLoadingMore && searchScope != SearchResultScope.ACTOR) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(28.dp),
                                        color = CinepvqPrimary,
                                        strokeWidth = 2.5.dp
                                    )
                                }
                            }
                        } else if (!canLoadMore && (titleSectionItems.size + actorMovies.size) >= 12) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Đã hiển thị tất cả kết quả",
                                        color = CinepvqTextMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScopeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = CinepvqSurface,
            labelColor = CinepvqTextSecondary,
            selectedContainerColor = CinepvqPrimary.copy(alpha = 0.18f),
            selectedLabelColor = CinepvqPrimaryLight
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = if (selected) CinepvqPrimary else CinepvqBorderSubtle
        ),
        shape = RoundedCornerShape(10.dp)
    )
}

@Composable
private fun ActorSpotlightHeader(
    actorName: String,
    subtitle: String,
    movieCount: Int
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CinepvqPrimary.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
            .border(1.dp, CinepvqPrimary.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(CinepvqPrimary.copy(alpha = 0.22f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Person,
                contentDescription = null,
                tint = CinepvqPrimaryLight,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Phim của $actorName",
                color = CinepvqTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = CinepvqTextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box(
            modifier = Modifier
                .background(CinepvqPrimary, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = "$movieCount phim",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun FilterDropdownMenu(
    label: String,
    options: List<Pair<String, String>>,
    selectedValue: String?,
    isSort: Boolean = false,
    onValueSelected: (String?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedText = if (isSort) {
        options.find { it.first == (selectedValue ?: "latest") }?.second ?: "Mới cập nhật"
    } else {
        options.find { it.first == selectedValue }?.second ?: "Tất cả"
    }
    
    val isSelected = if (isSort) selectedValue != "latest" && selectedValue != null else selectedValue != null

    Box {
        FilterChip(
            selected = isSelected,
            onClick = { expanded = !expanded },
            label = {
                Text(
                    text = if (isSelected) selectedText else label,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = CinepvqSurface,
                labelColor = CinepvqTextSecondary,
                selectedContainerColor = CinepvqPrimary.copy(alpha = 0.15f),
                selectedLabelColor = CinepvqPrimary
            ),
            border = FilterChipDefaults.filterChipBorder(
                enabled = true,
                selected = isSelected,
                borderColor = if (isSelected) CinepvqPrimary else CinepvqBorderSubtle
            ),
            shape = RoundedCornerShape(8.dp)
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .background(CinepvqSurface)
                .heightIn(max = 280.dp)
        ) {
            DropdownMenuItem(
                text = { Text(if (isSort) "Mới cập nhật (Mặc định)" else "Tất cả", color = CinepvqTextPrimary) },
                onClick = {
                    onValueSelected(if (isSort) "latest" else null)
                    expanded = false
                }
            )
            options.forEach { option ->
                val active = if (isSort) option.first == (selectedValue ?: "latest") else option.first == selectedValue
                DropdownMenuItem(
                    text = { 
                        Text(
                            option.second, 
                            color = if (active) CinepvqPrimary else CinepvqTextPrimary,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                        ) 
                    },
                    onClick = {
                        onValueSelected(option.first)
                        expanded = false
                    }
                )
            }
        }
    }
}

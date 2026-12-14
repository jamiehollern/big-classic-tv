package dev.iptiv.ui.vod

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import dev.iptiv.provider.ContentKind
import dev.iptiv.ui.common.FocusPlate
import dev.iptiv.ui.common.ProgressLine
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors

/** A shelf of posters with its categories: the Movies tab and the Series tab. */
@Composable
fun VodTab(shelf: Shelf, contentFocus: FocusRequester, onOpen: (DetailTarget) -> Unit) {
    val categories by shelf.categories.collectAsStateWithLifecycle()
    val selected by shelf.category.collectAsStateWithLifecycle()
    val posters by shelf.posters.collectAsStateWithLifecycle()
    val hasContinue by shelf.hasContinue.collectAsStateWithLifecycle()
    val sort by shelf.sort.flow.collectAsStateWithLifecycle()
    val minRating by shelf.minRating.flow.collectAsStateWithLifecycle()
    val continuing = selected == Shelf.CONTINUE
    // Per list: the title above must not stay on a poster of the list that was left.
    var focused by remember(selected) { mutableStateOf<Poster?>(null) }
    val railState = rememberLazyListState()
    val railFocus = remember { FocusRequester() }
    val returnFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val noun = if (shelf.kind == ContentKind.VOD) "movies" else "series"

    // Coming back from a details page, and only then: put focus back on the poster that was
    // opened. Merely moving across the tab bar must never pull focus down into the posters.
    LaunchedEffect(Unit) {
        if (shelf.returnPending) {
            shelf.returnPending = false
            withFrameNanos { }
            if (runCatching { returnFocus.requestFocus() }.isFailure) runCatching { contentFocus.requestFocus() }
        }
    }

    // The list being shown can go: the last thing started was finished, or another viewer
    // who may not see this category took over.
    LaunchedEffect(selected, hasContinue, categories) {
        val gone = when (selected) {
            null -> false
            Shelf.CONTINUE -> !hasContinue
            else -> categories.isNotEmpty() && categories.none { it.categoryId == selected }
        }
        if (gone) shelf.category.value = null
    }
    // "Continue watching" arrives a moment after the rest and is put in above the top row,
    // which a list keeps in place: without this it sits hidden just off the top.
    LaunchedEffect(hasContinue) {
        if (hasContinue && railState.firstVisibleItemIndex <= 1 && railState.firstVisibleItemScrollOffset == 0) {
            railState.scrollToItem(0)
        }
    }
    // A new order starts from the top.
    var arranged by remember { mutableStateOf(sort to minRating) }
    LaunchedEffect(sort, minRating) {
        if (arranged != sort to minRating) {
            arranged = sort to minRating
            gridState.scrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.height(HomeDimens.HeroHeight).fillMaxWidth().padding(end = HomeDimens.PreviewWidth + 24.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            val item = focused
            Text(
                if (continuing) "Continue watching"
                else categories.firstOrNull { it.categoryId == selected }?.name ?: "Recently added",
                color = IptivColors.TextDim, style = MaterialTheme.typography.labelLarge, maxLines = 1,
            )
            Text(
                item?.name ?: if (shelf.kind == ContentKind.VOD) "Movies" else "Series",
                color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val facts = listOfNotNull(
                item?.rating?.takeIf { it > 0 }?.let { "★ ${"%.1f".format(it)}" },
                item?.year?.toString(),
            )
            if (facts.isNotEmpty()) {
                Text(facts.joinToString("   ·   "), color = IptivColors.Accent, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                item?.plot.orEmpty(), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxSize().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val list = posters
            val empty = list != null && list.isEmpty()
            // With no posters to focus, Down from the tabs lands on the selected list instead of nowhere.
            val stand = if (empty) Modifier.focusRequester(contentFocus) else Modifier
            LazyColumn(
                Modifier.width(176.dp).fillMaxHeight().focusProperties { if (!empty) right = contentFocus },
                state = railState,
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                if (hasContinue || continuing) item(key = Shelf.CONTINUE) {
                    RailRow("Continue watching", continuing, railFocus, stand) { shelf.category.value = Shelf.CONTINUE }
                }
                item(key = "") { RailRow("Recently added", selected == null, railFocus, stand) { shelf.category.value = null } }
                items(categories, key = { it.categoryId }) { category ->
                    RailRow(category.name, selected == category.categoryId, railFocus, stand) {
                        shelf.category.value = category.categoryId
                    }
                }
            }
            Column(Modifier.fillMaxSize()) {
            // What was started keeps its own order, so there is nothing to choose there.
            if (!continuing) Row(
                Modifier.padding(start = 4.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Chip("Order: ${VodSort.of(sort).label}", Modifier.focusProperties { left = railFocus }) { shelf.sort.cycle() }
                Chip(if (minRating == 0) "Rating: any" else "Rating: $minRating and up") { shelf.minRating.cycle() }
            }
            if (empty) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (minRating > 0 && !continuing) "Nothing here is rated $minRating or more" else "No $noun here yet",
                        color = IptivColors.TextFaint, style = MaterialTheme.typography.titleMedium,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    state = gridState,
                    modifier = Modifier.fillMaxSize().focusRequester(contentFocus).focusProperties { left = railFocus },
                    contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(list.orEmpty(), key = { it.id }, contentType = { "poster" }) { poster ->
                        PosterCard(
                            poster,
                            Modifier
                                .then(if (poster.id == shelf.lastOpened) Modifier.focusRequester(returnFocus) else Modifier)
                                .onFocusChanged { if (it.isFocused) focused = poster },
                        ) {
                            shelf.lastOpened = poster.id
                            shelf.returnPending = true
                            onOpen(
                                if (shelf.kind == ContentKind.VOD) DetailTarget.Movie(poster.id)
                                else DetailTarget.Series(poster.id),
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

/** A setting that steps to its next value on OK. */
@Composable
private fun Chip(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FocusPlate(onClick = onClick, modifier = modifier, selected = true, corner = 50.dp) {
        Text(
            text, Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1,
        )
    }
}

/** @param whenSelected added to the row of the list being shown. */
@Composable
private fun RailRow(
    name: String,
    selected: Boolean,
    selectedFocus: FocusRequester,
    whenSelected: Modifier = Modifier,
    onFocus: () -> Unit,
) {
    FocusPlate(
        onClick = {},
        selected = selected,
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
            .then(if (selected) Modifier.focusRequester(selectedFocus).then(whenSelected) else Modifier)
            .onFocusChanged { if (it.isFocused) onFocus() },
    ) {
        Text(
            name, Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun PosterCard(poster: Poster, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FocusPlate(onClick = onClick, modifier = modifier, corner = 8.dp, focusedScale = 1.06f) {
        Column(Modifier.padding(4.dp)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(IptivColors.Panel),
                contentAlignment = Alignment.Center,
            ) {
                // The name sits behind the image, so a missing or slow poster still reads.
                Text(
                    poster.name, Modifier.padding(8.dp), color = IptivColors.TextDim,
                    style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
                if (poster.image != null) {
                    AsyncImage(
                        model = poster.image, contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    )
                }
                poster.progress?.let {
                    ProgressLine(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp))
                }
            }
            Text(
                poster.name, Modifier.padding(top = 5.dp, start = 2.dp, end = 2.dp, bottom = 1.dp),
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

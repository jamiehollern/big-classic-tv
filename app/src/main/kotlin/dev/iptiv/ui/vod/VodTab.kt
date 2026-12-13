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
import dev.iptiv.ui.home.HomeDimens
import dev.iptiv.ui.theme.IptivColors

/** A shelf of posters with its categories: the Movies tab and the Series tab. */
@Composable
fun VodTab(shelf: Shelf, contentFocus: FocusRequester, onOpen: (DetailTarget) -> Unit) {
    val categories by shelf.categories.collectAsStateWithLifecycle()
    val selected by shelf.category.collectAsStateWithLifecycle()
    val posters by shelf.posters.collectAsStateWithLifecycle()
    var focused by remember { mutableStateOf<Poster?>(null) }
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

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.height(HomeDimens.HeroHeight).fillMaxWidth().padding(end = HomeDimens.PreviewWidth + 24.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            val item = focused
            Text(
                categories.firstOrNull { it.categoryId == selected }?.name ?: "Recently added",
                color = IptivColors.TextDim, style = MaterialTheme.typography.labelLarge, maxLines = 1,
            )
            Text(
                item?.name ?: if (shelf.kind == ContentKind.VOD) "Movies" else "Series",
                color = IptivColors.Text, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            item?.rating?.takeIf { it > 0 }?.let {
                Text("★ ${"%.1f".format(it)}", color = IptivColors.Accent, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                item?.plot.orEmpty(), color = IptivColors.TextDim, style = MaterialTheme.typography.bodyMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxSize().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            LazyColumn(
                Modifier.width(176.dp).fillMaxHeight().focusProperties { right = contentFocus },
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "") { RailRow("Recently added", selected == null, railFocus) { shelf.category.value = null } }
                items(categories, key = { it.categoryId }) { category ->
                    RailRow(category.name, selected == category.categoryId, railFocus) {
                        shelf.category.value = category.categoryId
                    }
                }
            }
            val list = posters
            if (list != null && list.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No $noun here yet", color = IptivColors.TextFaint, style = MaterialTheme.typography.titleMedium)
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

@Composable
private fun RailRow(name: String, selected: Boolean, selectedFocus: FocusRequester, onFocus: () -> Unit) {
    FocusPlate(
        onClick = {},
        selected = selected,
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
            .then(if (selected) Modifier.focusRequester(selectedFocus) else Modifier)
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
            }
            Text(
                poster.name, Modifier.padding(top = 5.dp, start = 2.dp, end = 2.dp, bottom = 1.dp),
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

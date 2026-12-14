package dev.iptiv.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.iptiv.data.AppSettings
import dev.iptiv.data.catalogue.CatalogueRepository
import dev.iptiv.data.db.AccountEntity
import dev.iptiv.data.db.CatalogueCounts
import dev.iptiv.data.db.CategoryEntity
import dev.iptiv.data.db.EpgMetaEntity
import dev.iptiv.data.db.SyncKind
import dev.iptiv.data.db.SyncStateEntity
import dev.iptiv.data.epg.EpgRepository
import dev.iptiv.data.profile.Profile
import dev.iptiv.data.profile.ProfileRepository
import dev.iptiv.data.profile.Viewer
import dev.iptiv.data.profile.ViewerRepository
import kotlinx.coroutines.flow.map
import dev.iptiv.data.sync.SyncScheduler
import dev.iptiv.playback.Playback
import dev.iptiv.provider.ContentKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsViewModel @Inject constructor(
    playback: Playback,
    val settings: AppSettings,
    private val catalogue: CatalogueRepository,
    private val epg: EpgRepository,
    private val profileRepo: ProfileRepository,
    private val scheduler: SyncScheduler,
    private val viewerRepo: ViewerRepository,
) : ViewModel() {
    private val profileId = playback.currentProfileId

    private fun <T> perProfile(initial: T, source: (Long) -> Flow<T>): StateFlow<T> =
        profileId.filterNotNull().flatMapLatest(source)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    val account: StateFlow<AccountEntity?> = perProfile(null) { catalogue.account(it) }
    val counts: StateFlow<CatalogueCounts?> = perProfile(null) { catalogue.counts(it) }
    val catalogueSync: StateFlow<SyncStateEntity?> = perProfile(null) { catalogue.syncState(it, SyncKind.CATALOGUE) }
    val epgSync: StateFlow<SyncStateEntity?> = perProfile(null) { catalogue.syncState(it, SyncKind.EPG) }
    val epgMeta: StateFlow<EpgMetaEntity?> = perProfile(null) { epg.meta(it) }
    val programmeCount: StateFlow<Int> = perProfile(0) { epg.programmeCount(it) }
    val unmatched: StateFlow<Int> = perProfile(0) { catalogue.unmatchedEpgCount(it) }
    val liveCategories: StateFlow<List<CategoryEntity>> = perProfile(emptyList()) { catalogue.allCategories(it, ContentKind.LIVE) }
    val hidden: StateFlow<List<String>> = perProfile(emptyList()) { catalogue.hiddenCategoryIds(it, ContentKind.LIVE) }

    val profiles: StateFlow<List<Profile>> =
        profileRepo.profiles.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun refreshNow() = scheduler.syncNow(force = true)

    fun setHidden(categoryId: String, hide: Boolean) {
        val id = profileId.value ?: return
        viewModelScope.launch { catalogue.setCategoryHidden(id, ContentKind.LIVE, categoryId, hide) }
    }

    fun switchTo(profile: Profile) = viewModelScope.launch { profileRepo.setActive(profile.id) }
    fun remove(profile: Profile) = viewModelScope.launch { profileRepo.remove(profile.id) }

    // --- viewers ---

    val viewers: StateFlow<List<Viewer>> =
        viewerRepo.viewers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val startViewerId: StateFlow<Long?> =
        viewerRepo.startViewerId.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Every category of [kind], hidden or not. */
    fun categoriesOf(kind: ContentKind): Flow<List<CategoryEntity>> =
        profileId.filterNotNull().flatMapLatest { catalogue.allCategories(it, kind) }

    /** Ids of the categories of [kind] that [viewerId] may watch. */
    fun allowed(viewerId: Long, kind: ContentKind): Flow<Set<String>> =
        profileId.filterNotNull().flatMapLatest { viewerRepo.allowed(it, viewerId, kind) }.map { it.toHashSet() }

    fun setAllowed(viewerId: Long, kind: ContentKind, categoryId: String, allowed: Boolean) {
        val id = profileId.value ?: return
        viewModelScope.launch { viewerRepo.setAllowed(id, viewerId, kind, categoryId, allowed) }
    }

    fun setAllAllowed(viewerId: Long, kind: ContentKind, allowed: Boolean) {
        val id = profileId.value ?: return
        viewModelScope.launch { viewerRepo.setAllAllowed(id, viewerId, kind, allowed) }
    }

    fun addViewer(name: String, then: (Viewer) -> Unit) = viewModelScope.launch { then(viewerRepo.add(name)) }
    fun renameViewer(id: Long, name: String) = viewModelScope.launch { viewerRepo.rename(id, name) }
    fun setPin(id: Long, pin: String?) = viewModelScope.launch { viewerRepo.setPin(id, pin) }

    /** [done] gets false when the change was refused: one viewer has to stay without a limit. */
    fun setLimited(id: Long, limited: Boolean, done: (Boolean) -> Unit) {
        val profile = profileId.value ?: return
        viewModelScope.launch { done(viewerRepo.setLimited(id, limited, profile)) }
    }

    fun removeViewer(id: Long, done: (Boolean) -> Unit) = viewModelScope.launch { done(viewerRepo.remove(id)) }

    /** Steps "start as" through: whoever was last, then each viewer. */
    fun cycleStartViewer() {
        val ids = listOf<Long?>(null) + viewers.value.map { it.id }
        val next = ids[(ids.indexOf(startViewerId.value) + 1).mod(ids.size)]
        viewModelScope.launch { viewerRepo.setStartViewer(next) }
    }
}

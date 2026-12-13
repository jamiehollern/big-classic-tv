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
}

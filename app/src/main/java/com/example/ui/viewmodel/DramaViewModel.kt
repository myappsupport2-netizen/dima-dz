package com.example.ui.viewmodel

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.DownloadedEpisodeEntity
import com.example.data.local.OfflineDownloadManager
import com.example.data.model.AppConfig
import com.example.data.model.Channel
import com.example.data.model.Episode
import com.example.data.model.Purchase
import com.example.data.model.SavedSeries
import com.example.data.model.Series
import com.example.data.model.TopUpPackage
 import com.google.firebase.auth.ktx.auth

import com.example.data.model.UiState
import com.example.data.model.UserProfile
import com.example.data.model.WalletTransaction
import com.example.data.model.WatchHistory
import com.example.data.remote.DramaRepository
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DramaViewModel(
    private val repository: DramaRepository,
    private val downloadManager: OfflineDownloadManager,
    val currentUserId: String
) : ViewModel() {

    private companion object {
        const val TAG = "DramaVM"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }

    private val _isAdmin = MutableStateFlow(repository.isCurrentUserBootstrappedAdmin())
    val isAdmin: StateFlow<Boolean> = _isAdmin.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()

    // Active pay-per-view watch sessions: episodeId -> watchSessionId (prevents duplicate deduction on reload/reconnect)
    private val _unlockedWatchSessions = MutableStateFlow<Map<String, String>>(emptyMap())
    val unlockedWatchSessions: StateFlow<Map<String, String>> = _unlockedWatchSessions.asStateFlow()

    private val _searchedAdminUser = MutableStateFlow<UserProfile?>(null)
    val searchedAdminUser: StateFlow<UserProfile?> = _searchedAdminUser.asStateFlow()

    private val _activeEdahabiaRequest = MutableStateFlow<TopUpRequest?>(null)
    val activeEdahabiaRequest: StateFlow<TopUpRequest?> = _activeEdahabiaRequest.asStateFlow()

    private var hasSeededTopUpStatusSnapshot = false
    private val previousTopUpStatuses = mutableMapOf<String, String>()

    init {
        viewModelScope.launch {
            Firebase.auth.currentUser?.let { repository.ensureUserProfile(it) }
            val adminStatus = repository.checkIsAdmin(currentUserId)
            _isAdmin.value = adminStatus
            if (adminStatus) {
                repository.seedDefaultPackagesIfEmpty()
            }
        }
        viewModelScope.launch {
            myTopUpRequests.collect { list ->
                if (!hasSeededTopUpStatusSnapshot) {
                    list.forEach { previousTopUpStatuses[it.id] = it.status }
                    hasSeededTopUpStatusSnapshot = true
                } else {
                    list.forEach { req ->
                        val prev = previousTopUpStatuses[req.id]
                        if (prev != null && prev != req.status) {
                            val reqLabel = req.requestNumber.ifBlank { req.id.take(10) }
                            when (req.status) {
                                "approved" -> _events.tryEmit(
                                    "🎉 تمت الموافقة على طلب الشحن $reqLabel وإضافة ${req.yuanAmount} YUAN لمحفظتك"
                                )
                                "rejected" -> _events.tryEmit(
                                    "❌ تم رفض طلب الشحن $reqLabel: ${req.adminNote.ifBlank { "راجع تفاصيل الطلب" }}"
                                )
                                "under_review" -> _events.tryEmit(
                                    "⏳ طلب الشحن $reqLabel أصبح قيد المراجعة من الإدارة"
                                )
                            }
                        }
                        previousTopUpStatuses[req.id] = req.status
                    }
                }
            }
        }
    }

    private fun <T> Flow<T>.toUiState(label: String): StateFlow<UiState<T>> =
        this.map<T, UiState<T>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing $label", rootError)
                emit(UiState.Error(rootError.message ?: "تعذر تحميل البيانات"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = UiState.Loading
            )

    val userProfile: StateFlow<UserProfile?> = repository.observeUserProfile(currentUserId)
        .catch { error ->
            if (error is CancellationException &&
                generateSequence<Throwable>(error) { it.cause }.none { it is FirebaseFirestoreException }
            ) throw error
            emit(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    val appConfig: StateFlow<AppConfig> = repository.observeAppConfig()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), AppConfig())

    val topUpPackages: StateFlow<List<TopUpPackage>> =
        repository.observeActiveTopUpPackages(currentUserId)
            .catch { emit(DramaRepository.DEFAULT_TOPUP_PACKAGES) }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                DramaRepository.DEFAULT_TOPUP_PACKAGES
            )

    val walletTransactions: StateFlow<List<WalletTransaction>> =
        repository.observeMyWalletTransactions(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    val publishedSeriesState: StateFlow<UiState<List<Series>>> =
        repository.observePublishedSeries(currentUserId).toUiState("series")

    val publishedEpisodesState: StateFlow<UiState<List<Episode>>> =
        repository.observePublishedEpisodes(currentUserId).toUiState("episodes")

    val activeChannels: StateFlow<List<Channel>> =
        repository.observeActiveChannels(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    val myChannel: StateFlow<Channel?> =
        repository.observeMyChannel(currentUserId)
            .catch { emit(null) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    val purchases: StateFlow<List<Purchase>> =
        repository.observePurchases(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    val savedSeries: StateFlow<List<SavedSeries>> =
        repository.observeSavedSeries(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    val watchHistory: StateFlow<List<WatchHistory>> =
        repository.observeWatchHistory(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    val myTopUpRequests: StateFlow<List<TopUpRequest>> =
        repository.observeMyTopUpRequests(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    val heartedSeriesIds: StateFlow<Set<String>> =
        repository.observeMySeriesHeartIds(currentUserId)
            .catch { emit(emptySet()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptySet())

    val heartedEpisodeIds: StateFlow<Set<String>> =
        repository.observeMyEpisodeHeartIds(currentUserId)
            .catch { emit(emptySet()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptySet())

    val followedChannelIds: StateFlow<Set<String>> =
        repository.observeMyFollowedChannelIds(currentUserId)
            .catch { emit(emptySet()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptySet())

    val downloadedEpisodes: StateFlow<List<DownloadedEpisodeEntity>> =
        downloadManager.observeDownloads(currentUserId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())

    val downloadProgress: StateFlow<Map<String, Float>> = downloadManager.downloadProgress

    // Admin streams
    val adminTopUpRequests: StateFlow<List<TopUpRequest>> by lazy {
        repository.observeAdminTopUpRequests(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())
    }

    val adminUsers: StateFlow<List<UserProfile>> by lazy {
        repository.observeAdminUsers(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())
    }

    val adminWalletTransactions: StateFlow<List<WalletTransaction>> by lazy {
        repository.observeAdminWalletTransactions(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())
    }

    val adminTopUpPackages: StateFlow<List<TopUpPackage>> by lazy {
        repository.observeAdminTopUpPackages(currentUserId)
            .catch { emit(DramaRepository.DEFAULT_TOPUP_PACKAGES) }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                DramaRepository.DEFAULT_TOPUP_PACKAGES
            )
    }

    val adminSeries: StateFlow<List<Series>> by lazy {
        repository.observeAdminSeries(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())
    }

    val adminEpisodes: StateFlow<List<Episode>> by lazy {
        repository.observeAdminEpisodes(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())
    }

    val adminChannels: StateFlow<List<Channel>> by lazy {
        repository.observeAdminChannels(currentUserId)
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), emptyList())
    }

    fun isEpisodeFreeOrOwned(episode: Episode): Boolean {
        if (episode.free || episode.priceYuan <= 0L) return true
        return _isAdmin.value
    }

    fun hasEpisodeAccessInSession(episode: Episode): Boolean {
        if (isEpisodeFreeOrOwned(episode)) return true
        return _unlockedWatchSessions.value.containsKey(episode.id)
    }

    fun endPlayerWatchSessions() {
        _unlockedWatchSessions.value = emptyMap()
    }

    fun createSeries(
        title: String,
        description: String,
        category: String,
        coverUri: Uri?,
        coverUrlFallback: String,
        promoUri: Uri?,
        promoUrlFallback: String,
        heartGoal: Long = appConfig.value.defaultHeartGoal,
        onSuccess: (Series) -> Unit = {}
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.createSeries(
                title = title,
                description = description,
                category = category,
                coverUri = coverUri,
                coverUrlFallback = coverUrlFallback,
                promoUri = promoUri,
                promoUrlFallback = promoUrlFallback,
                heartGoal = heartGoal
            )
            _isBusy.value = false
            res.onSuccess { created ->
                _events.tryEmit("تم إنشاء مسلسل «${created.title}» (${created.id}) بنجاح 🎬")
                onSuccess(created)
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر إنشاء المسلسل")
            }
        }
    }

    fun updateSeriesDetails(
        seriesId: String,
        title: String,
        description: String,
        category: String,
        coverUri: Uri?,
        coverUrlFallback: String,
        promoUri: Uri?,
        promoUrlFallback: String,
        heartGoal: Long,
        status: String,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.updateSeriesDetails(
                seriesId = seriesId,
                title = title,
                description = description,
                category = category,
                coverUri = coverUri,
                coverUrlFallback = coverUrlFallback,
                promoUri = promoUri,
                promoUrlFallback = promoUrlFallback,
                heartGoal = heartGoal,
                status = status
            )
            _isBusy.value = false
            res.onSuccess {
                _events.tryEmit("تم تحديث بيانات المسلسل بنجاح")
                onSuccess()
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر تحديث بيانات المسلسل")
            }
        }
    }

    fun publishEpisodeToSeries(
        series: Series,
        episodeNumber: Long,
        episodeTitle: String,
        episodeDescription: String,
        videoUri: Uri?,
        videoUrlFallback: String,
        isFree: Boolean,
        priceYuan: Long,
        publishStatus: String = "published",
        videoQuality: String = "",
        durationSec: Long = 60L,
        onSuccess: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.publishEpisodeToSeries(
                series = series,
                episodeNumber = episodeNumber,
                episodeTitle = episodeTitle,
                episodeDescription = episodeDescription,
                videoUri = videoUri,
                videoUrlFallback = videoUrlFallback,
                isFree = isFree,
                priceYuan = priceYuan,
                publishStatus = publishStatus,
                videoQuality = videoQuality,
                durationSec = durationSec
            )
            _isBusy.value = false
            res.onSuccess { epId ->
                val msg = if (publishStatus == "draft") {
                    "تم حفظ الحلقة كمسودة ($epId)"
                } else {
                    "تم نشر الحلقة ${episodeNumber.toString().padStart(2, '0')} بنجاح 🎬"
                }
                _events.tryEmit(msg)
                onSuccess(epId)
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر نشر الحلقة")
            }
        }
    }

    fun updateEpisodeDetails(
        episodeId: String,
        seriesId: String,
        episodeNumber: Long,
        title: String,
        description: String,
        priceYuan: Long,
        free: Boolean,
        status: String,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.updateEpisodeDetails(
                episodeId = episodeId,
                seriesId = seriesId,
                episodeNumber = episodeNumber,
                title = title,
                description = description,
                priceYuan = priceYuan,
                free = free,
                status = status
            )
            _isBusy.value = false
            res.onSuccess {
                _events.tryEmit("تم حفظ تعديلات الحلقة بنجاح")
                onSuccess()
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر تحديث الحلقة")
            }
        }
    }

    fun deleteEpisode(episode: Episode, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.deleteEpisode(episode)
            _isBusy.value = false
            res.onSuccess {
                _events.tryEmit("تم حذف الحلقة ${episode.episodeNumber.toString().padStart(2, '0')}")
                onSuccess()
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر حذف الحلقة")
            }
        }
    }

    fun deleteSeriesCompletely(seriesId: String, title: String, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.deleteSeriesCompletely(seriesId)
            _isBusy.value = false
            res.onSuccess {
                _events.tryEmit("تم حذف مسلسل «$title» وجميع حلقاته")
                onSuccess()
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر حذف المسلسل")
            }
        }
    }

    fun toggleSeriesHeart(series: Series) {
        viewModelScope.launch {
            val liked = heartedSeriesIds.value.contains(series.id)
            repository.toggleSeriesHeart(series, liked).onFailure {
                _events.tryEmit(it.message ?: "تعذر تحديث التفاعل")
            }
        }
    }

    fun toggleEpisodeHeart(episode: Episode) {
        viewModelScope.launch {
            val liked = heartedEpisodeIds.value.contains(episode.id)
            repository.toggleEpisodeHeart(episode, liked).onFailure {
                _events.tryEmit(it.message ?: "تعذر تحديث التفاعل")
            }
        }
    }

    fun toggleFollowChannel(channel: Channel) {
        viewModelScope.launch {
            val following = followedChannelIds.value.contains(channel.id)
            repository.toggleFollowChannel(channel, following).onFailure {
                _events.tryEmit(it.message ?: "تعذر تحديث المتابعة")
            }
        }
    }

    fun recordEpisodeView(seriesId: String, episodeId: String) {
        viewModelScope.launch {
            repository.recordView(seriesId, episodeId)
        }
    }

    fun startPaidWatchSession(
        episode: Episode,
        watchSessionId: String,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val profile = userProfile.value
            if (profile == null) {
                _events.tryEmit("جاري تحميل بيانات المحفظة...")
                return@launch
            }
            if (profile.isFrozen) {
                _events.tryEmit("الحساب مجمد حالياً (${profile.frozenReason.ifBlank { "مخالفة السياسات" }})")
                return@launch
            }
            // Already unlocked for this exact session? Do not re-charge!
            if (_unlockedWatchSessions.value[episode.id] == watchSessionId) {
                onSuccess()
                return@launch
            }
            _isBusy.value = true
            val res = repository.startPaidWatchSession(episode, watchSessionId)
            _isBusy.value = false
            res.onSuccess { tx ->
                _unlockedWatchSessions.update { it + (episode.id to watchSessionId) }
                if (tx.amount > 0L) {
                    _events.tryEmit(
                        "تم خصم ${tx.amount} YUAN • المتبقي: ${tx.balanceAfter} YUAN (${tx.referenceNumber})"
                    )
                }
                onSuccess()
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر بدء جلسة المشاهدة")
            }
        }
    }

    fun submitBaridiMobTopUp(
        pkg: TopUpPackage,
        paymentReference: String,
        receiptUri: Uri?,
        onSuccess: (TopUpRequest) -> Unit = {}
    ) {
        viewModelScope.launch {
            val profile = userProfile.value ?: UserProfile(
                userId = currentUserId,
                displayName = Firebase.auth.currentUser?.displayName ?: "مستخدم",
                email = Firebase.auth.currentUser?.email ?: ""
            )
            _isBusy.value = true
            val res = repository.submitBaridiMobTopUpRequest(profile, pkg, paymentReference, receiptUri)
            _isBusy.value = false
            res.onSuccess { created ->
                _events.tryEmit("تم إرسال طلب الشحن (${created.requestNumber}) بنجاح • الحالة: قيد المراجعة")
                onSuccess(created)
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر إرسال طلب الشحن")
            }
        }
    }

    fun startEdahabiaPayment(
        pkg: TopUpPackage,
        onCheckoutReady: (TopUpRequest, String) -> Unit
    ) {
        viewModelScope.launch {
            val profile = userProfile.value ?: UserProfile(
                userId = currentUserId,
                displayName = Firebase.auth.currentUser?.displayName ?: "مستخدم",
                email = Firebase.auth.currentUser?.email ?: ""
            )
            _isBusy.value = true
            val res = repository.startEdahabiaTopUp(
                userProfile = profile,
                pkg = pkg,
                gatewayBaseUrl = appConfig.value.paymentGatewayUrl
            )
            _isBusy.value = false
            res.onSuccess { (created, checkoutUrl) ->
                _activeEdahabiaRequest.value = created
                onCheckoutReady(created, checkoutUrl)
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر بدء الدفع بالبطاقة الذهبية")
            }
        }
    }

    fun verifyEdahabiaPayment(request: TopUpRequest) {
        viewModelScope.launch {
            val gatewayUrl = appConfig.value.paymentGatewayUrl
            if (gatewayUrl.isBlank()) {
                _events.tryEmit("رابط بوابة الدفع غير مهيأ للتحقق من العملية.")
                return@launch
            }
            _isBusy.value = true
            val res = repository.verifyEdahabiaPayment(request, gatewayUrl)
            _isBusy.value = false
            res.onSuccess { verifyResult ->
                when (verifyResult.status) {
                    "paid" -> _events.tryEmit("تم تأكيد الدفع من البوابة! يتم تحديث رصيد YUAN من الخادم.")
                    "pending" -> _events.tryEmit("العملية لا تزال قيد التأكيد لدى البوابة، حاول التحقق بعد لحظات.")
                    else -> _events.tryEmit(
                        verifyResult.message.ifBlank { "لم يكتمل الدفع بالبطاقة الذهبية (${verifyResult.status})." }
                    )
                }
                if (verifyResult.status != "pending") {
                    _activeEdahabiaRequest.value = null
                }
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر التحقق من حالة الدفع")
            }
        }
    }

    fun handleEdahabiaCallbackRequestId(requestId: String) {
        val target = myTopUpRequests.value.firstOrNull { it.id == requestId }
            ?: _activeEdahabiaRequest.value?.takeIf { it.id == requestId }
        if (target != null) {
            verifyEdahabiaPayment(target)
        } else {
            _events.tryEmit("تمت العودة من بوابة الدفع للطلب $requestId — جاري مزامنة الحالة")
        }
    }

    fun cancelEdahabiaPayment(requestId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.cancelEdahabiaRequest(requestId)
                .onSuccess {
                    _activeEdahabiaRequest.value = null
                    _events.tryEmit("تم إلغاء عملية الدفع بالبطاقة الذهبية")
                }
                .onFailure { _events.tryEmit(it.message ?: "تعذر إلغاء الطلب") }
            _isBusy.value = false
        }
    }

    fun toggleSaveSeries(series: Series) {
        viewModelScope.launch {
            val saved = savedSeries.value.any { it.seriesId == series.id }
            repository.toggleSaveSeries(series, saved).onSuccess {
                _events.tryEmit(if (saved) "تمت الإزالة من مكتبتي" else "تم الحفظ في مكتبتي")
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر تحديث المكتبة")
            }
        }
    }

    fun saveWatchProgress(episode: Episode, coverUrl: String, positionMs: Long, durationMs: Long) {
        viewModelScope.launch {
            repository.saveWatchProgress(episode, coverUrl, positionMs, durationMs)
        }
    }

    fun downloadEpisode(episode: Episode, coverUrl: String) {
        viewModelScope.launch {
            val access = hasEpisodeAccessInSession(episode)
            val res = downloadManager.downloadEpisode(currentUserId, episode, access, coverUrl)
            res.onSuccess {
                _events.tryEmit("تم تنزيل الحلقة للمشاهدة دون إنترنت")
            }.onFailure {
                _events.tryEmit(it.message ?: "فشل التنزيل")
            }
        }
    }

    fun deleteDownloadedEpisode(episodeId: String) {
        viewModelScope.launch {
            downloadManager.deleteDownload(currentUserId, episodeId).onSuccess {
                _events.tryEmit("تم حذف الحلقة المحملة")
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر الحذف")
            }
        }
    }

    // --- Admin Actions ---

    fun findUserByDramaId(dramaId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.findUserByDramaId(dramaId)
                .onSuccess { user ->
                    _searchedAdminUser.value = user
                    if (user == null) {
                        _events.tryEmit("لم يتم العثور على زبون بهذا المعرّف")
                    }
                }
                .onFailure { _events.tryEmit(it.message ?: "تعذر البحث") }
            _isBusy.value = false
        }
    }

    fun clearSearchedUser() {
        _searchedAdminUser.value = null
    }

    fun markTopUpUnderReview(request: TopUpRequest) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.markTopUpUnderReview(request)
                .onSuccess { _events.tryEmit("تم تحويل الطلب ${request.requestNumber.ifBlank { request.id }} إلى قيد المراجعة") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر تحديث حالة الطلب") }
            _isBusy.value = false
        }
    }

    fun approveTopUpRequest(request: TopUpRequest) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.approveTopUpRequest(request)
                .onSuccess { _events.tryEmit("تم تأكيد الدفع وشحن ${request.yuanAmount} YUAN للزبون ${request.dramaId}") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر الموافقة على الطلب") }
            _isBusy.value = false
        }
    }

    fun rejectTopUpRequest(request: TopUpRequest, note: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.rejectTopUpRequest(request, note)
                .onSuccess { _events.tryEmit("تم رفض طلب الشحن وتسجيل السبب") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر الرفض") }
            _isBusy.value = false
        }
    }

    fun addCompensationBalance(targetUserId: String, amount: Long, reason: String, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.addCompensationBalance(targetUserId, amount, reason)
                .onSuccess {
                    _events.tryEmit("تمت إضافة $amount YUAN كرصيد تعويضي وتسجيل العملية")
                    onSuccess()
                }
                .onFailure { _events.tryEmit(it.message ?: "تعذر إضافة الرصيد التعويضي") }
            _isBusy.value = false
        }
    }

    fun setUserFreezeStatus(targetUserId: String, freeze: Boolean, reason: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.setUserFreezeStatus(targetUserId, freeze, reason)
                .onSuccess {
                    _events.tryEmit(if (freeze) "تم تجميد الحساب بنجاح" else "تم فك تجميد الحساب بنجاح")
                }
                .onFailure { _events.tryEmit(it.message ?: "تعذر تحديث حالة الحساب") }
            _isBusy.value = false
        }
    }

    fun saveTopUpPackage(
        packageId: String?,
        title: String,
        subtitle: String,
        amountDzd: Long,
        yuanAmount: Long,
        active: Boolean,
        sortOrder: Long,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.saveTopUpPackage(packageId, title, subtitle, amountDzd, yuanAmount, active, sortOrder)
                .onSuccess {
                    _events.tryEmit("تم حفظ باقة الشحن بنجاح")
                    onSuccess()
                }
                .onFailure { _events.tryEmit(it.message ?: "تعذر حفظ الباقة") }
            _isBusy.value = false
        }
    }

    fun deleteTopUpPackage(packageId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.deleteTopUpPackage(packageId)
                .onSuccess { _events.tryEmit("تم حذف باقة الشحن") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر حذف الباقة") }
            _isBusy.value = false
        }
    }

    fun seedDefaultPackagesIfEmpty() {
        viewModelScope.launch {
            repository.seedDefaultPackagesIfEmpty()
        }
    }

    fun updateEpisodePricing(episodeId: String, priceYuan: Long, free: Boolean) {
        viewModelScope.launch {
            repository.updateEpisodePricing(episodeId, priceYuan, free)
                .onSuccess { _events.tryEmit("تم تحديث سعر الحلقة") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر التحديث") }
        }
    }

    fun updateSeriesHeartGoal(seriesId: String, heartGoal: Long) {
        viewModelScope.launch {
            repository.updateSeriesHeartGoal(seriesId, heartGoal)
                .onSuccess { _events.tryEmit("تم تحديث هدف القلوب") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر التحديث") }
        }
    }

    fun setContentStatus(collection: String, docId: String, status: String) {
        viewModelScope.launch {
            repository.setContentStatus(collection, docId, status)
                .onSuccess { _events.tryEmit("تم تحديث حالة المحتوى") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر التحديث") }
        }
    }

    fun adjustUserBalance(targetUserId: String, newBalance: Long) {
        viewModelScope.launch {
            repository.adjustUserBalance(targetUserId, newBalance)
                .onSuccess { _events.tryEmit("تم تحديث رصيد المستخدم") }
                .onFailure { _events.tryEmit(it.message ?: "تعذر تحديث الرصيد") }
        }
    }

    fun updateAppConfig(
        defaultEpisodePrice: Long,
        defaultHeartGoal: Long,
        firstPackageDzd: Long,
        firstPackageYuan: Long,
        maintenanceMode: Boolean,
        baridiMobRip: String,
        ccpAccountNumber: String,
        ccpAccountHolder: String,
        paymentGatewayUrl: String
    ) {
        viewModelScope.launch {
            repository.updateAppConfig(
                defaultEpisodePrice = defaultEpisodePrice,
                defaultHeartGoal = defaultHeartGoal,
                firstPackageDzd = firstPackageDzd,
                firstPackageYuan = firstPackageYuan,
                maintenanceMode = maintenanceMode,
                baridiMobRip = baridiMobRip,
                ccpAccountNumber = ccpAccountNumber,
                ccpAccountHolder = ccpAccountHolder,
                paymentGatewayUrl = paymentGatewayUrl
            ).onSuccess {
                _events.tryEmit("تم حفظ إعدادات التطبيق والدفع بنجاح")
            }.onFailure {
                _events.tryEmit(it.message ?: "تعذر حفظ الإعدادات")
            }
        }
    }
}

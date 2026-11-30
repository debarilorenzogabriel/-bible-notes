package it.lgdb.biblenotes.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import it.lgdb.biblenotes.data.NotesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Collections

class SupportBillingManager(
    context: Context,
    private val repository: NotesRepository
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(
        SupportBillingUiState(
            contributionCount = repository.getSupportContributionCount()
        )
    )
    val uiState: StateFlow<SupportBillingUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<SupportBillingEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<SupportBillingEvent> = _events.asSharedFlow()

    @Volatile
    private var productDetailsMap: Map<String, ProductDetails> = emptyMap()

    @Volatile
    private var isConnecting = false

    private val consumingTokens = Collections.synchronizedSet(mutableSetOf<String>())

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        scope.launch {
            onPurchasesUpdatedInternal(billingResult, purchases)
        }
    }

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(purchasesUpdatedListener)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build()
        )
        .enableAutoServiceReconnection()
        .build()

    fun connectAndRefresh() {
        if (billingClient.isReady) {
            _uiState.update { it.copy(status = BillingConnectionStatus.READY) }
            queryProducts()
            queryUnconsumedPurchases()
            return
        }
        if (isConnecting) return

        isConnecting = true
        _uiState.update {
            it.copy(
                status = BillingConnectionStatus.CONNECTING,
                isLoadingProducts = true
            )
        }

        runCatching {
            billingClient.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: BillingResult) {
                    scope.launch {
                        isConnecting = false
                        if (billingResult.responseCode == BillingResponseCode.OK) {
                            _uiState.update { it.copy(status = BillingConnectionStatus.READY) }
                            queryProducts()
                            queryUnconsumedPurchases()
                        } else {
                            val nextStatus = if (SupportCatalogMapper.isBillingUnavailableCode(billingResult.responseCode)) {
                                BillingConnectionStatus.UNAVAILABLE
                            } else {
                                BillingConnectionStatus.DISCONNECTED
                            }
                            _uiState.update {
                                it.copy(
                                    status = nextStatus,
                                    isLoadingProducts = false
                                )
                            }
                        }
                    }
                }

                override fun onBillingServiceDisconnected() {
                    scope.launch {
                        isConnecting = false
                        _uiState.update {
                            it.copy(
                                status = BillingConnectionStatus.DISCONNECTED,
                                isLoadingProducts = false,
                                activePurchaseProductId = null
                            )
                        }
                    }
                }
            })
        }.onFailure {
            isConnecting = false
            _uiState.update {
                it.copy(
                    status = BillingConnectionStatus.UNAVAILABLE,
                    isLoadingProducts = false
                )
            }
        }
    }

    fun onResume() {
        if (billingClient.isReady) {
            queryUnconsumedPurchases()
            if (!uiState.value.hasAnyAvailableProduct) {
                queryProducts()
            }
        } else {
            connectAndRefresh()
        }
    }

    fun launchPurchase(activity: Activity, productId: String) {
        val details = productDetailsMap[productId]
        if (!billingClient.isReady || details == null) {
            connectAndRefresh()
            _events.tryEmit(SupportBillingEvent.StoreUnavailable)
            return
        }

        val offerDetails = details.oneTimePurchaseOfferDetailsList?.firstOrNull()
            ?: details.oneTimePurchaseOfferDetails
        val offerToken = offerDetails?.offerToken

        val productParamsBuilder = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
        if (!offerToken.isNullOrBlank()) {
            productParamsBuilder.setOfferToken(offerToken)
        }

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParamsBuilder.build()))
            .build()

        _uiState.update { it.copy(activePurchaseProductId = productId) }
        val result = billingClient.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingResponseCode.OK) {
            _uiState.update { it.copy(activePurchaseProductId = null) }
            if (SupportCatalogMapper.isBillingUnavailableCode(result.responseCode)) {
                _events.tryEmit(SupportBillingEvent.StoreUnavailable)
            } else if (result.responseCode != BillingResponseCode.USER_CANCELED) {
                _events.tryEmit(
                    SupportBillingEvent.Error(
                        responseCode = result.responseCode,
                        debugMessage = result.debugMessage
                    )
                )
            }
        }
    }

    fun destroy() {
        runCatching { billingClient.endConnection() }
        scope.cancel()
    }

    private fun queryProducts() {
        val productList = SupportTierId.entries.map { tier ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(tier.productId)
                .setProductType(ProductType.INAPP)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        _uiState.update { it.copy(isLoadingProducts = true) }

        billingClient.queryProductDetailsAsync(params) { billingResult, queryProductDetailsResult ->
            scope.launch {
                if (billingResult.responseCode == BillingResponseCode.OK) {
                    val fetchedList = queryProductDetailsResult.productDetailsList
                    val detailsById = fetchedList.associateBy { it.productId }
                    productDetailsMap = detailsById

                    val snapshots = detailsById.mapValues { (productId, details) ->
                        val offer = details.oneTimePurchaseOfferDetailsList?.firstOrNull()
                            ?: details.oneTimePurchaseOfferDetails
                        StoreOfferSnapshot(
                            productId = productId,
                            formattedPrice = offer?.formattedPrice.orEmpty(),
                            storeTitle = details.name
                        )
                    }
                    val mergedTiers = SupportCatalogMapper.mergeCatalogWithStoreOffers(snapshots)
                    _uiState.update {
                        it.copy(
                            status = BillingConnectionStatus.READY,
                            tiers = mergedTiers,
                            isLoadingProducts = false
                        )
                    }
                } else {
                    val nextStatus = if (SupportCatalogMapper.isBillingUnavailableCode(billingResult.responseCode)) {
                        BillingConnectionStatus.UNAVAILABLE
                    } else {
                        _uiState.value.status
                    }
                    _uiState.update {
                        it.copy(
                            status = nextStatus,
                            isLoadingProducts = false
                        )
                    }
                }
            }
        }
    }

    private fun queryUnconsumedPurchases() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(ProductType.INAPP)
            .build()

        billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
            scope.launch {
                if (billingResult.responseCode == BillingResponseCode.OK) {
                    processPurchases(purchases, emitPendingEvent = false)
                }
            }
        }
    }

    private fun onPurchasesUpdatedInternal(
        billingResult: BillingResult,
        purchases: List<Purchase>?
    ) {
        when (billingResult.responseCode) {
            BillingResponseCode.OK -> {
                if (!purchases.isNullOrEmpty()) {
                    processPurchases(purchases, emitPendingEvent = true)
                } else {
                    _uiState.update { it.copy(activePurchaseProductId = null) }
                }
            }

            BillingResponseCode.USER_CANCELED -> {
                _uiState.update { it.copy(activePurchaseProductId = null) }
            }

            BillingResponseCode.ITEM_ALREADY_OWNED -> {
                _uiState.update { it.copy(activePurchaseProductId = null) }
                queryUnconsumedPurchases()
            }

            else -> {
                _uiState.update { it.copy(activePurchaseProductId = null) }
                if (SupportCatalogMapper.isBillingUnavailableCode(billingResult.responseCode)) {
                    _events.tryEmit(SupportBillingEvent.StoreUnavailable)
                } else {
                    _events.tryEmit(
                        SupportBillingEvent.Error(
                            responseCode = billingResult.responseCode,
                            debugMessage = billingResult.debugMessage
                        )
                    )
                }
            }
        }
    }

    private fun processPurchases(
        purchases: List<Purchase>,
        emitPendingEvent: Boolean
    ) {
        val knownIds = SupportTierId.allProductIds.toSet()
        val relevantPurchases = purchases.filter { purchase ->
            purchase.products.any { it in knownIds }
        }

        val hasPending = relevantPurchases.any { it.purchaseState == Purchase.PurchaseState.PENDING }
        _uiState.update { it.copy(hasPendingPurchase = hasPending) }

        if (hasPending && emitPendingEvent) {
            _uiState.update { it.copy(activePurchaseProductId = null) }
            _events.tryEmit(SupportBillingEvent.Pending)
        }

        relevantPurchases
            .filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
            .forEach { purchase ->
                consumeSupportPurchase(purchase)
            }
    }

    private fun consumeSupportPurchase(purchase: Purchase) {
        val token = purchase.purchaseToken
        if (!consumingTokens.add(token)) return

        val consumeParams = ConsumeParams.newBuilder()
            .setPurchaseToken(token)
            .build()

        billingClient.consumeAsync(consumeParams) { billingResult, _ ->
            scope.launch {
                consumingTokens.remove(token)
                _uiState.update { it.copy(activePurchaseProductId = null) }

                if (billingResult.responseCode == BillingResponseCode.OK) {
                    val isNew = repository.markPurchaseTokenProcessedAndIncrementIfNew(token)
                    _uiState.update {
                        it.copy(contributionCount = repository.getSupportContributionCount())
                    }
                    if (isNew) {
                        val productId = purchase.products.firstOrNull {
                            SupportTierId.fromProductId(it) != null
                        }.orEmpty()
                        _events.tryEmit(SupportBillingEvent.ThankYou(productId))
                    }
                } else {
                    _events.tryEmit(
                        SupportBillingEvent.Error(
                            responseCode = billingResult.responseCode,
                            debugMessage = billingResult.debugMessage
                        )
                    )
                }
            }
        }
    }
}

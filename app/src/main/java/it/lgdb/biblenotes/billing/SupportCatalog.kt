package it.lgdb.biblenotes.billing

enum class SupportTierId(val productId: String) {
    COFFEE("support_coffee"),
    MEAL("support_meal"),
    GENEROUS("support_generous");

    companion object {
        val allProductIds: List<String> = entries.map { it.productId }

        fun fromProductId(productId: String): SupportTierId? =
            entries.firstOrNull { it.productId == productId }
    }
}

enum class BillingConnectionStatus {
    CONNECTING,
    READY,
    UNAVAILABLE,
    DISCONNECTED
}

data class SupportTierUiModel(
    val tierId: SupportTierId,
    val formattedPrice: String? = null,
    val storeTitle: String? = null
) {
    val productId: String get() = tierId.productId
    val isAvailable: Boolean get() = !formattedPrice.isNullOrBlank()
}

data class SupportBillingUiState(
    val status: BillingConnectionStatus = BillingConnectionStatus.CONNECTING,
    val tiers: List<SupportTierUiModel> = defaultTiers(),
    val isLoadingProducts: Boolean = false,
    val activePurchaseProductId: String? = null,
    val hasPendingPurchase: Boolean = false,
    val contributionCount: Int = 0
) {
    val hasAnyAvailableProduct: Boolean
        get() = tiers.any { it.isAvailable }

    companion object {
        fun defaultTiers(): List<SupportTierUiModel> =
            SupportTierId.entries.map { tierId ->
                SupportTierUiModel(tierId = tierId)
            }
    }
}

sealed interface SupportBillingEvent {
    data class ThankYou(val productId: String) : SupportBillingEvent
    data object Pending : SupportBillingEvent
    data object StoreUnavailable : SupportBillingEvent
    data class Error(val responseCode: Int, val debugMessage: String) : SupportBillingEvent
}

data class StoreOfferSnapshot(
    val productId: String,
    val formattedPrice: String,
    val storeTitle: String
)

object SupportCatalogMapper {

    fun mergeCatalogWithStoreOffers(
        storeOffers: Map<String, StoreOfferSnapshot>
    ): List<SupportTierUiModel> {
        return SupportTierId.entries.map { tierId ->
            val snapshot = storeOffers[tierId.productId]
            SupportTierUiModel(
                tierId = tierId,
                formattedPrice = snapshot?.formattedPrice?.takeIf { it.isNotBlank() },
                storeTitle = snapshot?.storeTitle?.takeIf { it.isNotBlank() }
            )
        }
    }

    fun isBillingUnavailableCode(responseCode: Int): Boolean {
        // Matches BillingClient.BillingResponseCode constants:
        // FEATURE_NOT_SUPPORTED (-2), BILLING_UNAVAILABLE (3), DEVELOPER_ERROR (5)
        return responseCode == -2 || responseCode == 3
    }

    fun isRetryableConnectionCode(responseCode: Int): Boolean {
        // SERVICE_DISCONNECTED (-1), SERVICE_UNAVAILABLE (2), ERROR (6), NETWORK_ERROR (12)
        return responseCode == -1 || responseCode == 2 || responseCode == 6 || responseCode == 12
    }
}

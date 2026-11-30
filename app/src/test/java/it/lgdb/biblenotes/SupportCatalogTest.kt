package it.lgdb.biblenotes

import it.lgdb.biblenotes.billing.StoreOfferSnapshot
import it.lgdb.biblenotes.billing.SupportBillingUiState
import it.lgdb.biblenotes.billing.SupportCatalogMapper
import it.lgdb.biblenotes.billing.SupportTierId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportCatalogTest {

    @Test
    fun mergeCatalogWithStoreOffers_preservesOrderAndMarksUnavailableTiers() {
        val merged = SupportCatalogMapper.mergeCatalogWithStoreOffers(
            mapOf(
                SupportTierId.COFFEE.productId to StoreOfferSnapshot(
                    productId = SupportTierId.COFFEE.productId,
                    formattedPrice = "€1,99",
                    storeTitle = "Buy a coffee"
                ),
                SupportTierId.GENEROUS.productId to StoreOfferSnapshot(
                    productId = SupportTierId.GENEROUS.productId,
                    formattedPrice = "€9,99",
                    storeTitle = "Generous support"
                )
            )
        )

        assertEquals(3, merged.size)
        assertEquals(SupportTierId.COFFEE, merged[0].tierId)
        assertEquals("€1,99", merged[0].formattedPrice)
        assertTrue(merged[0].isAvailable)

        assertEquals(SupportTierId.MEAL, merged[1].tierId)
        assertNull(merged[1].formattedPrice)
        assertFalse(merged[1].isAvailable)

        assertEquals(SupportTierId.GENEROUS, merged[2].tierId)
        assertEquals("€9,99", merged[2].formattedPrice)
        assertTrue(merged[2].isAvailable)
    }

    @Test
    fun defaultUiState_hasNoAvailableProductsUntilStoreResponds() {
        val state = SupportBillingUiState()
        assertEquals(3, state.tiers.size)
        assertFalse(state.hasAnyAvailableProduct)
        assertEquals(0, state.contributionCount)
    }

    @Test
    fun responseCodeClassification_distinguishesUnavailableFromRetryable() {
        assertTrue(SupportCatalogMapper.isBillingUnavailableCode(3))
        assertTrue(SupportCatalogMapper.isBillingUnavailableCode(-2))
        assertFalse(SupportCatalogMapper.isBillingUnavailableCode(-1))

        assertTrue(SupportCatalogMapper.isRetryableConnectionCode(-1))
        assertTrue(SupportCatalogMapper.isRetryableConnectionCode(2))
        assertTrue(SupportCatalogMapper.isRetryableConnectionCode(12))
        assertFalse(SupportCatalogMapper.isRetryableConnectionCode(3))
    }
}

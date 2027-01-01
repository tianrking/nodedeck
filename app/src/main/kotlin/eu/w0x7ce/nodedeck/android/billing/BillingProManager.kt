package eu.w0x7ce.nodedeck.android.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import eu.w0x7ce.nodedeck.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ProBillingState(
    val isProUnlocked: Boolean = false,
    val activePlanLabel: String = "Free",
    val monthlyPrice: String = "$4.99/mo",
    val lifetimePrice: String = "$29.99",
    val billingReady: Boolean = false,
    val developerPreviewEnabled: Boolean = false,
    val statusMessage: String = "Ready",
)

/**
 * Google Play Billing Library v7 manager for NodeDeck Pro entitlements.
 *
 * Product IDs (aligned with `eu.w0x7ce.nodedeck` namespace):
 * - Monthly subscription: `eu.w0x7ce.nodedeck.pro.monthly`
 * - Lifetime unlock:      `eu.w0x7ce.nodedeck.pro.lifetime`
 */
class BillingProManager(context: Context) : PurchasesUpdatedListener {
    companion object {
        const val PRO_MONTHLY_ID = "eu.w0x7ce.nodedeck.pro.monthly"
        const val PRO_LIFETIME_ID = "eu.w0x7ce.nodedeck.pro.lifetime"
        private const val PREFS_NAME = "nodedeck_billing_prefs"
        private const val KEY_ENTITLED_PLAN = "entitled_plan"
        private const val KEY_DEV_PREVIEW = "dev_preview_pro"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var monthlyDetails: ProductDetails? = null
    private var lifetimeDetails: ProductDetails? = null

    private val cachedPlan = prefs.getString(KEY_ENTITLED_PLAN, null)
    private val cachedDevPreview = BuildConfig.DEBUG && prefs.getBoolean(KEY_DEV_PREVIEW, false)

    private val _state = MutableStateFlow(
        ProBillingState(
            isProUnlocked = !cachedPlan.isNullOrBlank() || cachedDevPreview,
            activePlanLabel = when {
                !cachedPlan.isNullOrBlank() -> cachedPlan
                cachedDevPreview -> "Pro (Dev Preview)"
                else -> "Free"
            },
            developerPreviewEnabled = cachedDevPreview,
            statusMessage = "Connecting to Google Play…",
        ),
    )
    val state: StateFlow<ProBillingState> = _state.asStateFlow()

    private val billingClient: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build(),
        )
        .build()

    fun startConnection() {
        if (billingClient.isReady) {
            queryProducts()
            restorePurchases()
            return
        }
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    _state.value = _state.value.copy(billingReady = true, statusMessage = "Play Billing Ready")
                    queryProducts()
                    restorePurchases()
                } else {
                    _state.value = _state.value.copy(
                        billingReady = false,
                        statusMessage = "Play Billing unavailable (${result.responseCode})",
                    )
                }
            }

            override fun onBillingServiceDisconnected() {
                _state.value = _state.value.copy(
                    billingReady = false,
                    statusMessage = "Play Billing disconnected",
                )
            }
        })
    }

    fun queryProducts() {
        if (!billingClient.isReady) return

        val subParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRO_MONTHLY_ID)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build(),
                ),
            ).build()
        billingClient.queryProductDetailsAsync(subParams) { res, list ->
            if (res.responseCode == BillingClient.BillingResponseCode.OK && list.isNotEmpty()) {
                val details = list.first()
                monthlyDetails = details
                val price = details.subscriptionOfferDetails
                    ?.firstOrNull()
                    ?.pricingPhases
                    ?.pricingPhaseList
                    ?.firstOrNull()
                    ?.formattedPrice
                if (!price.isNullOrBlank()) {
                    _state.value = _state.value.copy(monthlyPrice = "$price/mo")
                }
            }
        }

        val inAppParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRO_LIFETIME_ID)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build(),
                ),
            ).build()
        billingClient.queryProductDetailsAsync(inAppParams) { res, list ->
            if (res.responseCode == BillingClient.BillingResponseCode.OK && list.isNotEmpty()) {
                val details = list.first()
                lifetimeDetails = details
                val price = details.oneTimePurchaseOfferDetails?.formattedPrice
                if (!price.isNullOrBlank()) {
                    _state.value = _state.value.copy(lifetimePrice = price)
                }
            }
        }
    }

    fun restorePurchases() {
        if (!billingClient.isReady) {
            _state.value = _state.value.copy(statusMessage = "Play Billing not ready")
            return
        }
        val found = mutableSetOf<String>()
        billingClient.queryPurchasesAsync(
            QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build(),
        ) { res, purchases ->
            if (res.responseCode == BillingClient.BillingResponseCode.OK) {
                purchases.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }.forEach {
                    acknowledgeIfNeeded(it)
                    found.addAll(it.products)
                }
            }
            billingClient.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
            ) { res2, purchases2 ->
                if (res2.responseCode == BillingClient.BillingResponseCode.OK) {
                    purchases2.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }.forEach {
                        acknowledgeIfNeeded(it)
                        found.addAll(it.products)
                    }
                }
                applyEntitledProducts(found, "Purchases synced")
            }
        }
    }

    fun launchMonthlyPurchase(activity: Activity) {
        val details = monthlyDetails
        val offerToken = details?.subscriptionOfferDetails?.firstOrNull()?.offerToken
        if (!billingClient.isReady || details == null || offerToken == null) {
            _state.value = _state.value.copy(statusMessage = "Monthly product unavailable in Play Store")
            return
        }
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .setOfferToken(offerToken)
                        .build(),
                ),
            ).build()
        billingClient.launchBillingFlow(activity, flowParams)
    }

    fun launchLifetimePurchase(activity: Activity) {
        val details = lifetimeDetails
        if (!billingClient.isReady || details == null) {
            _state.value = _state.value.copy(statusMessage = "Lifetime product unavailable in Play Store")
            return
        }
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build(),
                ),
            ).build()
        billingClient.launchBillingFlow(activity, flowParams)
    }

    /** Strictly debug-only local Pro toggle so developers can test all Pro features before Play Console publishing. */
    fun setDeveloperPreviewPro(enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        prefs.edit().putBoolean(KEY_DEV_PREVIEW, enabled).apply()
        val entitled = prefs.getString(KEY_ENTITLED_PLAN, null)
        _state.value = _state.value.copy(
            developerPreviewEnabled = enabled,
            isProUnlocked = !entitled.isNullOrBlank() || enabled,
            activePlanLabel = when {
                !entitled.isNullOrBlank() -> entitled
                enabled -> "Pro (Dev Preview)"
                else -> "Free"
            },
            statusMessage = if (enabled) "Dev Preview Pro enabled" else "Dev Preview Pro disabled",
        )
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            val found = mutableSetOf<String>()
            purchases.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }.forEach {
                acknowledgeIfNeeded(it)
                found.addAll(it.products)
            }
            applyEntitledProducts(found, "Thank you for upgrading to NodeDeck Pro!")
        } else if (result.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
            _state.value = _state.value.copy(statusMessage = "Purchase canceled")
        } else {
            _state.value = _state.value.copy(statusMessage = "Billing error (${result.responseCode})")
        }
    }

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (!purchase.isAcknowledged) {
            val params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.purchaseToken)
                .build()
            billingClient.acknowledgePurchase(params) { /* best-effort */ }
        }
    }

    private fun applyEntitledProducts(products: Set<String>, msg: String) {
        val plan = when {
            products.contains(PRO_LIFETIME_ID) -> "Pro Lifetime"
            products.contains(PRO_MONTHLY_ID) -> "Pro Monthly"
            else -> null
        }
        prefs.edit().putString(KEY_ENTITLED_PLAN, plan).apply()
        val dev = _state.value.developerPreviewEnabled
        _state.value = _state.value.copy(
            isProUnlocked = plan != null || dev,
            activePlanLabel = when {
                plan != null -> plan
                dev -> "Pro (Dev Preview)"
                else -> "Free"
            },
            statusMessage = msg,
        )
    }

    fun endConnection() {
        runCatching { billingClient.endConnection() }
    }
}

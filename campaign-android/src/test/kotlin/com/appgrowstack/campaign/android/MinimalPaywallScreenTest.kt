package com.appgrowstack.campaign.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.appgrowstack.campaign.CampaignLegal
import com.appgrowstack.purchases.PurchaseIntroOffer
import com.appgrowstack.purchases.PurchasePackage
import com.appgrowstack.purchases.PurchasePaymentMode
import com.appgrowstack.purchases.PurchasePeriod
import com.appgrowstack.purchases.PurchasePeriodUnit
import com.appgrowstack.purchases.PurchasePlan
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xhdpi")
class MinimalPaywallScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val annual = PurchasePackage(
        "annual", "premium", PurchasePlan.ANNUAL, "¥6,000", 6_000_000_000, "JPY", PurchasePeriod(PurchasePeriodUnit.YEAR, 1),
        introOffer = PurchaseIntroOffer("¥0", PurchasePeriod(PurchasePeriodUnit.DAY, 7), 7, 1, PurchasePaymentMode.FREE_TRIAL, "¥6,000"),
        introEligible = true, displayName = "Premium",
    )
    private val monthly = PurchasePackage(
        "monthly", "premium", PurchasePlan.MONTHLY, "¥800", 800_000_000, "JPY", PurchasePeriod(PurchasePeriodUnit.MONTH, 1), displayName = "Premium",
    )
    private val lifetime = PurchasePackage("lifetime", "lifetime", PurchasePlan.LIFETIME, "¥12,000", 12_000_000_000, "JPY", displayName = "Premium")
    private val bought = mutableListOf<String>()
    private lateinit var view: View

    private fun show(packages: List<PurchasePackage>, text: MinimalPaywallText, fontScale: Float = 1f): List<MinimalPaywallPlan> {
        val plans = packages.map { MinimalPaywallPlan.of(it, text) }
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme {
                    Surface {
                        MinimalPaywallBody(
                            "Trente-Deux", plans, CampaignLegal("https://example.com/terms", "https://example.com/privacy"), text,
                            busy = false, purchase = { bought += it }, restore = { bought += "restore" },
                        )
                    }
                }
            }
        }
        return plans
    }

    private fun save(name: String) {
        val directory = System.getenv("PAYWALL_SNAPSHOT_DIR") ?: return
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(directory, "minimal-paywall-android-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun buys(plan: MinimalPaywallPlan) = hasClickAction() and hasText(plan.name) and hasText(plan.price)

    private fun everythingIsShown(text: MinimalPaywallText, name: String) {
        val plans = show(listOf(annual, monthly), text)
        save(name)
        for (plan in plans) compose.onNode(buys(plan)).assertIsDisplayed()
        for (line in plans.flatMap { it.details }.distinct() + listOf(text.renewal, text.restore, text.terms, text.privacy)) {
            compose.onNodeWithText(line).assertIsDisplayed()
        }
        compose.onNode(buys(plans.last())).performClick()
        compose.onNodeWithText(text.restore).performClick()
        assertEquals(listOf("monthly", "restore"), bought)
    }

    @Test
    fun `everything is on a small screen in Japanese`() = everythingIsShown(MinimalPaywallText.JAPANESE, "ja")

    @Test
    fun `everything is on a small screen in English`() = everythingIsShown(MinimalPaywallText.ENGLISH, "en")

    @Test
    fun `a product bought once shows no renewal`() {
        show(listOf(lifetime), MinimalPaywallText.JAPANESE)
        save("lifetime-ja")
        compose.onNodeWithText("1回だけのお支払い").assertIsDisplayed()
        compose.onNodeWithText(MinimalPaywallText.JAPANESE.renewal).assertDoesNotExist()
    }

    @Test
    fun `large text can be scrolled to the links`() {
        val text = MinimalPaywallText.JAPANESE
        show(listOf(annual, monthly), text, fontScale = 2f)
        compose.onNodeWithText(text.privacy).assertIsNotDisplayed()
        compose.onNodeWithText(text.privacy).performScrollTo().assertIsDisplayed()
        save("large-text-bottom")
    }
}

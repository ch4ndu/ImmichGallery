package com.udnahc.immichgallery.ui.screen.memories

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.udnahc.immichgallery.ui.component.LocalThumbnailEnvironment
import com.udnahc.immichgallery.ui.component.ThumbnailEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class MemoriesDateNavigationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun dayControlsStayAvailableThroughEmptyAndErrorAndCalendarUsesTheSelectedDay() {
        val dates = mutableListOf<LocalDate>()
        val today = LocalDate(2024, 3, 1)
        val leapDay = LocalDate(2024, 2, 29)
        val viewModel = MemoriesViewModel(
            loadMemories = { date ->
                dates += date
                if (dates.size == 2) Result.failure(IllegalStateException("offline"))
                else Result.success(emptyList())
            },
            apiKey = "",
            loadAssetDetail = { error("unused") },
            loadAssetStack = { error("unused") },
            now = { Instant.parse("2024-02-29T12:00:00Z") },
            systemTimeZone = { TimeZone.of("+14:00") },
            requestDispatcher = Dispatchers.Unconfined
        )
        compose.setContent {
            CompositionLocalProvider(LocalThumbnailEnvironment provides ThumbnailEnvironment(null, null)) {
                MaterialTheme { MemoriesScreen(onBack = {}, viewModel = viewModel) }
            }
        }

        compose.onNodeWithText("1 March 2024").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous day").performClick()
        compose.onNodeWithText("29 February 2024").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("No memories found for this day").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next day").performClick()
        compose.onNodeWithText("1 March 2024").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("1 March 2024").performClick()
        compose.onNode(hasText(" 15,", substring = true) and hasClickAction()).performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("15 March 2024").assertIsDisplayed()
        compose.onNodeWithText("Today").performClick()
        compose.onNodeWithText("1 March 2024").assertIsDisplayed()
        assertEquals(listOf(today, leapDay, leapDay, today, LocalDate(2024, 3, 15), today), dates)
    }
}

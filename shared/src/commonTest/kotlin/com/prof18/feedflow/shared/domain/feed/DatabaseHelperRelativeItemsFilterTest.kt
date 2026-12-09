package com.prof18.feedflow.shared.domain.feed

import app.cash.sqldelight.db.SqlDriver
import com.prof18.feedflow.core.model.ArticleOpenMode
import com.prof18.feedflow.core.model.FeedFilter
import com.prof18.feedflow.core.model.FeedGrouping
import com.prof18.feedflow.core.model.FeedItemId
import com.prof18.feedflow.core.model.FeedOrder
import com.prof18.feedflow.core.model.FeedSourceCategory
import com.prof18.feedflow.database.CloudArticleFlag
import com.prof18.feedflow.database.DatabaseHelper
import com.prof18.feedflow.shared.data.FeedAppearanceSettingsRepository
import com.prof18.feedflow.shared.test.KoinTestBase
import com.prof18.feedflow.shared.test.TestDispatcherProvider.testDispatcher
import com.prof18.feedflow.shared.test.buildFeedItem
import com.prof18.feedflow.shared.test.generators.FeedSourceGenerator
import com.prof18.feedflow.shared.test.insertFeedSourceWithCategory
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.koin.test.inject
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseHelperRelativeItemsFilterTest : KoinTestBase() {

    private val databaseHelper: DatabaseHelper by inject()
    private val sqlDriver: SqlDriver by inject()
    private val feedActionsRepository: FeedActionsRepository by inject()
    private val feedStateRepository: FeedStateRepository by inject()
    private val feedAppearanceSettingsRepository: FeedAppearanceSettingsRepository by inject()

    @Test
    fun `range selection and updates respect every filter including cloud pending flags`() = runTest(testDispatcher) {
        // Newest first: the target, and the unread items listed above and below it in each filter.
        val cases = listOf(
            RangeCase(FeedFilter.Bookmarks, "bookmarked", above = setOf("target"), below = setOf("hidden")),
            RangeCase(
                FeedFilter.Timeline,
                "bookmarked",
                above = setOf("new", "target", "sibling"),
                below = setOf("uncategorized", "other", "old"),
            ),
            // Marked read but still on screen: it keeps its position.
            RangeCase(
                FeedFilter.Timeline,
                "read",
                above = setOf("new", "target", "sibling", "bookmarked", "uncategorized", "other", "old"),
                below = emptySet(),
            ),
            RangeCase(FeedFilter.Read, "read", above = emptySet(), below = emptySet()),
            RangeCase(
                FeedFilter.Source(selectedSource),
                "target",
                above = setOf("new"),
                below = setOf("bookmarked", "old"),
            ),
            RangeCase(
                FeedFilter.Category(category),
                "sibling",
                above = setOf("new", "target"),
                below = setOf("bookmarked", "old"),
            ),
            RangeCase(FeedFilter.Uncategorized, "uncategorized", above = emptySet(), below = emptySet()),
            // Not in the list: its sort key still places it, as the date-based queries on main did.
            RangeCase(FeedFilter.Bookmarks, "new", above = emptySet(), below = setOf("target", "bookmarked", "hidden")),
        )
        for (case in cases) {
            for (above in listOf(true, false)) {
                seedItems()
                databaseHelper.ensureCloudSyncState(SESSION_ID)
                val expectedIds = if (above) case.above else case.below
                val selectedIds = if (above) {
                    databaseHelper.getUnreadItemIdsAbove(case.target, case.filter, FeedOrder.NEWEST_FIRST, false)
                } else {
                    databaseHelper.getUnreadItemIdsBelow(case.target, case.filter, FeedOrder.NEWEST_FIRST, false)
                }
                val context = "${case.filter}, target=${case.target}, above=$above"
                assertEquals(expectedIds, selectedIds.toSet(), context)

                databaseHelper.updateReadStatus(selectedIds.map { FeedItemId(it) }, true, cloudSessionId = SESSION_ID)

                assertEquals(expectedIds + "read", readItemIds(), context)
                val pending = databaseHelper.getCloudPendingArticleFlags(SESSION_ID)
                assertEquals(expectedIds, pending.map { it.itemId }.toSet(), context)
                pending.forEach {
                    assertEquals(CloudArticleFlag.READ, it.field, context)
                    assertEquals(true, it.value, context)
                }
            }
        }
    }

    @Test
    fun `repository bookmark mark above and below honors both feed orders`() = runTest(testDispatcher) {
        for (order in FeedOrder.entries) {
            for (above in listOf(true, false)) {
                seedItems()
                feedAppearanceSettingsRepository.setFeedOrder(order)
                feedStateRepository.updateFeedFilter(FeedFilter.Bookmarks)
                advanceUntilIdle()

                if (above) {
                    feedActionsRepository.markAllAboveAsRead("target")
                } else {
                    feedActionsRepository.markAllBelowAsRead("target")
                }
                advanceUntilIdle()

                val newer = above == (order == FeedOrder.NEWEST_FIRST)
                val expected = if (newer) {
                    setOf("read")
                } else {
                    setOf("bookmarked", "hidden", "read")
                }
                assertEquals(expected, readItemIds(), "$order, above=$above")
            }
        }
    }

    @Test
    fun `range actions in Read view leave unread articles untouched`() = runTest(testDispatcher) {
        seedItems()
        feedStateRepository.updateFeedFilter(FeedFilter.Read)
        advanceUntilIdle()

        feedActionsRepository.markAllAboveAsRead("read")
        feedActionsRepository.markAllBelowAsRead("read")
        advanceUntilIdle()

        assertEquals(setOf("read"), readItemIds())
    }

    @Test
    fun `mark above and below follow the grouped by feed order`() = runTest(testDispatcher) {
        for (order in FeedOrder.entries) {
            for (above in listOf(true, false)) {
                seedGroupedItems()
                feedAppearanceSettingsRepository.setFeedOrder(order)
                feedAppearanceSettingsRepository.setFeedGrouping(FeedGrouping.FEED)
                feedStateRepository.updateFeedFilter(FeedFilter.Timeline)
                advanceUntilIdle()

                val shown = feedStateRepository.feedState.value.map { it.id }
                val context = "$order, above=$above, shown=$shown"
                // Groups in case-insensitive title order, so the dates of neighbouring rows interleave.
                assertEquals(
                    listOf(alphaSource.id, betaSource.id, gammaSource.id),
                    feedStateRepository.feedState.value.map { it.feedSource.id }.distinct(),
                    context,
                )
                val targetIndex = shown.indexOf(GROUPED_TARGET)
                val expected = if (above) shown.take(targetIndex) else shown.drop(targetIndex + 1)

                if (above) {
                    feedActionsRepository.markAllAboveAsRead(GROUPED_TARGET)
                } else {
                    feedActionsRepository.markAllBelowAsRead(GROUPED_TARGET)
                }
                advanceUntilIdle()

                assertEquals(expected.toSet(), readItemIds(), context)
                val readInState = feedStateRepository.feedState.value.filter { it.isRead }.map { it.id }
                assertEquals(expected.toSet(), readInState.toSet(), context)
            }
        }
        feedAppearanceSettingsRepository.setFeedGrouping(FeedGrouping.NONE)
    }

    private suspend fun seedGroupedItems() {
        databaseHelper.deleteAll()
        listOf(betaSource, gammaSource, alphaSource).forEach { databaseHelper.insertFeedSourceWithCategory(it) }
        databaseHelper.insertFeedItems(
            listOf(
                buildFeedItem("gamma-1", "Gamma 1", 70, gammaSource),
                buildFeedItem("beta-1", "Beta 1", 60, betaSource),
                buildFeedItem("alpha-1", "Alpha 1", 50, alphaSource),
                buildFeedItem(GROUPED_TARGET, "Beta 2", 40, betaSource),
                buildFeedItem("gamma-2", "Gamma 2", 30, gammaSource),
                buildFeedItem("beta-3", "Beta 3", 20, betaSource),
                buildFeedItem("alpha-2", "Alpha 2", 10, alphaSource),
            ),
            lastSyncTimestamp = 0,
        )
    }

    private suspend fun seedItems() {
        databaseHelper.deleteAll()
        listOf(selectedSource, siblingSource, otherSource, uncategorizedSource, hiddenSource).forEach {
            databaseHelper.insertFeedSourceWithCategory(it)
        }
        databaseHelper.insertFeedItems(
            listOf(
                buildFeedItem("new", "New", 50, selectedSource),
                buildFeedItem("target", "Target", 40, selectedSource),
                buildFeedItem("sibling", "Sibling", 35, siblingSource),
                buildFeedItem("bookmarked", "Bookmarked", 30, selectedSource),
                buildFeedItem("hidden", "Hidden", 25, hiddenSource),
                buildFeedItem("blocked", "Blocked", 25, selectedSource),
                buildFeedItem("uncategorized", "Uncategorized", 20, uncategorizedSource),
                buildFeedItem("other", "Other", 15, otherSource),
                buildFeedItem("old", "Old", 10, selectedSource),
                buildFeedItem("read", "Read", 0, selectedSource),
            ),
            lastSyncTimestamp = 0,
        )
        listOf("target", "bookmarked", "hidden", "blocked", "read").forEach {
            databaseHelper.updateBookmarkStatus(FeedItemId(it), isBookmarked = true)
        }
        databaseHelper.updateReadStatus(FeedItemId("read"), isRead = true)
        databaseHelper.insertFeedSourcePreference(
            feedSourceId = hiddenSource.id,
            articleOpenMode = ArticleOpenMode.DEFAULT,
            isHidden = true,
            isPinned = false,
            isNotificationEnabled = false,
            isHideImagesEnabled = false,
        )
        sqlDriver.execute(
            identifier = null,
            sql = "UPDATE feed_item SET is_blocked = 1 WHERE url_hash = 'blocked'",
            parameters = 0,
        ).value
    }

    private suspend fun readItemIds(): Set<String> = databaseHelper.getAllFeedItemFlagsForCloud()
        .filter { it.isRead }
        .map { it.id }
        .toSet()

    private companion object {
        const val SESSION_ID = "relative-items-filter-session"
        val category = FeedSourceCategory(id = "selected-category", title = "Selected")
        val otherCategory = FeedSourceCategory(id = "other-category", title = "Other")
        val selectedSource = FeedSourceGenerator.feedSource(id = "selected", category = category)
        val siblingSource = FeedSourceGenerator.feedSource(id = "sibling", category = category)
        val otherSource = FeedSourceGenerator.feedSource(id = "other", category = otherCategory)
        val uncategorizedSource = FeedSourceGenerator.feedSource(id = "uncategorized")
        val hiddenSource = FeedSourceGenerator.feedSource(id = "hidden", category = otherCategory)
        const val GROUPED_TARGET = "beta-2"
        val alphaSource = FeedSourceGenerator.feedSource(id = "z-alpha", title = "alpha")
        val betaSource = FeedSourceGenerator.feedSource(id = "a-beta", title = "Beta")
        val gammaSource = FeedSourceGenerator.feedSource(id = "m-gamma", title = "gamma")
    }
}

private data class RangeCase(
    val filter: FeedFilter,
    val target: String,
    val above: Set<String>,
    val below: Set<String>,
)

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
        val cases = mapOf(
            FeedFilter.Bookmarks to setOf("target", "bookmarked", "hidden"),
            FeedFilter.Timeline to setOf("new", "target", "bookmarked", "sibling", "uncategorized", "other", "old"),
            FeedFilter.Read to emptySet(),
            FeedFilter.Source(selectedSource) to setOf("new", "target", "bookmarked", "old"),
            FeedFilter.Category(category) to setOf("new", "target", "bookmarked", "sibling", "old"),
            FeedFilter.Uncategorized to setOf("uncategorized"),
        )
        for ((filter, filterIds) in cases) {
            for (newer in listOf(true, false)) {
                seedItems()
                databaseHelper.ensureCloudSyncState(SESSION_ID)
                val target = if (newer) "old" else "new"
                val expectedIds = filterIds - target
                // Newest first, newer articles are listed above.
                val selectedIds = databaseHelper.getUnreadItemIdsBeside(
                    targetItemId = target,
                    feedFilter = filter,
                    sortOrder = FeedOrder.NEWEST_FIRST,
                    above = newer,
                )
                val context = "$filter, newer=$newer"
                assertEquals(expectedIds, selectedIds.toSet(), context)

                databaseHelper.updateReadStatus(
                    selectedIds.map { FeedItemId(it) },
                    isRead = true,
                    cloudSessionId = SESSION_ID,
                )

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
    fun `above and below split the list at every article including undated and same-date ones`() =
        runTest(testDispatcher) {
            databaseHelper.deleteAll()
            databaseHelper.insertFeedSourceWithCategory(selectedSource)
            databaseHelper.insertFeedItems(
                listOf("dated-30", "tie-20-a", "tie-20-b", "undated-a", "undated-b", "dated-10")
                    .mapIndexed { index, id -> buildFeedItem(id, id, 30L - index, selectedSource) },
                lastSyncTimestamp = 0,
            )
            sqlDriver.execute(
                identifier = null,
                sql = "UPDATE feed_item SET pub_date = CASE " +
                    "WHEN url_hash LIKE 'tie-%' THEN 20 WHEN url_hash LIKE 'undated-%' THEN NULL ELSE pub_date END",
                parameters = 0,
            ).value
            for (order in FeedOrder.entries) {
                val shown = databaseHelper.getFeedItems(
                    feedFilter = FeedFilter.Timeline,
                    pageSize = 100,
                    showReadItems = true,
                    sortOrder = order,
                ).map { it.url_hash }
                shown.forEachIndexed { index, target ->
                    val above = databaseHelper.getUnreadItemIdsBeside(target, FeedFilter.Timeline, order, above = true)
                    val below = databaseHelper.getUnreadItemIdsBeside(target, FeedFilter.Timeline, order, above = false)
                    assertEquals(shown.take(index).toSet(), above.toSet(), "$order, above $target")
                    assertEquals(shown.drop(index + 1).toSet(), below.toSet(), "$order, below $target")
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
        const val GROUPED_TARGET = "beta-2"
        val alphaSource = FeedSourceGenerator.feedSource(id = "z-alpha", title = "alpha")
        val betaSource = FeedSourceGenerator.feedSource(id = "a-beta", title = "Beta")
        val gammaSource = FeedSourceGenerator.feedSource(id = "m-gamma", title = "gamma")
        const val SESSION_ID = "relative-items-filter-session"
        val category = FeedSourceCategory(id = "selected-category", title = "Selected")
        val otherCategory = FeedSourceCategory(id = "other-category", title = "Other")
        val selectedSource = FeedSourceGenerator.feedSource(id = "selected", category = category)
        val siblingSource = FeedSourceGenerator.feedSource(id = "sibling", category = category)
        val otherSource = FeedSourceGenerator.feedSource(id = "other", category = otherCategory)
        val uncategorizedSource = FeedSourceGenerator.feedSource(id = "uncategorized")
        val hiddenSource = FeedSourceGenerator.feedSource(id = "hidden", category = otherCategory)
    }
}

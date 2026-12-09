package com.prof18.feedflow.shared.domain.feed

import app.cash.sqldelight.db.SqlDriver
import com.prof18.feedflow.core.model.FeedFilter
import com.prof18.feedflow.core.model.FeedOrder
import com.prof18.feedflow.core.model.FeedSourceCategory
import com.prof18.feedflow.database.DatabaseHelper
import com.prof18.feedflow.db.Feed_list_item
import com.prof18.feedflow.shared.test.KoinTestBase
import com.prof18.feedflow.shared.test.TestDispatcherProvider.testDispatcher
import com.prof18.feedflow.shared.test.buildFeedItem
import com.prof18.feedflow.shared.test.generators.FeedSourceGenerator
import com.prof18.feedflow.shared.test.insertFeedSourceWithCategory
import kotlinx.coroutines.test.runTest
import org.koin.test.inject
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseHelperGroupedBySourceTest : KoinTestBase() {

    private val databaseHelper: DatabaseHelper by inject()
    private val sqlDriver: SqlDriver by inject()

    @Test
    fun `grouped paging visits every row once in order at any page size`() = runTest(testDispatcher) {
        seedItems()
        for ((order, expected) in expectedOrder) {
            for (pageSize in 1L..4L) {
                val rows = mutableListOf<Feed_list_item>()
                do {
                    val page = databaseHelper.getFeedItems(
                        feedFilter = FeedFilter.Timeline,
                        pageSize = pageSize,
                        showReadItems = true,
                        sortOrder = order,
                        groupBySource = true,
                        afterItemId = rows.lastOrNull()?.url_hash,
                    )
                    rows += page
                } while (page.size.toLong() == pageSize)

                assertEquals(expected, rows.map { it.url_hash }, "$order, pageSize=$pageSize")
            }
        }
    }

    @Test
    fun `items above and below a target match the grouped list`() = runTest(testDispatcher) {
        seedItems()
        for ((order, shown) in expectedOrder) {
            shown.forEachIndexed { index, target ->
                val context = "$order, target=$target"
                assertEquals(
                    shown.take(index).toSet(),
                    databaseHelper.getUnreadItemIdsAbove(
                        target,
                        FeedFilter.Timeline,
                        order,
                        groupBySource = true,
                    ).toSet(),
                    context,
                )
                assertEquals(
                    shown.drop(index + 1).toSet(),
                    databaseHelper.getUnreadItemIdsBelow(
                        target,
                        FeedFilter.Timeline,
                        order,
                        groupBySource = true,
                    ).toSet(),
                    context,
                )
            }
        }
    }

    @Test
    fun `grouped positions respect the category filter`() = runTest(testDispatcher) {
        seedItems()
        val filter = FeedFilter.Category(category)
        // In the category the list is art-1, art-u, t1-b, t1-a, t1-u; the second "tech" feed is outside it.
        assertEquals(
            setOf("art-1", "art-u", "t1-b"),
            databaseHelper.getUnreadItemIdsAbove("t1-a", filter, FeedOrder.NEWEST_FIRST, groupBySource = true).toSet(),
        )
        assertEquals(
            setOf("t1-u"),
            databaseHelper.getUnreadItemIdsBelow("t1-a", filter, FeedOrder.NEWEST_FIRST, groupBySource = true).toSet(),
        )
    }

    @Test
    fun `paging stops if the cursor item was deleted`() = runTest(testDispatcher) {
        seedItems()
        sqlDriver.execute(
            identifier = null,
            sql = "DELETE FROM feed_item WHERE url_hash = 'art-u'",
            parameters = 0,
        ).value

        val page = databaseHelper.getFeedItems(
            feedFilter = FeedFilter.Timeline,
            pageSize = 10,
            showReadItems = true,
            sortOrder = FeedOrder.NEWEST_FIRST,
            groupBySource = true,
            afterItemId = "art-u",
        )

        assertEquals(emptyList(), page.map { it.url_hash })
    }

    private suspend fun seedItems() {
        databaseHelper.deleteAll()
        listOf(artSource, techSource, otherTechSource).forEach { databaseHelper.insertFeedSourceWithCategory(it) }
        databaseHelper.insertFeedItems(
            listOf(
                buildFeedItem("art-1", "Art 1", 30, artSource),
                buildFeedItem("art-u", "Art undated", 0, artSource),
                buildFeedItem("t1-a", "Tech A", 20, techSource),
                buildFeedItem("t1-b", "Tech B", 20, techSource),
                buildFeedItem("t1-u", "Tech undated", 0, techSource),
                buildFeedItem("t2-a", "Other tech A", 10, otherTechSource),
                buildFeedItem("t2-u", "Other tech undated", 0, otherTechSource),
            ),
            lastSyncTimestamp = 0,
        )
        sqlDriver.execute(
            identifier = null,
            sql = "UPDATE feed_item SET pub_date = NULL WHERE url_hash IN ('art-u', 't1-u', 't2-u')",
            parameters = 0,
        ).value
    }

    private companion object {
        val category = FeedSourceCategory(id = "grouped-category", title = "Grouped")
        val otherCategory = FeedSourceCategory(id = "grouped-other-category", title = "Other")

        // "Tech" and "tech" tie under NOCASE, so the feed id decides which comes first.
        val artSource = FeedSourceGenerator.feedSource(id = "s0", title = "Art", category = category)
        val techSource = FeedSourceGenerator.feedSource(id = "s1", title = "Tech", category = category)
        val otherTechSource = FeedSourceGenerator.feedSource(id = "s2", title = "tech", category = otherCategory)

        // Feeds by title A to Z in both orders. Inside a feed: by date, undated last when newest first
        // and first when oldest first; same-date rows by url_hash in the same direction as the date.
        val expectedOrder = mapOf(
            FeedOrder.NEWEST_FIRST to listOf("art-1", "art-u", "t1-b", "t1-a", "t1-u", "t2-a", "t2-u"),
            FeedOrder.OLDEST_FIRST to listOf("art-u", "art-1", "t1-u", "t1-a", "t1-b", "t2-u", "t2-a"),
        )
    }
}

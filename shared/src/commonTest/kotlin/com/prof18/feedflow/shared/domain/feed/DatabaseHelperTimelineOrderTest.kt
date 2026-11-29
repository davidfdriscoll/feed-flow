package com.prof18.feedflow.shared.domain.feed

import app.cash.sqldelight.db.SqlDriver
import com.prof18.feedflow.core.model.FeedFilter
import com.prof18.feedflow.core.model.FeedOrder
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

class DatabaseHelperTimelineOrderTest : KoinTestBase() {

    private val databaseHelper: DatabaseHelper by inject()
    private val sqlDriver: SqlDriver by inject()

    @Test
    fun `paging visits every row once in order at any page size`() = runTest(testDispatcher) {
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
                        afterItemId = rows.lastOrNull()?.url_hash,
                    )
                    rows += page
                } while (page.size.toLong() == pageSize)

                assertEquals(expected, rows.map { it.url_hash }, "$order, pageSize=$pageSize")
            }
        }
    }

    @Test
    fun `items above and below a target match the list`() = runTest(testDispatcher) {
        seedItems()
        for ((order, shown) in expectedOrder) {
            shown.forEachIndexed { index, target ->
                val context = "$order, target=$target"
                assertEquals(
                    shown.take(index).toSet(),
                    databaseHelper.getUnreadItemIdsAbove(target, FeedFilter.Timeline, order).toSet(),
                    context,
                )
                assertEquals(
                    shown.drop(index + 1).toSet(),
                    databaseHelper.getUnreadItemIdsBelow(target, FeedFilter.Timeline, order).toSet(),
                    context,
                )
            }
        }
    }

    @Test
    fun `paging stops if the cursor item was deleted`() = runTest(testDispatcher) {
        seedItems()
        sqlDriver.execute(
            identifier = null,
            sql = "DELETE FROM feed_item WHERE url_hash = 'b'",
            parameters = 0,
        ).value

        val page = databaseHelper.getFeedItems(
            feedFilter = FeedFilter.Timeline,
            pageSize = 10,
            showReadItems = true,
            sortOrder = FeedOrder.NEWEST_FIRST,
            afterItemId = "b",
        )

        assertEquals(emptyList(), page.map { it.url_hash })
    }

    private suspend fun seedItems() {
        databaseHelper.deleteAll()
        databaseHelper.insertFeedSourceWithCategory(source)
        databaseHelper.insertFeedItems(
            listOf(
                buildFeedItem("newest", "Newest", 30, source),
                buildFeedItem("b", "Tie B", 20, source),
                buildFeedItem("a", "Tie A", 20, source),
                buildFeedItem("oldest", "Oldest", 10, source),
                buildFeedItem("undated-2", "Undated 2", 0, source),
                buildFeedItem("undated-1", "Undated 1", 0, source),
            ),
            lastSyncTimestamp = 0,
        )
        sqlDriver.execute(
            identifier = null,
            sql = "UPDATE feed_item SET pub_date = NULL WHERE url_hash LIKE 'undated-%'",
            parameters = 0,
        ).value
    }

    private companion object {
        val source = FeedSourceGenerator.feedSource(id = "source")

        // By date; undated last when newest first and first when oldest first; exact ties by
        // url_hash in the same direction as the date, so one order is the other reversed.
        val expectedOrder = mapOf(
            FeedOrder.NEWEST_FIRST to listOf("newest", "b", "a", "oldest", "undated-2", "undated-1"),
            FeedOrder.OLDEST_FIRST to listOf("undated-1", "undated-2", "oldest", "a", "b", "newest"),
        )
    }
}

# Timeline pagination

Why `selectFeeds` (`FeedItem.sq`) and the cursor handling in `FeedStateRepository`
look the way they do.

## Keyset cursor, never LIMIT/OFFSET

`OFFSET` addresses rows by position: "skip the first N of whatever this query
returns right now". The timeline filters `is_read = 0` while mark-as-read-on-scroll
flips rows to read *as the user scrolls*, so the result set shrinks underneath and
position N stops meaning the same row — each page then skips about a page worth of
unread articles. That was issue #1319.

A cursor addresses rows by identity instead ("the rows sorting strictly after *this*
row"), so it survives the set changing.

When mark-as-read-on-scroll is enabled, newly read articles stay in the current
in-memory list so its rows do not shift during scrolling, even if auto-hide is
saved as enabled. A fresh timeline query still applies the normal unread filter
when showing read articles is off. Auto-hide ("Hide right away") becomes
effective again when mark-as-read-on-scroll is disabled and showing read
articles is off; showing read articles always keeps them in the list.

## One sort key

Every article list (timeline, category, feed, bookmarks, the widget) reads the `feed_list_item` view
(`View.sq`): one row per article with the feed columns the lists show, and its sort key:

| Part | Value |
|---|---|
| `sort_key` | `COALESCE(pub_date, -9223372036854775807)`: the date; undated rows get the smallest key |
| `url_hash` | tiebreak, so the key is unique |

The smallest key puts undated rows where SQLite already sorts NULLs (last when newest first, first
when oldest first), so there are no NULL branches. Newest first is the key descending, oldest first
the key ascending, so one order is exactly the other reversed, exact-date ties included.

`idx_feed_item_sort` indexes that key, followed by the columns the filters read (`feed_source_id`,
`is_read`, `is_bookmarked`, `is_blocked`). SQLite walks it in order, rejects filtered-out rows
without touching the table, and stops after `:pageSize` rows instead of sorting the whole list.

## Why two list queries

`selectFeeds` (newest first) and `selectFeedsOldestFirst` differ only in the cursor comparison and
the `ORDER BY` direction. SQLite fixes a statement's plan when it's prepared, before parameters are
bound, and it only skips the sort when the `ORDER BY` is the indexed key in a fixed direction. An
`ORDER BY CASE WHEN :sortOrder = ...`, or `sort_key * :direction`, reads the index and then sorts
every row (about 3 ms instead of 0.01 ms on 50k articles). Keep the two queries identical apart from
the direction, and keep the view's key expression character-for-character the same as the index's.

## Grouped by feed

With **Group by → Feed**, lists come from `selectFeedsGroupedByFeed`, and mark above/below uses
`selectUnreadIdsBesideItemGroupedByFeed`. Each feed is one block, ordered by
`(lower(feed title), feed id)` ascending in both orders. Inside a block the order is the same key
as the ungrouped list, in the direction of the sort order setting. The block order doesn't follow
`idx_feed_item_sort`, so a grouped list sorts the filtered rows, about as fast as the ungrouped list
was before that index, and one query with a direction `CASE` covers both orders. A single feed's
list is one block already, so `FeedStateRepository` pages it with the ungrouped queries.

## The cursor is the last item's id

`loadMoreFeeds` passes the id of the last loaded row as `:afterItemId`, and the query looks up that
row's key itself, so Kotlin never rebuilds it. "After the cursor" is one row-value comparison,
`(sort_key, url_hash) < (cursor's)` newest first and `>` oldest first. If the cursor row has been
deleted before the next page loads, its key is NULL and nothing compares after it: paging stops at
the loaded rows until the next reload.

## Positions use the same key

"Mark above/below as read" uses `selectUnreadIdsBesideItem`: the unread rows of the same filtered
list whose key is larger (`:newer = 1`) or smaller than the target's. Above is newer when newest first
and older when oldest first. It shares the list queries' filters and key, so the range matches the
screen without loading the list. The target's key is looked up whether or not it's read, since it may
have been marked read while it's still shown. `FeedStateRepository` passes the order the loaded pages
were fetched in, which can lag a just-changed setting.

## Easy to break

- Invalidate the cursor only *after* a query succeeds: a failed refresh leaves the list
  on screen, so a nulled cursor re-appends page one as duplicates.
- End of list is "last page shorter than page size", not `size % pageSize` —
  hide-read-items removes rows from the list, so its size proves nothing.
- `feed_list_item.sort_key` and `idx_feed_item_sort` must use the same key expression, and the list
  queries (`selectFeeds`, `selectFeedsOldestFirst`, `selectFeedsGroupedByFeed` and the two
  `selectUnreadIdsBesideItem*`) the same filters. A new filter column belongs in the index too, or each rejected row
  costs a table lookup.

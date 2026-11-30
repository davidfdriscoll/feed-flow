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

## One sort key, one query

Every article list (timeline, category, feed, bookmarks, the widget) comes from `selectFeeds`.
Its `ordered` CTE builds a single ascending sort key per row:

| Part | Value |
|---|---|
| `group_title`, `group_id` | the feed's lowercased title and id when **Group by feed** is on, so each feed is one block; `''` otherwise |
| `date_key` | `pub_date`, negated for newest first |
| `url_hash` | tiebreak, so the key is unique |

Undated rows get the extreme `date_key` that sorts them where SQLite sorts NULLs (last when newest
first, first when oldest first), so there are no NULL branches. Because the whole key is ascending,
"after the cursor" is a single row-value comparison, `(key) > (cursor's key)`.

Same-date rows break ties on `url_hash` ascending in both orders. The direction carries no meaning
(it is a hash); it only has to be total and the same everywhere.

## The cursor is the last item's id

`loadMoreFeeds` passes the id of the last loaded row as `:afterItemId`, and the query looks up that
row's key itself. Kotlin never rebuilds the key, so it can't drift from the `ORDER BY`. If that row
has been deleted before the next page loads, nothing sorts after a missing key: paging stops at the
loaded rows until the next reload.

## Positions come from the list

"Mark above/below as read" doesn't have queries of its own. `DatabaseHelper.splitListAt` runs
`selectFeeds` for the whole list (read rows included, since the target may have been marked read
while it's still shown) and splits it at the target, so the range always matches the screen.
`FeedStateRepository` passes the order the loaded pages were fetched in, which can lag a just-changed
setting. A target that isn't in the list has no position, so nothing is marked.

## Easy to break

- Invalidate the cursor only *after* a query succeeds: a failed refresh leaves the list
  on screen, so a nulled cursor re-appends page one as duplicates.
- End of list is "last page shorter than page size", not `size % pageSize` —
  hide-read-items removes rows from the list, so its size proves nothing.
- The cursor comparison must use the same key as the `ORDER BY`. Change one, change the other.

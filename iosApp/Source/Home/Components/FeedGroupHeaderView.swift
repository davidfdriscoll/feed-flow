//
//  FeedGroupHeaderView.swift
//  FeedFlow
//

import FeedFlowKit
import Nuke
import NukeUI
import SwiftUI

/// Section header shown above each feed's articles when the timeline is grouped by feed.
struct FeedGroupHeaderView: View {
    let feedSource: FeedSource
    let background: Color
    /// Extra side inset so the header lines up with rows that are centred to a max content width (iPad).
    var horizontalInset: CGFloat = 0

    private let iconSize: CGFloat = 22

    var body: some View {
        HStack(spacing: Spacing.small) {
            icon
                .frame(width: iconSize, height: iconSize)
                .background(Color.accentColor.opacity(0.15))
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                .accessibilityHidden(true)

            Text(feedSource.title)
                .font(.headline)
                // Plain-list section headers dim their content; keep the feed name at full contrast.
                .foregroundStyle(Color.primary)
                .lineLimit(1)

            Spacer(minLength: 0)
        }
        .padding(.horizontal, Spacing.regular + horizontalInset)
        .padding(.top, Spacing.medium)
        .padding(.bottom, Spacing.xxsmall)
        .frame(maxWidth: .infinity, alignment: .leading)
        // Opaque so rows scrolling under the pinned header don't show through, but the same colour as the list.
        .background(background)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }

    @ViewBuilder private var icon: some View {
        if let logoUrl = feedSource.logoUrl, let url = URL(string: logoUrl) {
            let request = ImageRequest.resized(url: url, size: CGSize(width: iconSize, height: iconSize))
            LazyImage(request: request) { state in
                if let image = state.image {
                    image
                        .resizable()
                        .scaledToFill()
                } else {
                    placeholder
                }
            }
        } else {
            placeholder
        }
    }

    private var placeholder: some View {
        Image(systemName: "square.stack.3d.up")
            .font(.system(size: 12))
            .foregroundStyle(Color.accentColor)
    }
}

/// A run of consecutive articles from the same feed in a list that is already ordered by feed.
struct FeedGroup: Identifiable {
    let id: String
    let feedSource: FeedSource
    var items: [(offset: Int, element: FeedItem)]

    static func groups(from items: [(offset: Int, element: FeedItem)]) -> [FeedGroup] {
        var groups: [FeedGroup] = []
        for item in items {
            if let last = groups.last, last.feedSource.id == item.element.feedSource.id {
                groups[groups.count - 1].items.append(item)
            } else {
                groups.append(
                    FeedGroup(
                        id: "\(item.element.feedSource.id)-\(item.offset)",
                        feedSource: item.element.feedSource,
                        items: [item]
                    )
                )
            }
        }
        return groups
    }
}

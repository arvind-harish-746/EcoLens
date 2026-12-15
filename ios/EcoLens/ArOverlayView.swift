import SwiftUI

struct BinVisualStyle {
    let accent: Color
    let badgeLabel: String
}

func styleForBinType(_ binType: String) -> BinVisualStyle {
    switch binType.lowercased() {
    case "blue_dry":
        return BinVisualStyle(accent: Color(red: 0.23, green: 0.51, blue: 0.96), badgeLabel: "Blue Dry Bin")
    case "green_wet":
        return BinVisualStyle(accent: Color(red: 0.13, green: 0.77, blue: 0.37), badgeLabel: "Green Wet Bin")
    case "red_hazardous":
        return BinVisualStyle(accent: Color(red: 0.94, green: 0.27, blue: 0.27), badgeLabel: "Red Hazardous")
    case "grey_general":
        return BinVisualStyle(accent: Color(red: 0.58, green: 0.64, blue: 0.72), badgeLabel: "Grey General")
    default:
        return BinVisualStyle(accent: Color(red: 0.96, green: 0.62, blue: 0.04), badgeLabel: "Check Disposal")
    }
}

struct ArOverlayView: View {
    let items: [TrackedOverlayItem]
    let analyzedWidth: Int
    let analyzedHeight: Int
    let pinnedCondition: String?
    let onSelectCondition: (String?) -> Void

    @State private var expandedId: String?

    var body: some View {
        GeometryReader { geo in
            let viewWidth = geo.size.width
            let viewHeight = geo.size.height
            let topSafe: CGFloat = 92
            let bottomSafe: CGFloat = 112
            let sidePad: CGFloat = 12
            let cardWidth: CGFloat = 248

            let mapped: [(TrackedOverlayItem, ScreenRect)] = items.map { item in
                let rect = OverlayGeometry.mapNormalizedBboxToScreen(
                    bbox: item.smoothedBbox,
                    imageWidth: analyzedWidth,
                    imageHeight: analyzedHeight,
                    viewWidth: viewWidth,
                    viewHeight: viewHeight
                )
                return (item, rect)
            }

            ZStack(alignment: .topLeading) {
                Canvas { context, _ in
                    for (item, rect) in mapped where rect.width >= 12 && rect.height >= 12 {
                        let color = styleForBinType(item.recommendation.binType).accent
                        let cornerLen = min(max(min(rect.width, rect.height) * 0.22, 16), 44)
                        var path = Path()

                        // Top-left
                        path.move(to: CGPoint(x: rect.left, y: rect.top + cornerLen))
                        path.addLine(to: CGPoint(x: rect.left, y: rect.top))
                        path.addLine(to: CGPoint(x: rect.left + cornerLen, y: rect.top))
                        // Top-right
                        path.move(to: CGPoint(x: rect.right - cornerLen, y: rect.top))
                        path.addLine(to: CGPoint(x: rect.right, y: rect.top))
                        path.addLine(to: CGPoint(x: rect.right, y: rect.top + cornerLen))
                        // Bottom-left
                        path.move(to: CGPoint(x: rect.left, y: rect.bottom - cornerLen))
                        path.addLine(to: CGPoint(x: rect.left, y: rect.bottom))
                        path.addLine(to: CGPoint(x: rect.left + cornerLen, y: rect.bottom))
                        // Bottom-right
                        path.move(to: CGPoint(x: rect.right - cornerLen, y: rect.bottom))
                        path.addLine(to: CGPoint(x: rect.right, y: rect.bottom))
                        path.addLine(to: CGPoint(x: rect.right, y: rect.bottom - cornerLen))

                        context.stroke(
                            path,
                            with: .color(color),
                            style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round)
                        )
                    }
                }
                .allowsHitTesting(false)

                ForEach(mapped, id: \.0.id) { pair in
                    let item = pair.0
                    let rect = pair.1
                    if rect.width >= 12 && rect.height >= 12 {
                        let isExpanded = expandedId == item.id
                        let estimatedHeight: CGFloat = isExpanded ? 196 : 124
                        let gap: CGFloat = 10
                        let maxX = max(sidePad, viewWidth - cardWidth - sidePad)
                        let clampedX = min(max(rect.centerX - cardWidth / 2.0, sidePad), maxX)

                        let aboveY = rect.top - estimatedHeight - gap
                        let belowY = rect.bottom + gap
                        let chosenY: CGFloat = {
                            if aboveY >= topSafe {
                                return aboveY
                            } else if belowY + estimatedHeight <= viewHeight - bottomSafe {
                                return belowY
                            } else {
                                let maxY = max(topSafe, viewHeight - estimatedHeight - bottomSafe)
                                return min(max(rect.top + gap, topSafe), maxY)
                            }
                        }()

                        ArPopupCard(
                            item: item,
                            expanded: isExpanded,
                            pinnedCondition: pinnedCondition,
                            onToggleExpand: {
                                expandedId = isExpanded ? nil : item.id
                            },
                            onSelectCondition: onSelectCondition
                        )
                        .frame(width: cardWidth, alignment: .leading)
                        .position(x: clampedX + cardWidth / 2.0, y: chosenY + estimatedHeight / 2.0)
                    }
                }
            }
        }
    }
}

private struct ArPopupCard: View {
    let item: TrackedOverlayItem
    let expanded: Bool
    let pinnedCondition: String?
    let onToggleExpand: () -> Void
    let onSelectCondition: (String?) -> Void

    var body: some View {
        let style = styleForBinType(item.recommendation.binType)
        let confidencePct = min(max(Int((item.confidence * 100.0).rounded()), 0), 100)
        let displayLabel = item.label.replacingOccurrences(of: "_", with: " ").capitalized
        let displayAction = item.recommendation.action.replacingOccurrences(of: "_", with: " ").capitalized

        VStack(alignment: .leading, spacing: 5) {
            HStack(spacing: 6) {
                Circle()
                    .fill(style.accent)
                    .frame(width: 9, height: 9)
                Text("\(displayLabel) · \(confidencePct)%")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundColor(.white)
                    .lineLimit(1)
                Spacer(minLength: 4)
                Image(systemName: expanded ? "chevron.up" : "chevron.down")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(Color(white: 0.8))
            }

            HStack(spacing: 6) {
                Text(style.badgeLabel)
                    .font(.system(size: 11, weight: .bold))
                    .foregroundColor(style.accent)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background(style.accent.opacity(0.22))
                    .clipShape(RoundedRectangle(cornerRadius: 6))

                Text(displayAction)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundColor(Color(white: 0.88))
                    .lineLimit(1)
            }

            Text(item.recommendation.instruction)
                .font(.system(size: 12))
                .foregroundColor(Color(white: 0.94))
                .lineLimit(expanded ? 5 : 2)
                .fixedSize(horizontal: false, vertical: true)

            if expanded, let warning = item.recommendation.warning, !warning.isEmpty {
                HStack(alignment: .top, spacing: 5) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .font(.system(size: 11))
                        .foregroundColor(Color(red: 0.99, green: 0.65, blue: 0.65))
                    Text(warning)
                        .font(.system(size: 11))
                        .foregroundColor(Color(red: 1.0, green: 0.89, blue: 0.89))
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 5)
                .background(Color.red.opacity(0.22))
                .clipShape(RoundedRectangle(cornerRadius: 8))
            }

            if !item.availableConditions.isEmpty {
                FlowChipsLayout(spacing: 6) {
                    ForEach(item.availableConditions, id: \.self) { cond in
                        let selected = item.condition?.caseInsensitiveCompare(cond) == .orderedSame ||
                            pinnedCondition?.caseInsensitiveCompare(cond) == .orderedSame
                        Button {
                            onSelectCondition(selected ? nil : cond)
                        } label: {
                            Text(cond)
                                .font(.system(size: 10, weight: .semibold))
                                .foregroundColor(selected ? .white : Color(white: 0.88))
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                                .background(selected ? style.accent : Color.gray.opacity(0.32))
                                .clipShape(Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.top, 2)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(Color(red: 0.06, green: 0.09, blue: 0.16).opacity(0.84))
        .overlay(
            RoundedRectangle(cornerRadius: 14)
                .stroke(style.accent.opacity(0.7), lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .shadow(color: .black.opacity(0.35), radius: 6, x: 0, y: 3)
        .onTapGesture {
            onToggleExpand()
        }
    }
}

private struct FlowChipsLayout: Layout {
    let spacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        var currentX: CGFloat = 0
        var currentY: CGFloat = 0
        var lineHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if currentX > 0 && currentX + size.width > maxWidth {
                currentX = 0
                currentY += lineHeight + spacing
                lineHeight = 0
            }
            currentX += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
        return CGSize(width: maxWidth.isFinite ? maxWidth : currentX, height: currentY + lineHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var currentX = bounds.minX
        var currentY = bounds.minY
        var lineHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if currentX > bounds.minX && currentX + size.width > bounds.maxX {
                currentX = bounds.minX
                currentY += lineHeight + spacing
                lineHeight = 0
            }
            subview.place(at: CGPoint(x: currentX, y: currentY), proposal: ProposedViewSize(size))
            currentX += size.width + spacing
            lineHeight = max(lineHeight, size.height)
        }
    }
}

# ORBIT TRADE AI — Permanent UI Design Reference

This document records the user-approved visual reference supplied on 2026-12-25. Treat it as the source of truth for all future Android UI work. Do not ask the user to resend the reference image for routine project changes; consult this document first.

## Overall visual direction
- Premium, futuristic trading-terminal aesthetic: deep midnight/navy background, subtle space/planet atmosphere, electric-blue and cyan glow, crisp white typography, restrained green/red market-state colors.
- Keep the interface predominantly dark as shown in the reference, but preserve strong contrast and readable cards; avoid flat black screens and avoid introducing unrelated palettes.
- Rounded cards and panels, thin blue borders/highlights, subtle gradients and restrained glow. Consistent spacing, alignment, icon weight, corner radii, and bottom navigation across screens.
- Brand lockup: orbital blue planet/ring symbol; ORBIT wordmark in white; TRADE AI in cyan; tagline “Smarter Trading. Brighter Future.” / Persian equivalent where appropriate.
- Use a polished, legible Persian/English type system. Respect RTL for Persian and LTR for English, including mixed market symbols and numbers.

## Navigation and information architecture
- Persistent bottom navigation on primary screens: Home, Markets, Calendar, Reports, More (localized in Persian).
- More/drawer panel uses the ORBIT logo at top and compact rows with icons for Home, Markets, Economic Calendar, Reports, Accounts, Settings, Support.
- Keep page titles, selected navigation state, icons, and card styles consistent.

## Screen references visible in the approved image
1. Splash: centered orbital logo and ORBIT TRADE AI wordmark; luminous planet horizon; “Smart Trading Assistant / Powered by AI”; slim cyan progress indicator; version label.
2. Home/dashboard: profile/account summary card; balance and daily profit summary; four compact shortcuts (Markets, Analysis, Calendar, Reports); featured instrument chart card with timeframe selector; top movers section.
3. Markets: title and search; category tabs for Forex, Indices, Crypto, Commodities; dense instrument rows with flag/currency icons, symbol, quote, sparkline, and green/red percentage change; market-category tiles.
4. Instrument detail: back/title/favorite header; large quote and change; timeframe tabs; candlestick chart with volume; indicator shortcuts (MA, MACD, RSI, Bollinger); market-info metrics.
5. Economic calendar: date navigation; chronological event cards with country/region icon, time, currency, event name, impact badge; compact explanatory notice.
6. Market news: title and category filters; vertically stacked news cards with thumbnail, headline, source/time.
7. Reports: four colorful report tiles (performance, technical analysis, accounts, transactions) and monthly summary visualization with progress/ring chart and concise metrics.
8. Accounts: primary wallet/balance card; separate account cards with currency icon and balance; add-account action.
9. Settings: profile card; family management, notifications, display, privacy/security, about, help/support; logout row.
10. More drawer: logo, primary navigation list, support entry, and branded “Trade Smarter / Live Better” footer.

## Color and component guidance
- Base: midnight navy / near-black blue, not neutral pure black.
- Surfaces: slightly lighter navy-blue cards and panels, with subtle separation from the background.
- Primary accent: electric blue; secondary accent: cyan; white/off-white for main text; muted blue-gray for secondary labels.
- Positive values: green; negative values: red; impact levels: restrained amber/red/green badges.
- Charts: dark plotting surface, fine low-contrast grid, cyan/blue highlights, green bullish candles and red bearish candles, volume bars coordinated with candle direction.
- Icons: simple outlined/duotone blue icons, consistent size and stroke. Avoid emoji or mismatched icon families.
- Buttons: rounded rectangular, clear hierarchy, blue/cyan primary treatment, readable labels and visible pressed/selected states.

## Important product constraint — read-only
The supplied concept image depicts “Buy” and “Sell” buttons on the instrument detail screen. Those are visual inspiration only and MUST NOT be implemented as order-placement controls. ORBIT TRADE AI remains SIGNALS_ONLY / read-only: no broker order submission, no trade execution, and no order_send. Replace those visual slots with safe read-only actions such as “Create alert”, “Add to watchlist”, or “Analyze”, without implying a trade has been placed.

## Implementation rules
- Match the reference composition and visual language closely; do not make arbitrary redesign choices.
- Apply the same design system across every screen, not only the home page.
- Keep all existing functional capabilities unless explicitly removed; this document specifies presentation, not permission to remove features.
- Keep market data status honest: stale quotes must never be presented as live. Historical candles/technical analysis may remain available when the market is closed.
- Before changing global colors, typography, navigation, or card styles, consult this document.

## Layout discipline — mandatory
- The interface must feel calm, organized, and immediately understandable, not crowded or decorative. Visual fidelity does not mean copying every tiny element if it harms readability on Android phone screens.
- Give each screen one clear title, one short explanatory subtitle when useful, and one obvious primary content area. Group related controls together; do not scatter duplicate shortcuts or repeat the same account summary in multiple cards.
- Use a consistent spacing scale (8 / 12 / 16 / 20 / 24 dp), consistent card corner radius, and aligned left/right edges. Keep card heights compact and content-driven; avoid oversized empty hero panels.
- Establish hierarchy: page title > section title > key value/headline > supporting label. Use a limited number of font sizes and weights; avoid multiple competing banners, gradients, badges, and glow effects on one screen.
- Prefer clean vertical sections and simple 2-column grids for shortcuts/reports. Use compact rows for markets, news, calendar events, and accounts. Keep repeated rows identical in height, alignment, and icon placement.
- Put the most important information first. Secondary details belong in expandable sections or the relevant detail screen. Avoid duplicate navigation controls and duplicate sections.
- Keep the bottom navigation fixed and visually quiet, with five evenly spaced destinations and a clear selected state. Drawer and bottom navigation must use the same labels and icon language.
- Use one consistent component system for cards, chips, input fields, buttons, badges, and section headers across all screens. Color is for meaning and focus, not decoration.
- Ensure responsive fit on narrow Android screens: no clipped labels, overlapping controls, cramped touch targets, or horizontal overflow. Persian screens must be correctly RTL; symbols, prices, and timestamps remain correctly LTR.
- For every screen, prioritize scanability: a user should understand what the page does and where to look within a few seconds.

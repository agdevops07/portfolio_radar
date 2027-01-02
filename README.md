# PortfolioRadar

An Android app for tracking Indian stock portfolios shared between several portfolios and users, with live prices, technicals, alerts, trade tools and home screen widgets.

## Features

### Portfolio
- Total value, day and total P&L, and a value chart (1D, 1M, 6M, 1Y) compared with Nifty 50.
- Filter by user and portfolio, sort, or switch to a prices-only view.
- Live mode for frequent refresh, and a chip to hide rupee amounts.

### Stock page
Opens from Portfolio, Radar or Watchlist: price and day change, chart, your position, today's volume against the 20-day average, technicals, ratios, corporate events and news.

### Radar
Stage, moving averages (20/50/200D) and RSI for each holding. An imported JSON snapshot can be shown instead of live data.

### Watch
- **Watchlist** with ticker suggestions as you type.
- **Price alerts** above and/or below a level.
- **Mergers:** swap ratio and live spread, alerting at a chosen gap (default 5%).

### Tools (Settings → Tools)
| Tool | What it does |
|---|---|
| Sell | Reduces the seller's oldest lots, rebalances the balancing user's average to the broker's, tracks cash |
| Buy | Adds a lot, paid from the cash balance or new money |
| Switch | Sell one stock: how many shares of another can you buy |
| Average | New average, or shares needed to reach a target |
| Cash | Cash balance per portfolio and user |
| Split / Bonus | Adjusts quantity and price |
| Rename | Renames a portfolio or user |

Charges are estimates (sell about 0.11% + ₹16, buy about 0.12%) unless you type the actual figure. Every change is shown as a draft first.

### Alerts
| Alert | Condition |
|---|---|
| Big move | Holding moves by the set percentage in a day |
| 200-day average | Holding falls below it |
| Price level | Your above or below price is reached |
| Merger spread | Gap reaches the merger's threshold, either direction |
| Volume spike | Holding or watchlist stock reaches 2x (configurable) its 20-day average |

Each fires at most once a day, in market hours. The "Price alerts" switch controls only the first two.

### Widgets
Portfolio, Compact, Top Movers, Radar Pulse and Single Stock.

## Technicals

- Kotlin, Jetpack Compose (Material 3), coroutines. No third-party networking, charting or database libraries.
- Charts are drawn on Compose Canvas; widgets use RemoteViews.

| Data | Source |
|---|---|
| Quotes, intraday, daily history, search | Yahoo Finance (NSE, with BSE fallback) |
| SME and fallback history | Upstox |
| Ratios | Screener.in |
| News | Google News RSS |
| Holdings sync | GitHub Contents API |

These are public endpoints without a service guarantee; prices can be delayed or unavailable.

**Refresh** (market hours Monday to Friday, 9:10–16:15 IST; exchange holidays are not detected)

| What | How often |
|---|---|
| App screens | 15 s by default (configurable) |
| Widgets and background alerts | About 15 min (Android may delay) |
| Live mode | 60 s by default (configurable) |
| Daily history, including volume | Cached 15 min |

## Architecture

```
 Compose screens        Widgets          Live service / 15-min job
        \                  |                     /
                        Refresher  ──────────> Alerts
                       /        \
              YahooFinance    QuoteStore (cache)
              History (+Upstox)
 HoldingsStore <──> holdings.csv on phone <──> GitHub
```

`Refresher` is the single place quotes are fetched for holdings, watchlist, mergers and Nifty. Screens observe `QuoteStore` and `HoldingsStore` as Compose state.

### Source files (`app/src/main/java/com/portfolioradar/app`)
| File | Role |
|---|---|
| MainActivity | Theme, tabs, Radar screen, technical cards |
| PortfolioScreen, Charts | Portfolio view and charts |
| StockPage | Stock page, ticker search, volume figures |
| Watch | Watchlist, price alerts, mergers |
| Tools | Trade tools and cash |
| Settings, HoldingsScreen | Settings, holdings editor, import and sync |
| Holdings, GithubHoldings, DefaultHoldings | Lot model, CSV, GitHub, seed data |
| Quotes, YahooFinance, History, LiveRadar | Data fetching and caching |
| Indicators, Fundamentals, Market | Calculations, ratios, market hours |
| News, Events | News and corporate actions |
| Alerts, LiveService | Notifications and Live mode |
| PortfolioWidget, ExtraWidgets, WidgetConfigActivity, WidgetMath | Widgets |

## Data and privacy

| Data | Where it lives |
|---|---|
| Holdings | `holdings.csv` in app storage; pushed to GitHub only when you choose |
| GitHub token | Encrypted with Android Keystore |
| Cash, watchlist, alerts, mergers, settings | On the phone only; lost if app data is cleared |

CSV header: `ticker,quantity,weighted_avg_buy_price,buy_date,Holder,User` (`Holder` is shown as "Portfolio").

The default holdings repository is `agdevops07/portfolio-tracker-gh`. It is public, so anything pushed there is visible to everyone.

## Build

Open the project in Android Studio, sync Gradle and run on a device. Allow notifications for alerts. To push holdings, add a GitHub token with write access to the repository's contents under Settings → Holdings.


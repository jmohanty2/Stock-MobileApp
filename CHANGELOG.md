# Changelog

All notable changes to Apex Stocks (Personal Stock Tracker) are documented here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.0.0] - 2026-11-29

### Added
- Splash screen ("Welcome to Apex Stocks") with a Begin button and swipe-up gesture.
- Watchlist: add US tickers validated against Finnhub ("Stock Not Found" for invalid symbols), live price, daily change with ▲/▼ trend and sparkline, refresh every 60 seconds while open, "Last updated" time, swipe or tap to remove with a 4-second Undo, "Network Error" banner with Retry (FR-W1–W12).
- Portfolio: prominent total value with a value chart, today's and total gain/loss per holding and overall, add holdings with shares and average price, edit shares, remove with confirmation (FR-P1–P9).
- Stock Details: quote, five indicators (5- and 30-day change, 20-day average, 30-day high/low, volatility) and a 30-day price chart (FR-D1–D4).
- Price alerts by percent or target price, rising or falling, with "Invalid Value" validation and a "Triggered" state (FR-D5–D8).
- Push notifications: alert check every 15 minutes with WorkManager, each alert fires exactly once, notifications open Stock Details (FR-A1–A4, FR-A6–A7).
- Daily slow-moving stock reminders (FR-A5).
- Room repositories backed by Finnhub (quotes, search) and Alpha Vantage (daily history), with offline cache.
- Rate limiting: 60 quote calls per minute, 2-minute back-off after HTTP 429, 22 history calls per day.
- Profile screen and bottom navigation (Home, Portfolio, Profile).
- 148 automated tests (130 unit, 18 instrumented); CI with lint, tests, coverage and debug APK on every pull request.
- Signed release APK and AAB published automatically from version tags.

### Changed
- Fake repositories replaced by real data (`USE_FAKES = false`).
- Dark theme and redesigned watchlist rows.

### Known limitations
- Slow-mover reminders use default thresholds (2% over 10 trading days); the settings dialog is not implemented yet.
- Profile and Login are demonstration screens; there are no user accounts.
- US-listed stocks only; prices in USD.
- Free market-data plans: quotes may be delayed up to 15 minutes; price history refreshes at most once a day per stock.
- At most 50 tracked stocks.
- Not a trading app and not financial advice.

## [0.1.0-rc.1]

### Added
- Project setup, Room schema, domain models, CI and release workflow (test release).
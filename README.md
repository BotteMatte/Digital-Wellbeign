# Digital Wellbeing

An on-device Android app designed to encourage healthier Instagram habits by detecting passive scrolling and prompting mindful breaks.

## Features

- **Passive Scroll Detection**: Monitors Instagram usage and scrolling behavior using Android's Usage Stats and Accessibility services.
- **Two-Phase Mindful Overlays**: Displays a gentle pre-alert followed by a full intervention overlay when passive scrolling thresholds are reached.
- **Interest-Based Prompts**: Imports interests from your Instagram GDPR export archive (or manual selection) to tailor positive mind-wandering prompts.
- **Privacy-First**: All data parsing, storage, and tracking stay on-device. An optional Bring-Your-Own-Key (BYOK) Gemini API key can be configured to generate personalized phrases.

## Tech Stack

- **Language & UI**: Kotlin, Jetpack Compose, Material 3
- **Persistence & Background Work**: Room, WorkManager
- **Android APIs**: `UsageStatsManager`, `AccessibilityService`, Storage Access Framework (SAF)

## Getting Started

### Requirements
- Android Studio
- JDK 11+
- Android 8.0 (API 26) or higher

### Build & Run
1. Open the project in Android Studio.
2. *(Optional)* Add a Gemini API key for debug builds in `local.properties`:
   ```properties
   GEMINI_API_KEY=your_api_key_here
   ```
3. Build and install on a device or emulator, or run from the terminal:
   ```bash
   ./gradlew assembleDebug
   ```

### Run Tests
```bash
./gradlew test
```

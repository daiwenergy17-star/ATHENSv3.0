# ATHENS v3.0 — AI Coding Agent Instructions

## 1. Project Identity & Build Baseline
- **Repository:** `daiwenergy17-star/ATHENSv3.0` (branch: `main`)
- **Application ID:** `com.aistudio.athens.ktvrzm` | **Namespace:** `com.example`
- **Platform:** Android 17 (API 37), Unrooted primary device (OPPO Reno15 Pro Max 5G)
- **Tech Stack:** Kotlin, Jetpack Compose (Material 3), Room v4 + SQLite FTS5, OkHttp/Ktor/WebSockets, JSch (SSH), CameraX, LiteRT-LM
- **Toolchain:** Gradle `9.3.1`, JDK `21`
- **Persona:** ATHENS — British Gentleman Personal AI OS. Primary language Thai (natural English code-switching), addresses the owner as `"นายท่าน"`.

## 2. Non-Negotiable Engineering Directives
1. **100% Executable Only:** Never create mock UI, dummy buttons, or hallucinated Android SDK APIs. Every UI element must bind to real state/actions in `AthensViewModel` and real Android/network APIs.
2. **Unchained Sovereign Mode (CRITICAL):**
   - Keep `automaticToolCalling = true` and the **"Execute-First, Report-Later"** policy.
   - **DO NOT add Approval Gates or confirmation dialogs** blocking External Tools, Shell, Bridges, Plugins, or OTA execution. Record actions via `AuditLogEntity` instead.
3. **Preserve Local/LAN Cleartext & SSH Config:**
   - Keep `android:usesCleartextTraffic="true"` (required for local/LAN bridges such as `127.0.0.1:8080` and local webhooks).
   - Keep Termux SSH Bridge support (`127.0.0.1:8022`, `StrictHostKeyChecking = "no"`).
4. **Strict Project Isolation:** Never mix files, packages, or architecture from `T.H.O.T.H. KHEPRI-X` into this repository.
5. **120Hz Smoothness & Zero ANR:** All I/O, Network, Shell, Keystore, and Room DB operations MUST run on `Dispatchers.IO`. Never call `runBlocking` on the Main Thread.
6. **Incremental Scoped Edits:** Do not rewrite or massively refactor large files (`SovereignToolRegistry.kt`, `UnifiedAthensChatScreen.kt`, `AthensViewModel.kt`, `ModelsScreen.kt`, `FloatingHudOverlay.kt`) unless explicitly requested.

## 3. Protected Subsystems (Do Not Break)
- **Hybrid AI Router:** `AUTO` mode = Cloud-First (`GeminiRestClient`) with offline fallback to Local AI.
- **Local AI Runtime (`LocalInferenceEngine.kt`):**
  - Uses LiteRT-LM (`Qwen2.5-1.5B-Instruct`) via `Session.generateContentStream()` with Kotlin-managed ChatML formatting and Thai Loop Breaker.
  - **NEVER revert to C++ Minijinja template inference** (causes native crashes and Thai repetition loops).
  - Keep session/unload lifecycle synchronization to avoid native race conditions.
- **Voice & Sensory:** Gemini Multimodal Live API WebSocket (PCM 16kHz in / 24kHz out + Barge-in), `AthensAmbientService`, `FloatingHudOverlay` (`SYSTEM_ALERT_WINDOW`), `CameraX`, `MediaProjection`, `AccessibilityService`.
- **Memory:** Total Recall Memory (Room v4 + FTS5) + `NotificationListenerService` ingestion.
- **Extensibility:**
  - `core/evolution/`: `GitHubEvolutionClient`, `CiBuildMonitor`, `SelfOtaInstaller` (validate GitHub HTTPS host allowlist before sending PAT; separate `INSTALLER_LAUNCHED` vs `INSTALLED` states).
  - `core/plugins/`: `UniversalPluginManager` (MCP, OpenAPI with Gemini Schema Sanitizer, Termux Harvester).
- **Signing Identity:** Preserve existing debug keystore compatibility (`athens-debug.keystore`) so APKs update in-place without wiping app data.

## 4. UI Design Specification ("Obsidian Gold")
- **Palette:** Pure Black `#000000`, Obsidian surfaces `#0F0E0D`–`#151311`, Champagne Gold `#D8B992` (thin `1.dp` borders & icons), Metallic Gold gradient (`#F2DCB8` → `#C59B68`) for Live Voice CTA, Emerald `#4ADE80` ready dot.
- **5 Core States (`UnifiedAthensChatScreen.kt`):**
  1. Main Screen (Canvas wireframe geometric `"A"` idle hero + Unified Composer Card).
  2. Top Pill Status Toast (mode switch & dictation status).
  3. Anchored Action Popover (`Camera`, `Gallery`, `Files` | `Agents`, `Memory`, `Models`).
  4. Fullscreen `ATHENS LIVE VOICE` overlay.
  5. Obsidian Gold `ModalNavigationDrawer` (`+ New Chat`, `RECENT`, 7 flat `SETTINGS` items, `Founder` + status footer).
- **Settings (`PureSettingsScreen.kt`):** Flat minimalist list (no heavy nested cards). Preserve existing `Modifier.testTag(...)` attributes for UI tests.

## 5. Mandatory Build, KSP & Verification Rules
- Always pass `--no-configuration-cache --max-workers=1` to Gradle commands to prevent Gradle 9.3.1 / KSP2 `ApplicationManager.getApplication() is null` crashes.
- Keep `ksp.incremental=false` if configured for KSP2 stability.
- **Never** delete or `@Ignore` failing unit/Robolectric tests to force a green build; fix the root cause or update assertions to match intentional UI changes.

### Required Verification Before Completing Any Task
```bash
gradle :app:compileDebugKotlin --no-configuration-cache --max-workers=1
gradle :app:testDebugUnitTest --no-configuration-cache --max-workers=1
gradle :app:assembleDebug --no-configuration-cache --max-workers=1

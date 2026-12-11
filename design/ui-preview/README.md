# UI concept 01 (historical pre-rebrand Hearth mockup)

A clickable, offline visual proposal created under the project's original name (**Hearth**) for approval before Android implementation and before the rebrand to **F1rth**.

## Open the mockup

Open `index.html` in a browser. No server, dependencies, or network connection required:

```sh
xdg-open design/ui-preview/index.html
```

Use **All screens** for the storyboard, or select a screen for a larger view. Use **Dark preview** to compare themes. **Reset** restores the initial example scenes.

## Explore

- **Nearby:** Toggle availability off, then on to open the settings sheet. Edit the local handle, choose 15/30/60 minutes, and choose whether to receive arrival alerts.
- **Request:** Select Nora or Sam to preview an outgoing request. The initial storyboard shows an incoming request.
- **Verification:** All eight example code groups are displayed. Local approval shows a waiting state. The external, dashed **Mockup control** simulates the other person's approval; it is not proposed Android UI.
- **Conversation:** Send sample text, or preview End & clear. Text is only held in this page's memory and never transmitted.
- **Notifications:** Preview an ongoing, stoppable Nearby-mode notification and an optional, name-hidden lock-screen arrival alert.
- **Privacy:** Open the explanation from the bottom of the Nearby screen.

## Images

- `overview-light.png`: complete light-theme storyboard and notification concepts.
- `overview-dark.png`: matching dark-theme storyboard.
- `nearby-settings.png`: opt-in availability settings.
- `conversation-mobile.png`: a focused conversation example.

## Design direction

Warm ivory, sage/forest greens, and a restrained clay accent. Serif welcome/verification headings, legible sans-serif conversation text, initial-only avatars, soft cards and bubbles, a compact verified header, and a rounded text composer. No avatar-image uploads, accounts, online status server, or chat history are proposed.

Fonts use the machine's installed fonts for this preview. Android font selection, system insets, keyboard handling, text scaling, screen-reader behavior, touch targets, and theme integration will need native implementation and acceptance testing.

## Boundaries

- This folder is a design artifact, not an Android implementation. No production sources or APKs were changed.
- Peers, advertisements, connection states, receipts, codes, notifications, and remaining time are examples. Independent storyboard screens are not a running cryptographic protocol.
- Nearby mode is proposed as explicitly enabled and timed. Initial availability is **on only to demonstrate the mockup**; the real app should default to off, with no boot startup.
- Background discovery is separate from chat lifetime. Existing foreground-only conversations should still end when the user leaves or locks the phone.
- A Hearth advertisement or handle is unauthenticated. Nearby observers can detect the signal and can request a shared handle; rotating IDs do not guarantee anonymity.
- The mockup makes no new post-quantum security claim. The hybrid protocol work is separate.
- Android notification appearance and background reliability depend on the OS/device; these drawings are illustrative.
- No external requests, analytics, localStorage, cookies, or IndexedDB. The page sets an offline Content Security Policy.

## Re-render and check

Requires Chromium and a recent Node.js with built-in WebSocket support, but no npm packages:

```sh
node ~/Projects/Hearth/design/ui-preview/render-preview.mjs
```

The renderer uses a disposable Chromium profile, generates the PNGs, and exercises the mockup's layout and interactions. Results are saved to `preview-checks.json`. These checks do **not** establish Android functionality, accessibility conformance, Bluetooth compatibility, or cryptographic security.

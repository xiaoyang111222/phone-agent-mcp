# phone-agent-mcp

Let any MCP client (Grok Bot, Claude Code, Cursor, ...) control your Android phone remotely.

Architecture: the Android app dials out over WSS to a small relay you host; the relay exposes a remote MCP server (Streamable HTTP) plus a plain HTTPS JSON API. No inbound ports on the phone, works behind NAT.

```
MCP client --HTTPS--> relay (your VPS) --WSS--> Android app (accessibility service)
```

## Tools

`device_status`, `phone_screen`, `phone_tap`, `phone_type`, `phone_swipe`, `phone_key` (back/home/enter/backspace), `phone_open`, `phone_run` (not implemented yet).

## Safety defaults

- Not armed by default: tap "Allow remote control for 15 minutes" in the app before act tools work; observe tools always work.
- Local app blocklist (WeChat / Alipay / SMS / banks / Settings by default), enforced on the phone.
- Password fields are never read; sensitive fields are masked and refused for input.
- Three token tiers: observe / act / device. Relay stores only SHA-256 hashes.

## Layout

- `android/` — Kotlin app (accessibility execution layer adapted from MuseDive, Apache-2.0, see android/NOTICE)
- `relay/` — Node relay + fake device for link testing

## Quick start

1. Deploy relay: see relay notes in `relay/` (Node 20+, env with token hashes, reverse-proxy `/phone-mcp`, `/phone-api`, `/phone-ws`).
2. Build and install the app: `cd android && ./gradlew assembleDebug`, then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
3. In the app fill device_id, device token, relay WSS URL; save and connect.
4. Enable the accessibility service, tap "Allow remote control", then add the relay MCP URL as a custom connector in your MCP client with `Authorization: Bearer <act-token>`.

## License

Apache-2.0. Android execution layer adapted from [musedive-android](https://github.com/notef-neighbor/musedive-android).

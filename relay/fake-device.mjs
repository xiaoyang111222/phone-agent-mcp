// Fake phone: connects to relay /ws and answers commands with canned screen data.
// Usage: RELAY_WS=wss://your-relay.example.com/phone-ws DEVICE_ID=fake-1 DEVICE_TOKEN=... node fake-device.mjs
import WebSocket from "ws";

const URL_ = process.env.RELAY_WS || "ws://127.0.0.1:8932/ws";
const DEVICE_ID = process.env.DEVICE_ID || "fake-1";
const TOKEN = process.env.DEVICE_TOKEN;
if (!TOKEN) { console.error("DEVICE_TOKEN missing"); process.exit(1); }

// 1x1 JPEG for screenshot tests
const JPEG_1PX = "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////2wBDAf//////////////////////////////////////////////////////////////////////////////////////wAARCAABAAEDASIAAhEBAxEB/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/xAAUAQEAAAAAAAAAAAAAAAAAAAAA/8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAwDAQACEQMRAD8AvwH/2Q==";

const state = { app: "com.example.home", taps: 0, typed: "", armed: true, armedUntil: Date.now() + 15 * 60e3 };
const screen = () => ({
  app: state.app, tree_sparse: false,
  nodes: [
    { id: "n1", text: "假手机桌面", bounds: [0, 100, 1080, 200], clickable: false },
    { id: "n2", text: "搜索框", hint: "输入关键词", bounds: [40, 220, 1040, 320], clickable: true, editable: true },
    { id: "n3", text: "确定", bounds: [40, 360, 520, 460], clickable: true },
    { id: "n4", text: `已点按 ${state.taps} 次`, bounds: [40, 500, 1040, 580], clickable: false },
    ...(state.typed ? [{ id: "n5", text: state.typed, bounds: [40, 600, 1040, 680], clickable: false }] : []),
  ],
});

const handlers = {
  device_status: () => ({ armed: state.armed && Date.now() < state.armedUntil, armed_until: new Date(state.armedUntil).toISOString(), locked: false, a11y_on: true, battery: 87, model: "FakePhone (M2 simulator)" }),
  phone_screen: p => ({ screen: screen(), ...(p.image ? { image_base64: JPEG_1PX } : {}) }),
  phone_tap: p => { state.taps++; return { tapped: p.node_id || [p.x, p.y], screen: screen() }; },
  phone_type: p => { state.typed = p.text; return { committed: state.typed, screen: screen() }; },
  phone_swipe: () => ({ swiped: true, screen: screen() }),
  phone_key: p => ({ key: p.key, screen: screen() }),
  phone_open: p => { state.app = p.app; return { opened: p.app, screen: screen() }; },
};

function connect() {
  const ws = new WebSocket(URL_, { headers: { authorization: `Bearer ${TOKEN}`, "x-device-id": DEVICE_ID } });
  ws.on("open", () => console.log(`fake device ${DEVICE_ID} connected to ${URL_}`));
  ws.on("message", data => {
    let msg; try { msg = JSON.parse(data); } catch { return; }
    const h = handlers[msg.method];
    const reply = h
      ? { id: msg.id, ok: true, result: h(msg.params || {}) }
      : { id: msg.id, ok: false, error: { code: "unknown_method", message: msg.method } };
    ws.send(JSON.stringify(reply));
  });
  ws.on("close", (code) => { console.log(`disconnected (${code}), retry in 3s`); setTimeout(connect, 3000); });
  ws.on("error", e => console.error("ws error:", e.message));
}
connect();

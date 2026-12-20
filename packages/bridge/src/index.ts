export * from "./adapters/index.js";
export { Bridge, type BridgeOptions } from "./bridge.js";
export { DeviceClient, parsePairingUrl, pairingUrl, type PairingInfo } from "./device.js";
export { BodyCrypto, RelayLink } from "./link.js";
export { parseEmotions, toAgentMsg, WATCH_STYLE_PROMPT } from "./emotion.js";
export { createPair, newCode, lanAddress } from "./pairing.js";
export * from "./config.js";
export { loadCharacters, assignCharacters, type CharacterLite } from "./characters.js";

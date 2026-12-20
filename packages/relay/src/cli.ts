#!/usr/bin/env node
import { startRelay } from "./server.js";
import { FcmPusher, MemoryPusher } from "./push.js";

const env = process.env;
const fcm = FcmPusher.fromEnv();
const relay = await startRelay({
  port: Number(env.PORT ?? 8787),
  host: env.HOST ?? "0.0.0.0",
  publicUrl: env.PUBLIC_URL,
  dataFile: env.DATA_FILE,
  allowInsecure: env.ALLOW_INSECURE === "1",
  pusher: fcm ?? new MemoryPusher(),
});
console.log(`[relay] OpenComs relay listening on :${relay.port} (public ${relay.url})${fcm ? ", FCM on" : ", FCM off"}`);
const stop = async () => {
  await relay.close();
  process.exit(0);
};
process.on("SIGINT", stop);
process.on("SIGTERM", stop);

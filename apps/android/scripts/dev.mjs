// pnpm dev:android: build for the emulator's ABI, install, route the desktop's dev port, launch.
import { execSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const cwd = fileURLToPath(new URL("..", import.meta.url));
const run = (cmd) => execSync(cmd, { stdio: "inherit", cwd });
const out = (cmd) => execSync(cmd, { encoding: "utf8" }).trim();

const serial =
  process.env.ANDROID_SERIAL ||
  out("adb devices")
    .split(/\r?\n/)
    .slice(1)
    .map((l) => l.split("\t").map((t) => t.trim()))
    .find((p) => p[1] === "device")?.[0];
if (!serial) {
  console.error("No Android device or emulator. Start one (emulator -avd <name>) and try again.");
  process.exit(1);
}
const abi = out(`adb -s ${serial} shell getprop ro.product.cpu.abi`);
run(`node scripts/gradle.mjs :app:installDevDebug -Pabis=${abi}`);
// The phone reaches the desktop's dev profile at 127.0.0.1:9438 (mDNS does not cross adb).
run(`adb -s ${serial} reverse tcp:9438 tcp:9438`);
run(`adb -s ${serial} shell am start -n com.aiyu.relay.dev/com.aiyu.relay.MainActivity`);

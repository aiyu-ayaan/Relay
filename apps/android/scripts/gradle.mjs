import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const isWin = process.platform === "win32";
const result = spawnSync(isWin ? "gradlew.bat" : "./gradlew", process.argv.slice(2), {
  cwd: fileURLToPath(new URL("..", import.meta.url)),
  stdio: "inherit",
  shell: isWin,
});

if (result.error) {
  console.error(result.error.message);
  process.exit(1);
}
process.exit(result.status ?? 1);

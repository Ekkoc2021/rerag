import { spawnSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import { home, initialize, target, remoteOptions } from "./config.mjs";
import { root } from "../academy/runtime.mjs";

// One-time setup only. Send newly generated, desktop-specific service passwords over SSH stdin.
// No existing password, user list or model key is fetched from the lab.
function run(program, args, input) {
  const result = spawnSync(program, args, {
    cwd: root,
    windowsHide: true,
    stdio: [input ? "pipe" : "inherit", "inherit", "inherit"],
    input,
    timeout: 240000,
  });
  if (result.status !== 0)
    throw Error(program + " 初始化未完成，请检查主机状态和 SSH 登录");
}
const keys = initialize();
run("scp", [
  "-q",
  ...remoteOptions,
  "deploy/local/provision.py",
  target + ":rerag-local-provision.py",
]);
run(
  "ssh",
  [
    "-T",
    ...remoteOptions,
    target,
    'sudo -n python3 "$HOME/rerag-local-provision.py"',
  ],
  JSON.stringify(keys),
);
run("scp", [
  "-q",
  ...remoteOptions,
  "deploy/local/lan.sh",
  target + ":rerag-local-lan.sh",
]);
run("ssh", ["-T", ...remoteOptions, target, 'bash "$HOME/rerag-local-lan.sh"']);
writeFileSync(join(home, "ready"), target + "\n");
console.log("独立开发环境已准备好。");

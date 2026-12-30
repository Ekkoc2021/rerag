// Only called explicitly by the desktop owner. Never send bootstrap credentials to the browser.
import { readFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { join } from "node:path";
import { home } from "./config.mjs";

const learner = process.argv.includes("--learner");
const key = readFileSync(join(home, "lab.users"), "utf8").match(
  learner ? /^learner=([a-f0-9]{64})$/m : /^curator=([a-f0-9]{64})$/m,
)?.[1];
if (
  !key ||
  spawnSync("clip.exe", [], { input: key, windowsHide: true }).status !== 0
) {
  throw Error("无法复制本地访问令牌，请核对开发环境");
}
console.log(
  "已复制本地 " +
    (learner ? "learner" : "curator") +
    " 令牌。登录后请清除剪贴板。",
);

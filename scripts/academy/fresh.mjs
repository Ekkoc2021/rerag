// Used by start.cmd. Avoid rebuilding Vue on every double click.
import { existsSync, readdirSync, statSync } from "node:fs";
import { join } from "node:path";
import { root } from "./runtime.mjs";
const admin = join(root, "rerag-admin");
const src = join(admin, "academy");
const entry = join(src, "dist/index.html");
const inputs = [
  "package.json",
  "package-lock.json",
  "vite.config.ts",
  "tsconfig.json",
].map((file) => join(admin, file));
for (const file of readdirSync(src)) {
  if (/\.(vue|ts|css|html)$/.test(file)) inputs.push(join(src, file));
}
if (
  !existsSync(entry) ||
  !existsSync(join(src, "dist/assets")) ||
  inputs.some((file) => statSync(file).mtimeMs > statSync(entry).mtimeMs)
)
  process.exitCode = 1;

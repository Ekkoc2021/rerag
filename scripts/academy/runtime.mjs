import { spawnSync } from "node:child_process";
import { existsSync, readdirSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { join } from "node:path";
import { createServer } from "node:net";

export const root = fileURLToPath(new URL("../../", import.meta.url));
const windows = process.platform === "win32";

export function findJava() {
  const dirs = [process.env.RERAG_JAVA_HOME, process.env.JAVA_HOME];
  if (windows) {
    for (const folder of [
      "D:/ProgramFile/dev/java/jdk-21_windows-x64_bin",
      "C:/Program Files/Java",
      "C:/Program Files/Eclipse Adoptium",
      process.env.USERPROFILE + "/.jdks",
    ]) {
      if (existsSync(folder))
        dirs.push(
          ...readdirSync(folder)
            .filter((d) => d.includes("21"))
            .map((d) => join(folder, d)),
        );
    }
  }
  for (const dir of [...dirs.filter(Boolean), null]) {
    const javac = dir
      ? join(dir, "bin", windows ? "javac.exe" : "javac")
      : "javac";
    const java = dir ? join(dir, "bin", windows ? "java.exe" : "java") : "java";
    const version = (program) =>
      spawnSync(program, ["-version"], {
        windowsHide: true,
        encoding: "utf8",
        timeout: 4000,
      }).output?.join("");
    if (
      /javac 21[.\s]/.test(version(javac)) &&
      /version "21[."]/.test(version(java))
    )
      return java;
  }
  return null;
}

export function available(port) {
  return new Promise((resolve) => {
    const server = createServer();
    server.once("error", () => resolve(false));
    server.listen(port, "127.0.0.1", () => server.close(() => resolve(true)));
  });
}

export const containers = {
  "rerag40-app-a": "应用 A",
  "rerag40-app-b": "应用 B",
  "rerag40-edge-a": "网关 A",
  "rerag40-edge-b": "网关 B",
  "rerag40-pg-a": "PostgreSQL A",
  "rerag40-pg-b": "PostgreSQL B",
  "rerag-demo-es-demo-1": "Elasticsearch",
  "rerag-demo-parser-1": "解析与 OCR",
  "rerag-demo-cache-1": "Redis",
  "rerag-demo-vector-1": "Milvus",
};
// Send only a fixed allowlist of service states through the existing authenticated tunnel.
export const inspection =
  "sudo -n docker inspect -f 'CHECK {{.Name}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}unknown{{end}}' " +
  Object.keys(containers).join(" ") +
  " 2>/dev/null || true";
export function states(buffer) {
  return Object.entries(containers).map(([id, name]) => {
    const line = buffer
      .split(/\r?\n/)
      .find((s) => s.startsWith("CHECK /" + id + " "));
    const [, , status, health] = line?.split(" ") ?? [];
    const state =
      status !== "running"
        ? "待检查"
        : health === "healthy"
          ? "健康"
          : health === "unknown"
            ? "运行中"
            : "待检查";
    return { name, state };
  });
}

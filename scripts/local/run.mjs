import { spawn } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { findJava, root } from "../academy/runtime.mjs";
import { configure, home, learnerToken, target } from "./config.mjs";
import { serviceChecks } from "./services.mjs";

export function localBackend({ idea, failed }) {
  let app;
  let closed = false;
  const close = () => {
    closed = true;
    if (app && !app.killed) app.kill();
  };

  async function start() {
    const file = join(home, "ready");
    if (!existsSync(file) || readFileSync(file, "utf8").trim() !== target)
      throw Error("本机开发配置未就绪，请看 deploy/local/README.md");
    if (!idea) configure();
    const token = learnerToken();
    if (!token) throw Error("本地课程身份未就绪");
    const jar = join(
      root,
      "rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar",
    );
    const java = idea ? null : findJava();
    if (!idea && (!java || !existsSync(jar)))
      throw Error("请先用 JDK 21 构建应用");
    if (idea) {
      console.log("等待本机 ReragApplication 就绪，可在 IDEA 中直接启动。");
    } else {
      console.log("正在本机启动 Spring Boot 单实例，端口 18080。");
      app = spawn(java, ["-Xmx768m", "-jar", jar], {
        cwd: root,
        windowsHide: true,
        stdio: ["ignore", "inherit", "inherit"],
      });
      app.on("error", () => failed("无法启动 JDK 21"));
      app.on("exit", () => {
        if (!closed) failed("本地后端已退出，请检查启动日志。");
      });
    }
    // Wait for the developer to start their own JVM. Never start a second server in IDE mode.
    const deadline = idea ? Infinity : Date.now() + 150000;
    while (!closed && Date.now() < deadline) {
      try {
        const response = await fetch("http://127.0.0.1:18080/actuator/health", {
          redirect: "error",
          signal: AbortSignal.timeout(5000),
        });
        if (response.ok && (await response.json()).status === "UP")
          return { token, health: await serviceChecks() };
      } catch {
        /* application context still loading */
      }
      await delay(1000);
    }
    throw Error("后端未就绪，请检查本机应用日志和中间件端口。");
  }
  return { start, close };
}

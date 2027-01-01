import { existsSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { root, findJava, available, states } from "./runtime.mjs";
import { library, diagrams } from "./library.mjs";
import { statuses } from "./worksheets.mjs";

const dist = join(root, "rerag-admin/academy/dist");
export async function prepare(offline, local = false, idea = false) {
  if (
    parseInt(process.versions.node) < 22 ||
    /^22\.(?:[0-9]|1[0-2])\./.test(process.versions.node)
  )
    throw Error("需要 Node 22.13 或更新版本");
  const java = findJava();
  console.log(
    "Node",
    process.versions.node,
    "·",
    java || "未找到 JDK 21，编码测试暂不可用，仍可阅读和实验",
  );
  const ports = offline
    ? [18180]
    : idea
      ? [18180, 18181]
      : [18180, 18080, 18181];
  for (const port of ports) {
    const free = await available(port);
    console.log("127.0.0.1:" + port, free ? "可用" : "已占用");
    if (!free && port !== 18181)
      throw Error("请先关闭占用 " + port + " 的旧工作台或转发");
  }
  if (!existsSync(join(dist, "index.html")))
    throw Error("请先在 rerag-admin 执行 npm ci 和 npm run academy:build");
  const content = JSON.stringify(library());
  const figures = diagrams();
  const info = {
    java: !!java,
    node: process.versions.node,
    offline,
    local,
    services: [],
  };
  return {
    online(buffer, count, admin) {
      Object.assign(info, {
        services: local ? buffer : states(buffer),
        count,
        admin,
        checked: new Date().toISOString(),
      });
      console.table(info.services);
    },
    async get(path, finish, res) {
      if (path === "/learn/status")
        return finish(
          200,
          JSON.stringify({ ...info, practice: statuses() }),
          "application/json",
        );
      if (path === "/learn/library")
        return finish(200, content, "application/json");
      if (path === "/learn/kafka-cluster.html") {
        // One reviewed, script-free guide. Allow the same-origin reader to measure its height.
        res.setHeader(
          "Content-Security-Policy",
          "default-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'self'; style-src 'unsafe-inline'; sandbox allow-same-origin",
        );
        const guide = join(root, "docs/field78/kafka-cluster.html");
        return finish(200, await readFile(guide, "utf8"), "text/html");
      }
      if (figures.has(path)) {
        res.setHeader(
          "Content-Security-Policy",
          "default-src 'none'; style-src 'unsafe-inline'; sandbox",
        );
        return finish(200, figures.get(path), "image/svg+xml");
      }
      if (!/^\/learn\/(?:assets\/[\w-]+\.(css|js))?$/.test(path))
        return finish(404);
      const file = path.slice(7) || "index.html";
      const type = file.endsWith("js")
        ? "text/javascript"
        : file.endsWith("css")
          ? "text/css"
          : "text/html";
      return finish(200, await readFile(join(dist, file), "utf8"), type);
    },
  };
}

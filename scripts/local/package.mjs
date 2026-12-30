import { spawnSync } from "node:child_process";
import { existsSync, readdirSync, statSync } from "node:fs";
import { join, dirname, delimiter } from "node:path";
import { findJava, root } from "../academy/runtime.mjs";

const jar = join(
  root,
  "rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar",
);
function newer(path, stamp) {
  if (!existsSync(path)) return false;
  const item = statSync(path);
  if (item.mtimeMs > stamp) return true;
  return (
    item.isDirectory() &&
    readdirSync(path).some((file) => newer(join(path, file), stamp))
  );
}
function packaged() {
  if (!existsSync(jar)) return false;
  const stamp = statSync(jar).mtimeMs;
  const app = join(root, "rerag-app");
  if (
    newer(join(root, "rerag-admin/dist"), stamp) ||
    newer(join(app, "pom.xml"), stamp)
  )
    return false;
  return readdirSync(app)
    .filter((m) => m.startsWith("rerag-"))
    .every(
      (module) =>
        !newer(join(app, module, "src/main"), stamp) &&
        !newer(join(app, module, "pom.xml"), stamp),
    );
}
if (!packaged() || process.argv.includes("--force")) {
  const java = findJava();
  if (!java) throw Error("请设置 RERAG_JAVA_HOME 指向 JDK 21 的安装目录");
  if (java !== "java") {
    process.env.JAVA_HOME = dirname(dirname(java));
    process.env.PATH = dirname(java) + delimiter + process.env.PATH;
  }
  const windows = process.platform === "win32";
  if (
    windows &&
    spawnSync("where.exe", ["mvn.cmd"], { windowsHide: true }).status !== 0
  ) {
    const folder = "D:/ProgramFile/dev";
    const installation =
      existsSync(folder) &&
      readdirSync(folder)
        .filter((s) => s.startsWith("IntelliJ IDEA "))
        .sort()
        .reverse()
        .map((d) => join(folder, d, "plugins/maven/lib/maven3/bin"))
        .find((bin) => existsSync(join(bin, "mvn.cmd")));
    if (!installation) throw Error("请把 Maven 3.9+ 的 bin 目录加入 PATH");
    process.env.PATH = installation + delimiter + process.env.PATH;
  }
  function build(settings, offline = false) {
    const args = [
      "-B",
      "-ntp",
      "-f",
      "rerag-app/pom.xml",
      "-Dmaven.repo.local=.m2/repository",
      "-s",
      settings,
      ...(offline ? ["-o"] : []),
      "-DskipTests",
      "package",
    ];
    const result = spawnSync(
      windows ? "cmd.exe" : "mvn",
      windows ? ["/d", "/c", "mvn.cmd", ...args] : args,
      { cwd: root, stdio: "inherit", windowsHide: true },
    );
    return result.status === 0;
  }
  const mirror = ".m2/polish-offline.xml";
  if (existsSync(join(root, mirror)) && build(mirror, true)) process.exit(0);
  if (!build("rerag-app/.mvn/settings-aliyun.xml")) process.exitCode = 1;
}

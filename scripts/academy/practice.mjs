// Deliberately CLI-only. Browsers cannot write source files or execute programs.
import { spawnSync } from "node:child_process";
import { mkdirSync, writeFileSync, existsSync } from "node:fs";
import { join, relative } from "node:path";
import { findJava, root } from "./runtime.mjs";
import { dir, exercise, fingerprint } from "./worksheets.mjs";

function main([action, id]) {
  if (!["init", "test", "reference"].includes(action))
    throw Error("使用 init、test 或 reference，再加两位题号");
  const x = exercise(id);
  mkdirSync(dir, { recursive: true });
  const file = join(dir, x.name);
  if (action === "init") {
    if (existsSync(file)) throw Error("已有作业，保留原文件 " + file);
    writeFileSync(file, x.starter, { flag: "wx" });
    console.log("请编辑", relative(root, file));
    return;
  }
  const java = findJava();
  if (!java) throw Error("需要 JDK 21，请设置 RERAG_JAVA_HOME");
  const reference = action === "reference";
  if (!reference && !existsSync(file)) throw Error("先执行 init " + id);
  const hash = reference ? null : fingerprint(id);
  const path = reference ? join(dir, "reference", x.name) : file;
  if (reference) {
    mkdirSync(join(dir, "reference"), { recursive: true });
    writeFileSync(path, x.solution);
    console.log("参考实现，不计入个人进度");
  } else writeFileSync(join(dir, id + ".ok"), "");
  const result = spawnSync(java, ["-Dfile.encoding=UTF-8", path], {
    cwd: dir,
    encoding: "utf8",
    timeout: 30000,
  });
  console.log(result.stdout || result.error?.message || "");
  if (result.stderr) console.error(result.stderr);
  if (
    result.status !== 0 ||
    !result.stdout.split(/\r?\n/).includes("PASS " + id)
  )
    throw Error("未通过，请检查上方的第一个错误");
  if (!reference && hash === fingerprint(id))
    writeFileSync(join(dir, id + ".ok"), hash);
}
try {
  main(process.argv.slice(2));
} catch (e) {
  console.error(e.message);
  process.exitCode = 1;
}
